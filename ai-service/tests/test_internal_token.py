"""
The X-Internal-Token check that protects the service when it has a public URL (e.g. a PaaS free
tier without private networking). Drives the real FastAPI app in-process, using /openapi.json as
a representative protected route since it needs no database or LLM.
"""
from __future__ import annotations

import httpx
import pytest

from app.config import get_settings
from main import app

TOKEN = "s3cret-internal-token"


@pytest.fixture
def configured_token(monkeypatch):
    monkeypatch.setenv("INTERNAL_API_TOKEN", TOKEN)
    get_settings.cache_clear()
    yield
    get_settings.cache_clear()


@pytest.fixture
def no_token(monkeypatch):
    monkeypatch.delenv("INTERNAL_API_TOKEN", raising=False)
    get_settings.cache_clear()
    yield
    get_settings.cache_clear()


async def _get(path: str, headers: dict | None = None) -> httpx.Response:
    transport = httpx.ASGITransport(app=app)
    async with httpx.AsyncClient(transport=transport, base_url="http://test") as client:
        return await client.get(path, headers=headers or {})


@pytest.mark.asyncio
async def test_protected_route_rejects_missing_token(configured_token):
    response = await _get("/openapi.json")
    assert response.status_code == 401
    assert response.json() == {"error": "Unauthorized"}


@pytest.mark.asyncio
async def test_protected_route_rejects_wrong_token(configured_token):
    response = await _get("/openapi.json", {"X-Internal-Token": "guess"})
    assert response.status_code == 401


@pytest.mark.asyncio
async def test_protected_route_accepts_the_right_token(configured_token):
    response = await _get("/openapi.json", {"X-Internal-Token": TOKEN})
    assert response.status_code == 200


@pytest.mark.asyncio
async def test_health_stays_open_for_platform_checks_and_wake_up_pings(configured_token):
    response = await _get("/health")
    assert response.status_code == 200
    assert response.json()["status"] == "ok"


@pytest.mark.asyncio
async def test_no_token_configured_keeps_the_private_network_behaviour(no_token):
    response = await _get("/openapi.json")
    assert response.status_code == 200
