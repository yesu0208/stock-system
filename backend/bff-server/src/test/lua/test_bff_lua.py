"""
bff-server Lua 스크립트 실제 Redis 검증 (토큰 버킷)

스크립트 파일(src/main/resources/redis/*.lua)을 그대로 실제 Redis 로 실행한다
(Java 단위 테스트는 RedisTemplate 을 mock 하므로 스크립트 자체는 검증하지 못함).

실행:
  redis-server --port 6390 --daemonize yes
  pip install redis pytest
  REDIS_PORT=6390 pytest backend/bff-server/src/test/lua -q
"""
import os
import pathlib
import time

import pytest
import redis

RESOURCES = pathlib.Path(__file__).resolve().parents[2] / "main/resources/redis"
TOKEN_BUCKET = (RESOURCES / "token-bucket.lua").read_text(encoding="utf-8")


@pytest.fixture()
def r():
    client = redis.Redis(port=int(os.environ.get("REDIS_PORT", "6390")), decode_responses=True)
    client.flushdb()
    yield client
    client.flushdb()


def consume(r, key="rate:order:u1", capacity=3, refill=1000.0):
    return r.eval(TOKEN_BUCKET, 1, key, str(capacity), str(refill), "1")


# ---------------------------------------------------------------- 토큰 버킷

def test_bucket_allows_up_to_capacity_then_rejects(r):
    results = [consume(r, capacity=3, refill=0.001) for _ in range(5)]
    assert results == [1, 1, 1, 0, 0]


def test_bucket_refills_over_time(r):
    for _ in range(3):
        assert consume(r, capacity=3, refill=20.0) == 1
    assert consume(r, capacity=3, refill=20.0) == 0
    time.sleep(0.12)   # 초당 20개 → 0.12초면 2개 이상 회복
    assert consume(r, capacity=3, refill=20.0) == 1


def test_bucket_never_exceeds_capacity(r):
    assert consume(r, capacity=2, refill=100.0) == 1
    time.sleep(0.1)   # 초당 100개 → 10개분 회복되지만 용량 2를 넘지 않음
    results = [consume(r, capacity=2, refill=100.0) for _ in range(3)]
    assert results == [1, 1, 0]   # 세 번째는 그 사이 회복분(1개 미만)으로 부족


def test_bucket_keys_are_per_user_and_expire(r):
    assert consume(r, key="rate:order:a", capacity=1, refill=0.5) == 1
    assert consume(r, key="rate:order:a", capacity=1, refill=0.5) == 0
    assert consume(r, key="rate:order:b", capacity=1, refill=0.5) == 1
    ttl = r.pttl("rate:order:a")
    assert 0 < ttl <= 3000   # 가득 차는 시간(2초) + 1초
