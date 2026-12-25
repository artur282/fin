"""Receipt OCR: strict image handling, vision provider gating and structured output."""

from __future__ import annotations

import base64
import binascii
import io
import re
from dataclasses import dataclass
from datetime import UTC, datetime
from datetime import date as DateOnly
from typing import Any, Literal
from uuid import UUID

from PIL import Image, UnidentifiedImageError
from py_core.ai.pricing import estimate_cost_micros
from py_core.ai.types import ChatRequest, ImageAttachment, ImageMime, Message, Role, Usage
from py_core.config import builtin_providers
from py_core.errors import AppError, ErrorCode
from pydantic import BaseModel, ConfigDict, Field, ValidationError, field_validator
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from fin_api.config import Settings
from fin_api.models import AIProvider
from fin_api.services import ai_gateway
from fin_api.services.ai_usage import enforce_cost_caps, record_usage

MAX_IMAGE_BYTES = 5 * 1024 * 1024
ALLOWED_IMAGE_MIMES = ["image/jpeg", "image/png", "image/webp"]
_JPEG_MAGIC = b"\xff\xd8\xff"
_PNG_MAGIC = b"\x89PNG\r\n\x1a\n"
_FORMAT_MIME: dict[str, ImageMime] = {
    "JPEG": "image/jpeg",
    "PNG": "image/png",
    "WEBP": "image/webp",
}
_DATE_PATTERN = re.compile(r"^\d{4}-\d{2}-\d{2}$")
_CURRENCY_PATTERN = re.compile(r"^[A-Z0-9]{3,10}$")
_INT64_MIN = -9_223_372_036_854_775_808
_INT64_MAX = 9_223_372_036_854_775_807
_OCR_MAX_TOKENS = 300

OCR_SCHEMA: dict[str, Any] = {
    "type": "object",
    "additionalProperties": False,
    "required": ["merchant", "date", "amount_minor", "currency", "direction"],
    "properties": {
        "merchant": {"type": "string", "minLength": 1, "maxLength": 160},
        "date": {"type": "string", "pattern": r"^\d{4}-\d{2}-\d{2}$"},
        "amount_minor": {"type": "integer"},
        "currency": {"type": "string", "pattern": r"^[A-Z0-9]{3,10}$"},
        "direction": {"type": "string", "enum": ["expense", "income"]},
    },
}

_OCR_SYSTEM = """You extract one receipt or bank-transfer proof into JSON. Read the image and
return ONLY a JSON object with merchant (non-empty string: the store name, or the
sender/counterparty on a transfer), date (YYYY-MM-DD), amount_minor (positive integer total in
minor units, for example 12.50 USD is 1250), currency (3-10 uppercase letters or digits, for
example USD, VES, USDC) and direction ("expense" for purchases, receipts, invoices and money
sent; "income" for money received such as a received bank transfer, deposit or refund). The
amount is always the positive magnitude; direction carries the sign. Never invent values that
are not visible in the image. Return JSON only."""

_OCR_USER = "Extract merchant, date, amount_minor, currency and direction from this document image."


class ReceiptPayload(BaseModel):
    """Strictly validated receipt or transfer fields returned by the vision model."""

    model_config = ConfigDict(extra="forbid")

    merchant: str = Field(min_length=1, max_length=160)
    date: DateOnly
    amount_minor: int = Field(strict=True, ge=_INT64_MIN, le=_INT64_MAX)
    currency: str
    direction: Literal["expense", "income"] = "expense"

    @field_validator("merchant")
    @classmethod
    def _clean_merchant(cls, value: str) -> str:
        cleaned = value.strip()
        if not cleaned:
            raise ValueError("merchant must not be empty")
        if len(cleaned) > 160:
            raise ValueError("merchant is too long")
        return cleaned

    @field_validator("date", mode="before")
    @classmethod
    def _strict_date(cls, value: Any) -> Any:
        if isinstance(value, DateOnly):
            return value
        if not isinstance(value, str) or not _DATE_PATTERN.fullmatch(value):
            raise ValueError("date must be YYYY-MM-DD")
        try:
            return DateOnly.fromisoformat(value)
        except ValueError as exc:
            raise ValueError("date must be YYYY-MM-DD") from exc

    @field_validator("currency")
    @classmethod
    def _strict_currency(cls, value: str) -> str:
        if not _CURRENCY_PATTERN.fullmatch(value):
            raise ValueError("currency must be a 3-10 character uppercase code")
        return value


