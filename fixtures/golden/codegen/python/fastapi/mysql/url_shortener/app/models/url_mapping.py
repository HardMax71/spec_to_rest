from datetime import datetime, timezone

from sqlalchemy import DateTime, Integer, String
from sqlalchemy.orm import Mapped, mapped_column, validates

from app.db.base import Base


class UrlMapping(Base):
    __tablename__ = "url_mappings"

    id: Mapped[int] = mapped_column(primary_key=True)
    code: Mapped[str] = mapped_column(String)
    url: Mapped[str] = mapped_column(String)
    created_at: Mapped[datetime] = mapped_column(DateTime)
    click_count: Mapped[int] = mapped_column(Integer)

    @validates("created_at")
    def _utc_column(self, key: str, value: datetime | None) -> datetime | None:
        if value is None or value.tzinfo is None:
            return value
        # The ORM stores naive timestamps. Preserve the instant before dropping the offset.
        return value.astimezone(timezone.utc).replace(tzinfo=None)
