"""Tests for the MinIO readiness probe exposed to the backend."""

from unittest.mock import MagicMock, patch

import httpx
import pytest
from fastapi.testclient import TestClient

from app.api import admin_router


@pytest.fixture
def client():
    with patch("app.api.model_manager.ModelManager.load_latest", MagicMock()), patch(
        "app.api.model_manager.ModelManager.watch_for_reloads", MagicMock()
    ):
        from app.main import app

        with TestClient(app) as test_client:
            yield test_client


@pytest.fixture(autouse=True)
def endpoint(monkeypatch):
    monkeypatch.setattr(admin_router, "MINIO_ENDPOINT", "http://minio:9000/")


def probe(client, monkeypatch, outcome):
    calls = []

    async def fake_get(_self, url, **_kwargs):
        calls.append(url)
        if isinstance(outcome, Exception):
            raise outcome
        return httpx.Response(outcome)

    monkeypatch.setattr(httpx.AsyncClient, "get", fake_get)
    response = client.get("/admin/minio-health")
    return response, calls


def test_ready_when_minio_readiness_succeeds(client, monkeypatch):
    response, calls = probe(client, monkeypatch, 200)

    assert response.json() == {"status": "ready"}
    assert calls == ["http://minio:9000/minio/health/ready"]


@pytest.mark.parametrize(
    "outcome", [503, httpx.ConnectTimeout("slow"), httpx.ConnectError("down")]
)
def test_unavailable_when_minio_check_fails(client, monkeypatch, outcome):
    response, _ = probe(client, monkeypatch, outcome)

    assert response.json() == {"status": "unavailable"}


def test_unavailable_when_endpoint_is_not_configured(client, monkeypatch):
    monkeypatch.setattr(admin_router, "MINIO_ENDPOINT", None)

    assert client.get("/admin/minio-health").json() == {"status": "unavailable"}


def test_probe_requires_internal_key_outside_dev(client, monkeypatch):
    monkeypatch.setattr(admin_router, "ENV", "prod")
    monkeypatch.setattr(admin_router, "INTERNAL_API_KEY", "expected")

    assert client.get("/admin/minio-health").status_code == 401


def test_probe_timeouts_come_from_environment(monkeypatch):
    import importlib

    from app import config

    monkeypatch.setenv("MINIO_PROBE_TIMEOUT_SECONDS", "7")
    monkeypatch.setenv("MINIO_PROBE_CONNECT_TIMEOUT_SECONDS", "4")
    importlib.reload(config)
    try:
        assert config.MINIO_PROBE_TIMEOUT_SECONDS == 7.0
        assert config.MINIO_PROBE_CONNECT_TIMEOUT_SECONDS == 4.0
    finally:
        monkeypatch.undo()
        importlib.reload(config)
