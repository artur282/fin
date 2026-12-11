from uuid import RFC_4122

from py_core.ids import utc_now_iso, uuid7


def test_uuid7_version_and_variant() -> None:
    value = uuid7()
    assert value.version == 7
    assert value.variant == RFC_4122


def test_uuid7_orders_by_timestamp() -> None:
    assert uuid7(1_000).int < uuid7(2_000).int


def test_uuid7_rejects_out_of_range_timestamp() -> None:
    try:
        uuid7(-1)
    except ValueError as exc:
        assert "48 bits" in str(exc)
    else:
        raise AssertionError("expected ValueError")


def test_utc_now_iso_has_milliseconds_and_z() -> None:
    value = utc_now_iso()
    assert value.endswith("Z")
    assert "." in value
