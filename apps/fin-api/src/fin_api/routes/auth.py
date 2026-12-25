"""Auth and device routes: registration, login, refresh rotation, tokens and revocation."""

from __future__ import annotations

import logging
from datetime import UTC, datetime
from uuid import UUID

from fastapi import APIRouter, Body, Cookie, Depends, Response, status
from py_core.errors import AppError, ErrorCode
from py_core.ids import uuid7
from sqlalchemy import func, select, update
from sqlalchemy.exc import IntegrityError
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.cookies import REFRESH_COOKIE, clear_refresh_cookie, set_refresh_cookie
from fin_api.db import get_session
from fin_api.deps import (
    Principal,
    get_app_settings,
    get_current_user,
    get_mailer,
    get_principal,
)
from fin_api.mailer import Mailer
from fin_api.models import AuthToken, Device, RefreshToken, User
from fin_api.ratelimit import rate_limit
from fin_api.schemas import (
    AuthResponse,
    DeviceOut,
    EmailResendRequest,
    EmailVerifyRequest,
    LoginRequest,
    MessageOut,
    PasswordForgotRequest,
    PasswordResetRequest,
    RefreshRequest,
    RegisterRequest,
    RegistrationStatusOut,
    TokenPair,
    UserOut,
    UserUpdate,
)
from fin_api.security import (
    auth_token_expiry,
    create_access_token,
    generate_refresh_token,
    generate_token,
    hash_password,
    hash_refresh_token,
    hash_token,
    password_needs_rehash,
    refresh_token_expiry,
    verify_password,
)

router = APIRouter(tags=["auth"])
logger = logging.getLogger("fin_api.auth")

_INVALID_CREDENTIALS = "invalid credentials"
_INVALID_REFRESH = "invalid refresh token"
_INVALID_TOKEN = "invalid or expired token"
_EMAIL_NOT_VERIFIED = "email is not verified"
_FORGOT_MESSAGE = "if the email is registered, a password reset link has been sent"
_RESEND_MESSAGE = "if the account exists and is unverified, a verification link has been sent"
_PURPOSE_VERIFY = "verify_email"
_PURPOSE_RESET = "reset_password"


def _normalize_email(value: str) -> str:
    return value.strip().lower()


def _user_out(user: User) -> UserOut:
    return UserOut(
        id=user.id,
        email=user.email,
        base_currency=user.base_currency,
        preferred_language=user.preferred_language,
        onboarding_completed=user.onboarding_completed_at is not None,
        created_at=user.created_at,
    )


def _device_out(device: Device) -> DeviceOut:
    return DeviceOut(
        id=device.id,
        name=device.name,
        platform=device.platform,
        created_at=device.created_at,
        last_seen_at=device.last_seen_at,
        revoked_at=device.revoked_at,
    )


def _issue_refresh_token(
    session: AsyncSession, settings: Settings, user_id: UUID, device_id: UUID
) -> str:
    """Store only the hash of a new refresh token and return the opaque value."""

    value = generate_refresh_token()
    session.add(
        RefreshToken(
            user_id=user_id,
            device_id=device_id,
            token_hash=hash_refresh_token(value),
            expires_at=refresh_token_expiry(settings),
        )
    )
    return value


def _issue_auth_token(session: AsyncSession, user_id: UUID, purpose: str, ttl_minutes: int) -> str:
    """Store only the hash of an email verification or password reset token."""

    value = generate_token()
    session.add(
        AuthToken(
            user_id=user_id,
            purpose=purpose,
            token_hash=hash_token(value),
            expires_at=auth_token_expiry(ttl_minutes),
        )
    )
    return value


async def _revoke_device(session: AsyncSession, device: Device, now: datetime) -> None:
    device.revoked_at = now
    await session.execute(
        update(RefreshToken)
        .where(RefreshToken.device_id == device.id, RefreshToken.revoked_at.is_(None))
        .values(revoked_at=now)
    )


def _web_link(settings: Settings, path: str, token: str) -> str:
    return f"{settings.web_base_url.rstrip('/')}{path}?token={token}"


def _reset_email(settings: Settings, token: str) -> tuple[str, str]:
    link = _web_link(settings, "/reset-password", token)
    text = (
        "You requested a password reset for your Fin account.\n\n"
        f"Open this link to choose a new password:\n{link}\n\n"
        "If you did not request this, you can ignore this email."
    )
    return "Reset your Fin password", text


