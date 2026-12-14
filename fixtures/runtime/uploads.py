"""Run against the generated archive after applying its Alembic migration."""

import asyncio
from base64 import b64decode

from fastapi import FastAPI
from httpx import ASGITransport, AsyncClient
from sqlalchemy import select
from sqlalchemy.ext.asyncio import AsyncSession

from app.database import engine
from app.models.scan import Scan
from app.routers.scans import router


async def run():
    service = FastAPI()
    service.include_router(router)
    operation = service.openapi()["paths"]["/scans"]["post"]
    content = operation["requestBody"]["content"]["multipart/form-data"]
    assert content["encoding"]["file"]["contentType"] == "application/pdf"
    assert set(content["schema"]["required"]) == {"file", "title", "pages", "extras"}
    assert content["schema"]["properties"]["extras"]["items"]["format"] == "binary"
    data = bytes(range(256))
    pdf = ("file", ("ignore.pdf", data, "application/pdf; version=1.7"))
    cover = ("cover", ("cover.png", b"", "image/png"))
    extra = ("extras", ("a.bin", b"a", "application/octet-stream"))
    second = ("extras", ("b.bin", b"b", "application/octet-stream"))
    fields = {"title": "Clouds", "pages": "7"}
    transport = ASGITransport(app=service)
    async with AsyncClient(transport=transport, base_url="http://test") as client:
        async def submit(*parts, form=fields, status=422):
            response = await client.post("/scans", data=form, files=list(parts))
            assert response.status_code == status, (response.status_code, response.text[:300])
            return response.json()

        first = await submit(pdf, cover, extra, second, status=201)
        assert b64decode(first["file"]) == data and first["pages"] == 7
        assert first["cover"] == ""
        assert list(map(b64decode, first["extras"])) == [b"a", b"b"]
        assert (await submit(pdf, extra, status=201))["cover"] is None
        await submit(cover, extra)
        await submit(pdf)
        await submit(pdf, pdf, extra)
        await submit(pdf, extra, extra, extra, extra, extra)
        await submit(pdf, extra, form={**fields, "pages": "NaN"})
        await submit(pdf, extra, form={**fields, "unknown": "no"})
        await submit(("file", (None, "text")), extra)
        await submit(("file", ("bad.png", data, "image/png")), extra, status=415)
        for size in (2**20 + 1, 8 * 2**20):
            await submit(("file", ("big.pdf", bytes(size), "application/pdf")), extra, status=413)
        assert (await client.post("/scans", json=fields)).status_code == 415
        invalid = await client.post("/scans", headers={"Content-Type": "multipart/form-data"})
        assert invalid.status_code == 400
    async with AsyncSession(engine) as session:
        rows = (await session.scalars(select(Scan).order_by(Scan.id))).all()
        assert len(rows) == 2
        assert b64decode(rows[0].file) == data and rows[0].extras == first["extras"]
        assert rows[0].cover == "" and rows[1].cover is None
    await engine.dispose()


asyncio.run(run())
