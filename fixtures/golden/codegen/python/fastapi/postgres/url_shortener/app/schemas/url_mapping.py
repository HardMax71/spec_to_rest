from datetime import datetime, timezone

from pydantic import BaseModel, ConfigDict, Field, field_validator


class UrlMappingCreate(BaseModel):
    code: str = Field(min_length=6, pattern="^[a-zA-Z0-9]+$")
    url: str = Field(min_length=1, pattern="^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$")
    created_at: datetime
    click_count: int = Field(ge=0, le=2147483647)


class UrlMappingRead(BaseModel):
    model_config = ConfigDict(from_attributes=True)

    id: int
    code: str = Field(min_length=6, pattern="^[a-zA-Z0-9]+$")
    url: str = Field(min_length=1, pattern="^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$")
    created_at: datetime
    click_count: int = Field(ge=0, le=2147483647)

    @field_validator("created_at")
    @classmethod
    def _stored_utc(cls, value: datetime | None) -> datetime | None:
        # SQLite and MySQL return naive datetimes for UTC columns.
        if value is not None and value.tzinfo is None:
            return value.replace(tzinfo=timezone.utc)
        return value

    @field_validator("created_at")
    @classmethod
    def _stored_utc(cls, value: datetime | None) -> datetime | None:
        # SQLite and MySQL return naive datetimes for UTC columns.
        if value is not None and value.tzinfo is None:
            return value.replace(tzinfo=timezone.utc)
        return value


class UrlMappingUpdate(BaseModel):
    code: str | None = Field(default=None, min_length=6, pattern="^[a-zA-Z0-9]+$")
    url: str | None = Field(default=None, min_length=1, pattern="^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$")
    created_at: datetime | None = None
    click_count: int | None = Field(default=None, ge=0, le=2147483647)


class ShortenRequest(BaseModel):
    url: str = Field(min_length=1, pattern="^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$")