def _verify_email(settings: Settings, token: str) -> tuple[str, str]:
    link = _web_link(settings, "/verify-email", token)
    text = (
        "Confirm your email for Fin by opening this link:\n"
        f"{link}\n\n"
        "If you did not create an account, you can ignore this email."
    )
    return "Verify your Fin email", text


async def _deliver_mail(mailer: Mailer, *, to: str, subject: str, text: str) -> None:
    try:
        await mailer.send(to=to, subject=subject, text=text)
    except Exception as exc:
        # Never include message content or tokens in logs.
        logger.error("failed to send auth email: %s", type(exc).__name__)


async def _consume_auth_token(
    session: AsyncSession, raw_token: str, purpose: str, now: datetime
) -> User:
    result = await session.execute(
        update(AuthToken)
        .where(
            AuthToken.token_hash == hash_token(raw_token),
            AuthToken.purpose == purpose,
            AuthToken.consumed_at.is_(None),
            AuthToken.expires_at > now,
        )
        .values(consumed_at=now)
        .returning(AuthToken.user_id)
    )
    user_id: UUID | None = result.scalar_one_or_none()
    if user_id is None:
        raise AppError(ErrorCode.INVALID_INPUT, _INVALID_TOKEN)
    user = await session.get(User, user_id)
    if user is None or user.deleted_at is not None:
        raise AppError(ErrorCode.INVALID_INPUT, _INVALID_TOKEN)
    return user


async def _registration_open(session: AsyncSession, settings: Settings) -> bool:
    """Single-user instances accept exactly one bootstrap account."""

    if not settings.single_user:
        return True
    existing_users = await session.scalar(select(func.count()).select_from(User))
    return not existing_users


@router.get("/auth/registration-status", response_model=RegistrationStatusOut)
async def registration_status(
    response: Response,
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
) -> RegistrationStatusOut:
    response.headers["Cache-Control"] = "no-store"
    return RegistrationStatusOut(
        registration_open=await _registration_open(session, settings),
        single_user=settings.single_user,
    )


@router.post(
    "/auth/register",
    response_model=AuthResponse | UserOut,
    status_code=status.HTTP_201_CREATED,
    dependencies=[Depends(rate_limit("register"))],
)
async def register(
    payload: RegisterRequest,
    response: Response,
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
    mailer: Mailer = Depends(get_mailer),
) -> AuthResponse | UserOut:
    if not await _registration_open(session, settings):
        raise AppError(ErrorCode.FORBIDDEN, "registration is closed")

    email = _normalize_email(payload.email)
    if await session.scalar(select(User.id).where(User.email == email)) is not None:
        raise AppError(ErrorCode.CONFLICT, "email is already registered", details={"email": email})

    now = datetime.now(UTC)
    user = User(
        email=email,
        password_hash=hash_password(payload.password),
        base_currency=payload.base_currency,
        preferred_language="en",
        email_verified_at=None if settings.email_verification_required else now,
    )
    session.add(user)
    try:
        await session.flush()
    except IntegrityError as exc:
        await session.rollback()
        raise AppError(
            ErrorCode.CONFLICT, "email is already registered", details={"email": email}
        ) from exc

    if settings.email_verification_required:
        raw_token = _issue_auth_token(
            session, user.id, _PURPOSE_VERIFY, settings.email_verification_token_minutes
        )
        await session.commit()
        subject, text = _verify_email(settings, raw_token)
        await _deliver_mail(mailer, to=user.email, subject=subject, text=text)
        return _user_out(user)

    device = Device(user_id=user.id, name="Registration", platform="other")
    session.add(device)
    await session.flush()

    refresh_token = _issue_refresh_token(session, settings, user.id, device.id)
    access_token, expires_in = create_access_token(settings, user.id, device.id)
    await session.commit()
    set_refresh_cookie(response, settings, refresh_token)

    return AuthResponse(
        user=_user_out(user),
        tokens=TokenPair(
            access_token=access_token,
            refresh_token=refresh_token,
            expires_in=expires_in,
        ),
    )


