"""Production authentication: the middleware and the write dependency, each on its own."""

import asyncio
import importlib
import os
import sys
from unittest.mock import AsyncMock, MagicMock, patch

import pytest
from fastapi import HTTPException
from fastapi.testclient import TestClient

import app.api.admin_router as admin_router
import app.main as main_module
from app.api.admin_router import verify_internal_key

KEY = "internal-test-key"
MISSING_WRONG_RIGHT = [
    (None, False),
    ("wrong-key", False),
    (KEY, True),
]


@pytest.fixture
def production(monkeypatch):
    for module in (main_module, admin_router):
        monkeypatch.setattr(module, "ENV", "prod")
        monkeypatch.setattr(module, "INTERNAL_API_KEY", KEY)
    return TestClient(main_module.app)


def _headers(key):
    return {} if key is None else {"X-Internal-API-Key": key}


@pytest.mark.parametrize("key, accepted", MISSING_WRONG_RIGHT)
def test_protected_endpoint_in_production(production, monkeypatch, key, accepted):
    work = MagicMock(return_value=[0.1, 0.2])
    monkeypatch.setattr(main_module, "generate_embedding", work)

    response = production.post(
        "/api/v1/ai/embeddings", json={"texts": ["one"]}, headers=_headers(key)
    )

    assert response.status_code == (200 if accepted else 401)
    assert work.called is accepted


@pytest.mark.parametrize("key, accepted", MISSING_WRONG_RIGHT)
def test_admin_write_in_production(production, monkeypatch, key, accepted):
    redis = MagicMock()
    redis.keys = AsyncMock(return_value=[b"ai:cache:1"])
    redis.delete = AsyncMock(return_value=1)
    monkeypatch.setattr(admin_router, "get_redis_client", lambda: redis)

    response = production.post("/admin/cache/flush", headers=_headers(key))

    assert response.status_code == (200 if accepted else 401)
    assert redis.delete.called is accepted


@pytest.mark.parametrize("key, accepted", MISSING_WRONG_RIGHT)
def test_write_dependency_refuses_on_its_own(monkeypatch, key, accepted):
    monkeypatch.setattr(admin_router, "ENV", "prod")
    monkeypatch.setattr(admin_router, "INTERNAL_API_KEY", KEY)

    if accepted:
        assert asyncio.run(verify_internal_key(key)) is True
        return
    with pytest.raises(HTTPException) as refused:
        asyncio.run(verify_internal_key(key))
    assert refused.value.status_code == 401


@pytest.mark.parametrize("probe", ["/health/live", "/health/consumer"])
def test_probes_stay_public_in_production(production, probe):
    assert production.get(probe).status_code != 401


@pytest.mark.parametrize("mode", ["prod", "", "prod,metrics", "staging"])
def test_every_mode_but_dev_requires_the_internal_key(mode):
    env = {
        "ENV": mode,
        "MINIO_ENDPOINT": "http://minio:9000",
        "MINIO_ACCESS_KEY": "key",
        "MINIO_SECRET_KEY": "secret",
        "RABBITMQ_USERNAME": "user",
        "RABBITMQ_PASSWORD": "password",
    }
    original = sys.modules.pop("app.config", None)
    try:
        with patch.dict(os.environ, env, clear=True):
            with pytest.raises(RuntimeError, match="INTERNAL_API_KEY"):
                importlib.import_module("app.config")
    finally:
        sys.modules["app.config"] = original
