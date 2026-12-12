"""Commit-order safety for the change log: one advisory lock per user (S1, #24).

``changes.seq`` is a BIGSERIAL allocated at insert time. Without serialization a
lower seq can commit after a higher one, and a pull cursor advanced to the higher
value skips the lower change forever. ``apply_mutation`` takes a transaction-level
PostgreSQL advisory lock keyed by the user before it writes anything, so seq order
equals commit order.
"""

from __future__ import annotations

import asyncio
from uuid import UUID, uuid4

import httpx
import pytest
from sqlalchemy import select, text
from sqlalchemy.ext.asyncio import AsyncEngine, AsyncSession, async_sessionmaker

from fin_api.models import Change, User
from fin_api.mutations import ApplyOutcome, apply_mutation
from tests.helpers import auth_headers, create_account
from tests.test_sync import account_data, make_mutation, pull, push


def _factory(engine: AsyncEngine) -> async_sessionmaker[AsyncSession]:
    return async_sessionmaker(engine, expire_on_commit=False)


async def _sole_user_id(session: AsyncSession) -> UUID:
    user_id = await session.scalar(select(User.id))
    assert user_id is not None, "the test must register one user first"
    return user_id


async def _create_account(session: AsyncSession, *, user_id: UUID, name: str) -> ApplyOutcome:
    """Apply what a push would for one new account, on an explicit connection."""

    return await apply_mutation(
        session,
        user_id=user_id,
        entity_name="account",
        entity_id=uuid4(),
        op="create",
        base_version=0,
        payload=account_data(name),
    )


async def test_second_mutation_blocks_until_first_commits(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client)
    await create_account(client, headers, name="Setup")
    baseline = await pull(client, headers)
    setup_seq = baseline["next_seq"]
    assert setup_seq == 1

    factory = _factory(db)
    async with factory() as setup:
        user_id = await _sole_user_id(setup)

    started = asyncio.Event()
    release = asyncio.Event()
    locked = asyncio.Event()

    async def second_mutation() -> ApplyOutcome:
        async with factory() as session:
            await session.execute(text("SELECT 1"))
            started.set()
            outcome = await _create_account(session, user_id=user_id, name="Second")
            locked.set()
            await release.wait()
            await session.commit()
            return outcome

    task: asyncio.Task[ApplyOutcome] | None = None
    async with factory() as first_session:
        await first_session.begin()
        first = await _create_account(first_session, user_id=user_id, name="First")
        assert first.seq == setup_seq + 1
        task = asyncio.create_task(second_mutation())
        try:
            # T2 is connected and about to write; the lock must hold it until T1
            # commits, so its mutation can neither insert nor commit meanwhile.
            await asyncio.wait_for(started.wait(), 5)
            with pytest.raises(TimeoutError):
                await asyncio.wait_for(asyncio.shield(task), 0.3)
            assert not locked.is_set()

            # T1 holds the lower seq and is invisible to any client cursor.
            assert (await pull(client, headers, since=setup_seq))["changes"] == []

            await first_session.commit()
            await asyncio.wait_for(locked.wait(), 5)

            # T2 now holds a higher seq in an uncommitted transaction; a reader
            # sees only the contiguous prefix, so the cursor cannot skip.
            visible = await pull(client, headers, since=setup_seq)
            assert [change["seq"] for change in visible["changes"]] == [first.seq]
            cursor = visible["next_seq"]
            assert cursor == first.seq
            assert (await pull(client, headers, since=cursor))["changes"] == []

            release.set()
            second = await asyncio.wait_for(task, 5)
        finally:
            if task is not None and not task.done():
                task.cancel()
            if task is not None:
                await asyncio.gather(task, return_exceptions=True)
            await first_session.rollback()

    assert second.seq == first.seq + 1
    assert second.version == 1
    assert second.payload["name"] == "Second"

    # The cursor captured before T2 committed resumes on T2, never skipping it.
    tail = await pull(client, headers, since=cursor)
    assert [change["seq"] for change in tail["changes"]] == [second.seq]
    assert tail["next_seq"] == second.seq

    everything = await pull(client, headers)
    assert [change["seq"] for change in everything["changes"]] == [
        setup_seq,
        first.seq,
        second.seq,
    ]

    async with factory() as reader:
        rows = list(
            await reader.scalars(
                select(Change).where(Change.user_id == user_id).order_by(Change.seq.asc())
            )
        )
    assert [row.seq for row in rows] == [setup_seq, first.seq, second.seq]
    # Seq order is commit order: the blocked mutation committed last.
    assert [row.entity_id for row in rows[1:]] == [first.entity_id, second.entity_id]


async def test_batch_push_applies_contiguous_changes_in_one_transaction(
    client: httpx.AsyncClient,
) -> None:
    headers = await auth_headers(client)
    mutations = [
        make_mutation(entity_id=uuid4(), payload=account_data(f"Batch {index}"))
        for index in range(2)
    ]

    pushed = await push(client, headers, mutations)
    assert pushed["conflicts"] == []
    seqs = [applied["seq"] for applied in pushed["applied"]]
    assert len(seqs) == 2
    assert seqs[1] == seqs[0] + 1
    assert pushed["next_seq"] == seqs[-1]

    pulled = await pull(client, headers)
    assert [change["seq"] for change in pulled["changes"]] == seqs
    assert [change["payload"]["name"] for change in pulled["changes"]] == [
        "Batch 0",
        "Batch 1",
    ]


async def test_replay_takes_no_lock_and_appends_no_change(
    client: httpx.AsyncClient, db: AsyncEngine
) -> None:
    headers = await auth_headers(client)
    mutation = make_mutation(entity_id=uuid4(), payload=account_data("Replayable"))
    applied = (await push(client, headers, [mutation]))["applied"][0]

    factory = _factory(db)
    async with factory() as setup:
        user_id = await _sole_user_id(setup)

    entity_id = UUID(mutation["entity_id"])
    mutation_id = UUID(mutation["mutation_id"])

    async def replay() -> ApplyOutcome:
        async with factory() as session:
            outcome = await apply_mutation(
                session,
                user_id=user_id,
                entity_name="account",
                entity_id=entity_id,
                op="create",
                base_version=0,
                payload=account_data("Replayable"),
                mutation_id=mutation_id,
            )
            await session.commit()
            return outcome

    async with factory() as holder:
        await holder.begin()
        try:
            held = await _create_account(holder, user_id=user_id, name="Blocks writers")
            assert held.seq == applied["seq"] + 1
            # A replay is answered from the committed change log, so it must not
            # wait for the writer that holds the advisory lock.
            replayed = await asyncio.wait_for(replay(), 5)
            assert replayed.duplicate is True
            assert replayed.seq == applied["seq"]
            assert replayed.entity_id == entity_id
        finally:
            await holder.rollback()

    pulled = await pull(client, headers)
    assert [change["seq"] for change in pulled["changes"]] == [applied["seq"]]
    assert pulled["next_seq"] == applied["seq"]