@dataclass(frozen=True)
class OCRResult:
    receipt: ReceiptPayload
    provider: str
    model: str
    usage: Usage
    cost_micros: int


def _invalid_receipt() -> AppError:
    return AppError(
        ErrorCode.AI_INVALID_RESPONSE,
        "the AI provider returned an invalid receipt",
    )


def parse_receipt(text: str) -> ReceiptPayload:
    """Parse model JSON, tolerating a surrounding fence and rejecting any extra fields."""

    try:
        return ReceiptPayload.model_validate_json(text)
    except ValidationError:
        start = text.find("{")
        end = text.rfind("}")
        if start == -1 or end <= start:
            raise _invalid_receipt() from None
        try:
            return ReceiptPayload.model_validate_json(text[start : end + 1])
        except ValidationError as exc:
            raise _invalid_receipt() from exc


def decode_image_base64(value: str) -> bytes:
    """Decode strict base64 without accepting a data URL prefix or whitespace."""

    try:
        return base64.b64decode(value, validate=True)
    except (binascii.Error, ValueError) as exc:
        raise AppError(ErrorCode.INVALID_INPUT, "image_base64 is not valid base64") from exc


def sniff_image_mime(raw: bytes) -> ImageMime:
    if raw.startswith(_JPEG_MAGIC):
        return "image/jpeg"
    if raw.startswith(_PNG_MAGIC):
        return "image/png"
    if len(raw) >= 12 and raw[:4] == b"RIFF" and raw[8:12] == b"WEBP":
        return "image/webp"
    raise AppError(
        ErrorCode.INVALID_INPUT,
        "unsupported image type",
        details={"allowed": list(ALLOWED_IMAGE_MIMES)},
    )


def _strip_metadata(raw: bytes, mime: ImageMime) -> bytes:
    try:
        with Image.open(io.BytesIO(raw)) as image:
            if _FORMAT_MIME.get(image.format or "") != mime:
                raise AppError(
                    ErrorCode.INVALID_INPUT,
                    "unsupported image type",
                    details={"allowed": list(ALLOWED_IMAGE_MIMES)},
                )
            image.load()
            if mime == "image/jpeg":
                converted = image.convert("RGB")
                cleaned = Image.frombytes("RGB", converted.size, converted.tobytes())
                buffer = io.BytesIO()
                cleaned.save(buffer, format="JPEG", quality=85)
            else:
                if image.mode in ("RGB", "RGBA", "L"):
                    cleaned = Image.frombytes(image.mode, image.size, image.tobytes())
                else:
                    mode = "RGBA" if "transparency" in image.info else "RGB"
                    converted = image.convert(mode)
                    cleaned = Image.frombytes(mode, converted.size, converted.tobytes())
                buffer = io.BytesIO()
                cleaned.save(buffer, format="PNG" if mime == "image/png" else "WEBP")
            return buffer.getvalue()
    except AppError:
        raise
    except (UnidentifiedImageError, OSError, ValueError, Image.DecompressionBombError) as exc:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "image could not be decoded",
            details={"mime": mime},
        ) from exc


