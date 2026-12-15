"""The backend removes a purged account's buffered training samples."""

import json

from app.infrastructure.redis import client


class FakeRedis:
    def __init__(self, items: list[str]) -> None:
        self.items = items

    async def lrange(self, key: str, start: int, end: int) -> list[str]:
        return list(self.items)

    async def lrem(self, key: str, count: int, value: str) -> int:
        before = len(self.items)
        self.items = [item for item in self.items if item != value]
        return before - len(self.items)

    async def aclose(self) -> None:
        return None


def test_only_the_named_accounts_samples_are_removed(test_client, monkeypatch):
    others = json.dumps({"user_id": "u-2", "job_id": "j"})
    redis = FakeRedis(
        [json.dumps({"user_id": "u-1", "job_id": "j"}), others, "not json"]
    )
    monkeypatch.setattr(client, "get_redis_client", lambda: redis)

    response = test_client.delete("/admin/feedback-samples/u-1")

    assert response.status_code == 200
    assert response.json() == {"removed": 1}
    assert redis.items == [others, "not json"]
