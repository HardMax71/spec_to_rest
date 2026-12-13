from datetime import datetime

from pydantic import BaseModel, ConfigDict, Field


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


class UrlMappingUpdate(BaseModel):
    code: str | None = Field(default=None, min_length=6, pattern="^[a-zA-Z0-9]+$")
    url: str | None = Field(default=None, min_length=1, pattern="^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$")
    created_at: datetime | None = None
    click_count: int | None = Field(default=None, ge=0, le=2147483647)


class ShortenRequest(BaseModel):
    url: str = Field(min_length=1, pattern="^(?:^https?://[^\\s\\x00-\\x1f\\x7f]+)$")