@router.post(
    "/auth/login",
    response_model=AuthResponse,
    dependencies=[Depends(rate_limit("login"))],
)
async def login(
    payload: LoginRequest,
    response: Response,
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
) -> AuthResponse:
    user = await session.scalar(select(User).where(User.email == _normalize_email(payload.email)))
    if user is None or user.deleted_at is not None:
        raise AppError(ErrorCode.UNAUTHORIZED, _INVALID_CREDENTIALS)
    if not verify_password(user.password_hash, payload.password):
        raise AppError(ErrorCode.UNAUTHORIZED, _INVALID_CREDENTIALS)
    if settings.email_verification_required and user.email_verified_at is None:
        raise AppError(ErrorCode.FORBIDDEN, _EMAIL_NOT_VERIFIED)
    if password_needs_rehash(user.password_hash):
        user.password_hash = hash_password(payload.password)

    device = Device(user_id=user.id, name=payload.device_name, platform=payload.platform)
    session.add(device)
    await session.flush()

    refresh_token = _issue_refresh_token(session, settings, user.id, device.id)
    access_token, expires_in = create_access_token(settings, user.id, device.id)
    await session.commit()
    set_refresh_cookie(response, settings, refresh_token)

    return AuthResponse(
        user=_user_out(user),
        tokens=TokenPair(
            access_token=access_token,
            refresh_token=refresh_token,
            expires_in=expires_in,
        ),
    )


@router.post(
    "/auth/refresh",
    response_model=TokenPair,
    dependencies=[Depends(rate_limit("refresh"))],
)
async def refresh(
    response: Response,
    payload: RefreshRequest | None = Body(default=None),
    refresh_cookie: str | None = Cookie(default=None, alias=REFRESH_COOKIE),
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
) -> TokenPair:
    now = datetime.now(UTC)
    present = payload.refresh_token if payload is not None else None
    raw = present or refresh_cookie
    if not raw:
        raise AppError(ErrorCode.UNAUTHORIZED, _INVALID_REFRESH)
    stored = await session.scalar(
        select(RefreshToken).where(RefreshToken.token_hash == hash_refresh_token(raw))
    )
    if stored is None:
        raise AppError(ErrorCode.UNAUTHORIZED, _INVALID_REFRESH)

    device = await session.get(Device, stored.device_id)
    user = await session.get(User, stored.user_id)
    if device is None or user is None or user.deleted_at is not None:
        raise AppError(ErrorCode.UNAUTHORIZED, _INVALID_REFRESH)

    if stored.revoked_at is not None:
        # Reuse of a rotated token: assume the token leaked and revoke the device.
        await _revoke_device(session, device, now)
        await session.commit()
        raise AppError(ErrorCode.UNAUTHORIZED, "refresh token has been revoked")
    if device.revoked_at is not None:
        raise AppError(ErrorCode.UNAUTHORIZED, "device is revoked")
    if stored.expires_at <= now:
        raise AppError(ErrorCode.UNAUTHORIZED, "refresh token has expired")
    if settings.email_verification_required and user.email_verified_at is None:
        raise AppError(ErrorCode.FORBIDDEN, _EMAIL_NOT_VERIFIED)

    opaque = generate_refresh_token()
    replacement = RefreshToken(
        id=uuid7(),
        user_id=stored.user_id,
        device_id=stored.device_id,
        token_hash=hash_refresh_token(opaque),
        expires_at=refresh_token_expiry(settings),
    )
    session.add(replacement)
    stored.revoked_at = now
    stored.replaced_by_id = replacement.id

    access_token, expires_in = create_access_token(settings, stored.user_id, device.id)
    await session.commit()
    set_refresh_cookie(response, settings, opaque)
    return TokenPair(access_token=access_token, refresh_token=opaque, expires_in=expires_in)


