import asyncio
from datetime import datetime, timedelta

from fastapi import HTTPException
from sqlalchemy.ext.asyncio import async_sessionmaker, create_async_engine

from app.db.base import Base
from app.models.service_state import ServiceState
from app.models.todo import Todo
from app.schemas.todo import TodoRead
from app.services.todo import TodoService


async def run():
    engine = create_async_engine("sqlite+aiosqlite://")
    async with engine.begin() as conn:
        await conn.run_sync(Base.metadata.create_all)
    sessions = async_sessionmaker(engine)
    done = datetime(2026, 1, 1)
    async with sessions() as db:
        db.add(ServiceState(id=1, next_id=3))
        for key in (1, 2):
            db.add(Todo(id=key, title="Read", priority="LOW", tags=[], status="DONE",
                        created_at=done, updated_at=done + timedelta(seconds=key-1), completed_at=done))
        await db.commit()
        service = TodoService(db)
        try:
            await service.reopen(99)
        except HTTPException as error:
            assert (error.status_code, error.detail) == (404, "not found")
        else:
            raise AssertionError("Reopened a missing todo")
        try:
            await service.reopen(1)
        except HTTPException as error:
            assert (error.status_code, error.detail) == (409, "precondition failed")
        else:
            raise AssertionError("Reopened before the time guard passed")
        await service.reopen(2)
    async with sessions() as db:
        assert await db.get(Todo, 99) is None
        rejected = await db.get(Todo, 1)
        allowed = await db.get(Todo, 2)
        wire = TodoRead.model_validate(rejected).model_dump(mode="json")
        for field in ("created_at", "updated_at", "completed_at"):
            assert wire[field] == "2026-01-01T00:00:00Z"
        assert TodoRead.model_validate(allowed).completed_at is None
        assert rejected.status == "DONE" and rejected.completed_at == done
        assert allowed.status == "IN_PROGRESS" and allowed.completed_at is None
    await engine.dispose()


asyncio.run(run())
