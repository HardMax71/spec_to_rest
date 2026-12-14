import asyncio
import os
from unittest.mock import patch

import jwt
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient
from sqlalchemy import text

from app.database import engine
from app.routers.loans import router
from app.services.loan import LoanService


def headers(key="checkout", sub="reader-1", issuer="library", **extra):
    claims = {"sub": sub, "iss": issuer, **extra}
    token = jwt.encode(claims, os.environ["JWT_SECRET"], algorithm="HS256")
    return {"Authorization": f"Bearer {token}", "Idempotency-Key": key}


async def count():
    async with engine.connect() as db:
        return (await db.execute(text("SELECT COUNT(*) FROM loans"))).scalar_one()


async def run():
    service = FastAPI()
    service.include_router(router)
    transport = ASGITransport(app=service, raise_app_exceptions=False)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        borrowed = "2025-01-01T12:00:00+05:00"
        data = {"days": 7, "title": "Clouds", "borrowed_at": borrowed}

        async def create(*, days=7, **identity):
            return await client.post(
                "/loans", json={**data, "days": days}, headers=headers(**identity)
            )

        assert await count() == 0
        assert (await create(sub="")).status_code == 401
        assert (await create(key="bad key")).status_code == 422
        first = await create()
        assert first.status_code == 201, first.text
        assert first.json()["borrowed_at"] == "2025-01-01T07:00:00Z"
        replay = await client.post(
            "/loans", json=dict(reversed(data.items())), headers=headers(jti="new-token")
        )
        assert replay.json() == first.json()
        assert (await create(days=14)).status_code == 409
        assert await count() == 1
        other = await create(sub="reader-2")
        assert other.status_code == 201 and other.json() != first.json()
        assert (await create(issuer="other")).status_code == 201
        assert await count() == 3

        replies = await asyncio.gather(*(create(key="simultaneous") for _ in range(5)))
        assert all(r.status_code == 201 and r.json() == replies[0].json() for r in replies)
        assert await count() == 4

        original = LoanService.create_loan

        async def after_flush(self, body):
            await original(self, body)
            raise RuntimeError("interrupt after writing the row")

        with patch.object(LoanService, "create_loan", after_flush):
            assert (await create(key="retry")).status_code == 500
        assert await count() == 4
        assert (await create(key="retry")).status_code == 201
        assert await count() == 5

        async with engine.begin() as db:
            await db.execute(text("UPDATE vowfox_idempotency SET expires_at = 0"))
        assert (await create(days=14)).status_code == 201
        assert await count() == 6

        path = f"/loans/{first.json()['id']}"
        for _ in range(2):
            removed = await client.delete(path, headers=headers())
            assert removed.status_code == 204, removed.text
        assert (await client.delete("/loans/999", headers=headers())).status_code == 409
        missing = await client.delete("/loans/999", headers=headers(key="missing"))
        assert missing.status_code == 410, missing.text
        assert missing.json() == {"detail": "not found"}
        assert await count() == 5
        plain = {"Authorization": headers()["Authorization"]}
        for _ in range(2):
            assert (await client.post("/loans", json=data, headers=plain)).status_code == 201
        assert await count() == 7
        doubled = [*headers().items(), ("Idempotency-Key", "other")]
        assert (await client.post("/loans", json=data, headers=doubled)).status_code == 400
        assert await count() == 7
    await engine.dispose()


asyncio.run(run())