@router.post(
    "/auth/logout",
    status_code=status.HTTP_204_NO_CONTENT,
)
async def logout(
    response: Response,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    device = await session.get(Device, principal.device_id)
    if device is None:
        raise AppError(ErrorCode.UNAUTHORIZED, "device is revoked or unknown")
    await _revoke_device(session, device, datetime.now(UTC))
    await session.commit()
    clear_refresh_cookie(response)
    response.status_code = status.HTTP_204_NO_CONTENT
    return response


@router.post(
    "/auth/password/forgot",
    response_model=MessageOut,
    status_code=status.HTTP_202_ACCEPTED,
    dependencies=[Depends(rate_limit("password_forgot"))],
)
async def forgot_password(
    payload: PasswordForgotRequest,
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
    mailer: Mailer = Depends(get_mailer),
) -> MessageOut:
    email = _normalize_email(payload.email)
    user = await session.scalar(select(User).where(User.email == email, User.deleted_at.is_(None)))
    if user is not None:
        raw_token = _issue_auth_token(
            session, user.id, _PURPOSE_RESET, settings.password_reset_token_minutes
        )
        await session.commit()
        subject, text = _reset_email(settings, raw_token)
        await _deliver_mail(mailer, to=user.email, subject=subject, text=text)
    return MessageOut(message=_FORGOT_MESSAGE)


@router.post(
    "/auth/password/reset",
    status_code=status.HTTP_204_NO_CONTENT,
    dependencies=[Depends(rate_limit("password_reset"))],
)
async def reset_password(
    payload: PasswordResetRequest,
    response: Response,
    session: AsyncSession = Depends(get_session),
) -> Response:
    now = datetime.now(UTC)
    user = await _consume_auth_token(session, payload.token, _PURPOSE_RESET, now)
    user.password_hash = hash_password(payload.new_password)
    await session.execute(
        update(Device)
        .where(Device.user_id == user.id, Device.revoked_at.is_(None))
        .values(revoked_at=now)
    )
    await session.execute(
        update(RefreshToken)
        .where(RefreshToken.user_id == user.id, RefreshToken.revoked_at.is_(None))
        .values(revoked_at=now)
    )
    await session.commit()
    clear_refresh_cookie(response)
    response.status_code = status.HTTP_204_NO_CONTENT
    return response


@router.post(
    "/auth/email/verify",
    status_code=status.HTTP_204_NO_CONTENT,
    dependencies=[Depends(rate_limit("email_verify"))],
)
async def verify_email(
    payload: EmailVerifyRequest,
    session: AsyncSession = Depends(get_session),
) -> Response:
    now = datetime.now(UTC)
    user = await _consume_auth_token(session, payload.token, _PURPOSE_VERIFY, now)
    user.email_verified_at = now
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)


@router.post(
    "/auth/email/resend",
    response_model=MessageOut,
    status_code=status.HTTP_202_ACCEPTED,
    dependencies=[Depends(rate_limit("email_resend"))],
)
async def resend_verification(
    payload: EmailResendRequest,
    session: AsyncSession = Depends(get_session),
    settings: Settings = Depends(get_app_settings),
    mailer: Mailer = Depends(get_mailer),
) -> MessageOut:
    email = _normalize_email(payload.email)
    user = await session.scalar(select(User).where(User.email == email, User.deleted_at.is_(None)))
    if user is not None and user.email_verified_at is None:
        raw_token = _issue_auth_token(
            session, user.id, _PURPOSE_VERIFY, settings.email_verification_token_minutes
        )
        await session.commit()
        subject, text = _verify_email(settings, raw_token)
        await _deliver_mail(mailer, to=user.email, subject=subject, text=text)
    return MessageOut(message=_RESEND_MESSAGE)


@router.get("/me", response_model=UserOut)
async def read_me(user: User = Depends(get_current_user)) -> UserOut:
    return _user_out(user)


@router.patch("/me", response_model=UserOut)
async def update_me(
    payload: UserUpdate,
    user: User = Depends(get_current_user),
    session: AsyncSession = Depends(get_session),
) -> UserOut:
    fields = payload.model_dump(exclude_unset=True)
    if fields.get("preferred_language") is not None:
        user.preferred_language = fields["preferred_language"]
    if fields.get("base_currency") is not None:
        user.base_currency = fields["base_currency"]
    if fields.get("onboarding_completed") is not None:
        user.onboarding_completed_at = datetime.now(UTC) if fields["onboarding_completed"] else None
    await session.commit()
    await session.refresh(user)
    return _user_out(user)


@router.get("/devices", response_model=list[DeviceOut])
async def list_devices(
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> list[DeviceOut]:
    devices = await session.scalars(
        select(Device)
        .where(Device.user_id == principal.user_id)
        .order_by(Device.created_at.desc(), Device.id.desc())
    )
    return [_device_out(device) for device in devices]


@router.delete("/devices/{device_id}", status_code=status.HTTP_204_NO_CONTENT)
async def delete_device(
    device_id: UUID,
    principal: Principal = Depends(get_principal),
    session: AsyncSession = Depends(get_session),
) -> Response:
    device = await session.get(Device, device_id)
    if device is None or device.user_id != principal.user_id:
        raise AppError(
            ErrorCode.NOT_FOUND, "device not found", details={"device_id": str(device_id)}
        )
    await _revoke_device(session, device, datetime.now(UTC))
    await session.commit()
    return Response(status_code=status.HTTP_204_NO_CONTENT)
