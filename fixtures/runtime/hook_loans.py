import asyncio
import base64
import os
import secrets
from http.server import BaseHTTPRequestHandler, HTTPServer
from threading import Thread
from unittest.mock import patch

import jwt
from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient
from sqlalchemy import text
from standardwebhooks.webhooks import Webhook


class Receiver(BaseHTTPRequestHandler):
    replies = []
    attempts = []
    events = {}

    def do_POST(self):
        body = self.rfile.read(int(self.headers["Content-Length"]))
        verified = Webhook(os.environ["WEBHOOK_SECRET"]).verify(body, dict(self.headers))
        key = self.headers["webhook-id"]
        assert verified["event_id"] == key
        self.attempts.append((key, body))
        self.events.setdefault(key, verified)
        self.send_response(self.replies.pop(0))
        self.end_headers()


def headers(subject="reader", key="one"):
    token = jwt.encode({"iss": "library", "sub": subject}, os.environ["JWT_SECRET"], algorithm="HS256")
    return {"Authorization": f"Bearer {token}", "Idempotency-Key": key}


async def run():
    from app.config import settings
    from app.database import engine
    from app.routers import loans
    from app.webhooks import _target, deliver_one

    for url in ["http://example.org", "https://user@library.test", "https://library.test/?key=x",
                "https://library.test:bad", "https://library.test:65536"]:
        with patch.object(settings, "webhook_url", url):
            try:
                _target()
            except ValueError:
                pass
            else:
                raise AssertionError("Invalid destination accepted")

    async def scalar(query):
        async with engine.begin() as conn:
            return (await conn.execute(text(query))).scalar_one()

    async def due():
        async with engine.begin() as conn:
            await conn.execute(text("UPDATE vowfox_deliveries SET available=0"))

    api = FastAPI()
    api.include_router(loans.router)
    transport = ASGITransport(app=api, raise_app_exceptions=False)
    path = "/subscriptions/create_loan"
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        async def submit(subject="reader", key="one"):
            return await client.post("/loans", headers=headers(subject, key),
                                     json={"title": "Clouds", "days": 7})

        assert (await client.put(path)).status_code == 401
        assert (await client.put(path, headers=headers(""))).status_code == 401
        for _ in range(2):
            assert (await client.put(path, headers=headers())).status_code == 204
        assert (await client.delete(path, headers=headers("second"))).status_code == 204
        assert (await submit("second")).status_code == 201
        assert await scalar("SELECT COUNT(*) FROM vowfox_deliveries") == 0

        enqueue = loans.enqueue

        async def rollback(*args):
            await enqueue(*args)
            raise RuntimeError("interrupt after enqueue")

        with patch.object(loans, "enqueue", rollback):
            assert (await submit()).status_code == 500
        assert await scalar("SELECT COUNT(*) FROM loans") == 1
        assert await scalar("SELECT COUNT(*) FROM vowfox_deliveries") == 0
        created = await submit()
        assert created.status_code == 201, created.text
        assert (await submit()).json() == created.json()
        assert await scalar("SELECT COUNT(*) FROM vowfox_deliveries") == 1

        async with AsyncClient(trust_env=False) as receiver:
            Receiver.replies.extend([503, 204])
            assert await deliver_one(receiver)
            assert await scalar("SELECT outcome FROM vowfox_deliveries") == "pending"
            await due()
            assert await deliver_one(receiver)
            assert await scalar("SELECT outcome FROM vowfox_deliveries") == "sent"
            assert await scalar("SELECT attempts FROM vowfox_deliveries") == 2
            assert Receiver.attempts[0] == Receiver.attempts[1]
            assert len(Receiver.events) == 1
            event = next(iter(Receiver.events.values()))
            assert event["type"] == "CreateLoan.succeeded"
            assert event["data"] == {"id": created.json()["id"]}
            assert not await deliver_one(receiver)
            assert (await submit(key="fail")).status_code == 201
            Receiver.replies.extend([503] * 5)
            for _ in range(5):
                await due()
                assert await deliver_one(receiver)
            assert await scalar("SELECT COUNT(*) FROM vowfox_deliveries WHERE outcome='failed'") == 1
            assert not await deliver_one(receiver)
            assert (await submit(key="cancel")).status_code == 201
            assert (await client.delete(path, headers=headers())).status_code == 204
            assert not await deliver_one(receiver)
            assert (await submit(key="after")).status_code == 201
            assert await scalar("SELECT COUNT(*) FROM vowfox_deliveries") == 0
    await engine.dispose()


with HTTPServer(("127.0.0.1", 0), Receiver) as server:
    os.environ["WEBHOOK_URL"] = f"http://127.0.0.1:{server.server_port}/events"
    os.environ["WEBHOOK_SECRET"] = "whsec_" + base64.b64encode(secrets.token_bytes(32)).decode()
    thread = Thread(target=server.serve_forever)
    thread.start()
    try:
        asyncio.run(run())
    finally:
        server.shutdown()
        thread.join()