def normalize_image_bytes(raw: bytes) -> tuple[ImageMime, bytes]:
    """Validate size and magic bytes, strip metadata with Pillow and re-encode."""

    if len(raw) > MAX_IMAGE_BYTES:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "image is too large",
            details={"bytes": len(raw), "max_bytes": MAX_IMAGE_BYTES},
        )
    mime = sniff_image_mime(raw)
    cleaned = _strip_metadata(raw, mime)
    if len(cleaned) > MAX_IMAGE_BYTES:
        raise AppError(
            ErrorCode.INVALID_INPUT,
            "image is too large",
            details={"bytes": len(cleaned), "max_bytes": MAX_IMAGE_BYTES},
        )
    return mime, cleaned


def provider_supports_vision(provider: str) -> bool:
    if provider == "mock":
        return True
    config = builtin_providers().get(provider)
    return config is not None and "vision" in config.capabilities


async def resolve_vision_provider(
    session: AsyncSession,
    user_id: UUID,
    provider_id: UUID | None = None,
) -> AIProvider:
    """Find an enabled vision-capable provider, or fail with a typed error."""

    if provider_id is not None:
        row = await ai_gateway._load_provider(session, user_id, provider_id)
        if not provider_supports_vision(row.provider):
            raise AppError(
                ErrorCode.UNSUPPORTED_PROVIDER,
                f"{row.provider} does not support vision",
                details={"provider": row.provider},
            )
        return row
    rows = list(
        await session.scalars(
            select(AIProvider)
            .where(AIProvider.user_id == user_id, AIProvider.enabled.is_(True))
            .order_by(AIProvider.created_at.asc(), AIProvider.id.asc())
        )
    )
    for row in rows:
        if provider_supports_vision(row.provider):
            return row
    raise AppError(
        ErrorCode.AI_UNAVAILABLE,
        "no vision-capable AI provider is configured",
        details={
            "reason": "no_vision_provider",
            "hint": "Add a vision-capable provider in Settings > AI.",
        },
    )


def _ocr_request(
    row: AIProvider,
    *,
    mime: ImageMime,
    cleaned_image: bytes,
    model: str | None,
) -> ChatRequest:
    image = ImageAttachment(
        mime=mime,
        data_base64=base64.b64encode(cleaned_image).decode("ascii"),
    )
    return ChatRequest(
        model=model or row.model,
        messages=[
            Message(role=Role.SYSTEM, content=_OCR_SYSTEM),
            Message(role=Role.USER, content=_OCR_USER, images=[image]),
        ],
        temperature=0.1,
        max_tokens=_OCR_MAX_TOKENS,
        response_schema=OCR_SCHEMA,
    )


async def extract_receipt(
    session: AsyncSession,
    settings: Settings,
    *,
    user_id: UUID,
    raw_image: bytes,
    provider_id: UUID | None = None,
    model: str | None = None,
    provider_row: AIProvider | None = None,
) -> OCRResult:
    """Validate the image, call the vision gateway and return strict receipt fields."""

    mime, cleaned_image = normalize_image_bytes(raw_image)
    row = provider_row or await resolve_vision_provider(session, user_id, provider_id)
    request = _ocr_request(row, mime=mime, cleaned_image=cleaned_image, model=model)
    messages = request.messages
    pricing = ai_gateway._model_pricing(settings, row.provider, request.model)
    await enforce_cost_caps(
        session,
        settings,
        user_id=user_id,
        provider=row.provider,
        pricing=pricing,
        messages=messages,
        max_tokens=_OCR_MAX_TOKENS,
    )
    chat = await ai_gateway._call_provider(
        settings,
        row,
        messages,
        model=model,
        response_schema=OCR_SCHEMA,
        max_tokens=_OCR_MAX_TOKENS,
    )
    cost_micros = estimate_cost_micros(pricing, chat.usage)
    record_usage(
        session,
        user_id=user_id,
        row=row,
        kind="ocr",
        usage=chat.usage,
        cost_micros=cost_micros,
    )
    parsed = parse_receipt(chat.text)
    row.last_used_at = datetime.now(UTC)
    row.last_error = None
    return OCRResult(
        receipt=parsed,
        provider=chat.provider,
        model=chat.model,
        usage=chat.usage,
        cost_micros=cost_micros,
    )
