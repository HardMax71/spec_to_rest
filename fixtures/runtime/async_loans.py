import asyncio
import os
import subprocess
import sys
from unittest.mock import patch

import jwt
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient
from sqlalchemy import text
from sqlalchemy.exc import DataError

from app.database import engine
from app.jobs import process_one, worker
from app.routers.loans import _run_create_loan, router
from app.services.loan import LoanService


def headers(key="request-1", sub="reader"):
    token = jwt.encode({"iss": "library", "sub": sub}, os.environ["JWT_SECRET"], algorithm="HS256")
    return {"Authorization": f"Bearer {token}", "Idempotency-Key": key}


async def count():
    async with engine.connect() as conn:
        return (await conn.execute(text("SELECT COUNT(*) FROM loans"))).scalar_one()


async def run():
    api = FastAPI()
    api.include_router(router)
    transport = ASGITransport(app=api)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        async def submit(*, key="request-1", sub="reader", days=7):
            return await client.post("/loans", headers=headers(key, sub),
                                     json={"title": "Clouds", "days": days})

        if len(sys.argv) > 1:
            accepted = await submit()
            assert accepted.status_code == 202, accepted.text
            assert accepted.headers["location"].endswith(accepted.json()["job_id"])
            print(accepted.headers["location"])
            await engine.dispose()
            return

        submitted = subprocess.check_output([sys.executable, __file__, "submit"], text=True).strip()
        assert (await client.get(submitted)).status_code == 401
        assert (await client.get(submitted, headers=headers(sub="other"))).status_code == 404
        assert (await client.get("/jobs/create_loan/unknown", headers=headers())).status_code == 404
        assert (await submit(sub="")).status_code == 401
        sample = {"title": "Clouds", "days": 7}
        assert (await client.post("/loans", json=sample)).status_code == 401
        auth = {"Authorization": headers()["Authorization"]}
        assert (await client.post("/loans", json=sample, headers=auth)).status_code == 422
        assert (await client.get(submitted, headers=auth)).json()["status"] == "pending"
        assert await count() == 0
        assert (await submit()).headers["location"] == submitted
        assert (await submit(days=9)).status_code == 409

        original = LoanService.create_loan

        async def shutdown(self, body):
            await original(self, body)
            raise asyncio.CancelledError()

        with patch.object(LoanService, "create_loan", shutdown):
            try:
                await process_one("CreateLoan", _run_create_loan)
            except asyncio.CancelledError:
                pass
            else:
                raise AssertionError("Cancellation must propagate")
        assert await count() == 0
        assert (await client.get(submitted, headers=auth)).json()["status"] == "pending"
        async def expire_claims():
            async with engine.begin() as db:
                await db.execute(text("UPDATE vowfox_jobs SET lease = 0"))

        assert not await process_one("CreateLoan", _run_create_loan)
        await expire_claims()
        claims = await asyncio.gather(*(
            process_one("CreateLoan", _run_create_loan) for _ in range(3)
        ))
        assert sum(claims) == 1
        completed = (await client.get(submitted, headers=auth)).json()
        assert completed["status"] == "succeeded"
        assert completed["result"]["title"] == "Clouds"
        assert await count() == 1
        assert (await submit()).headers["location"] == submitted

        async def reject(self, body):
            await original(self, body)
            raise DataError(None, None, ValueError("private failure"))

        failure = (await submit(key="reject")).headers["location"]
        with patch.object(LoanService, "create_loan", reject):
            assert await process_one("CreateLoan", _run_create_loan)
        reply = await client.get(failure, headers=auth)
        assert reply.json()["status"] == "failed" and reply.json()["result"] is None
        assert "private" not in reply.text
        assert (await submit(key="reject")).headers["location"] == failure
        assert await count() == 1

        # A slow worker must allow new submissions and roll back after a replacement wins.
        slow = (await submit(key="slow")).headers["location"]
        started, release = asyncio.Event(), asyncio.Event()

        async def delayed(session, payload):
            started.set()
            await release.wait()
            return await _run_create_loan(session, payload)

        stale = asyncio.create_task(process_one("CreateLoan", delayed))
        await asyncio.wait_for(started.wait(), 3)
        others = await asyncio.gather(*(submit(sub="other") for _ in range(4)))
        await expire_claims()
        assert await process_one("CreateLoan", _run_create_loan)
        assert (await client.get(slow, headers=auth)).json()["status"] == "succeeded"
        release.set()
        assert not await stale
        assert await count() == 2
        path = others[0].headers["location"]
        assert path != submitted and all(r.headers["location"] == path for r in others)
        async with worker():
            for _ in range(100):
                job = (await client.get(path, headers=headers(sub="other"))).json()
                if job["status"] == "succeeded":
                    break
                await asyncio.sleep(0.05)
            else:
                raise AssertionError("worker did not finish")
        assert await count() == 3

    await engine.dispose()


asyncio.run(run())
