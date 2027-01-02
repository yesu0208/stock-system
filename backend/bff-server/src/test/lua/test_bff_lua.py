"""
bff-server Lua 스크립트 실제 Redis 검증 (토큰 버킷, 로그인 실패 잠금, OTP 번호 재사용 거부)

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
LOGIN_FAILURE = (RESOURCES / "login-failure.lua").read_text(encoding="utf-8")
TOTP_ACCEPT_STEP = (RESOURCES / "totp-accept-step.lua").read_text(encoding="utf-8")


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


# ---------------------------------------------------------------- 로그인 실패

def fail(r, key="auth:login-fail:u1", lock_ms=600000, max_failures=5):
    return r.eval(LOGIN_FAILURE, 1, key, str(lock_ms), str(max_failures))


def test_login_failure_counts_and_sets_ttl_on_first(r):
    assert fail(r) == 1
    assert 0 < r.pttl("auth:login-fail:u1") <= 600000
    assert fail(r) == 2
    assert r.get("auth:login-fail:u1") == "2"


def test_login_failure_lock_ttl_restarts_at_threshold(r):
    for _ in range(4):
        fail(r, lock_ms=600000)
    r.pexpire("auth:login-fail:u1", 1000)   # 처음 실패로부터 시간이 흘렀다고 가정
    assert fail(r, lock_ms=600000) == 5
    assert r.pttl("auth:login-fail:u1") > 590000   # 5번째 실패부터 다시 10분


def test_login_failure_key_always_has_ttl(r):
    for _ in range(7):
        fail(r)
    assert r.pttl("auth:login-fail:u1") > 0   # 만료 없는 키가 남지 않음 (영구 잠금 방지)


# ---------------------------------------------------------------- OTP 번호 재사용 거부

def accept(r, step, key="totp:last:u1", ttl_ms=120000):
    return r.eval(TOTP_ACCEPT_STEP, 1, key, str(step), str(ttl_ms))


def test_totp_step_accepted_once(r):
    assert accept(r, 100) == 1
    assert accept(r, 100) == 0   # 같은 번호(같은 시간 단계) 재사용
    assert r.get("totp:last:u1") == "100"


def test_totp_older_step_rejected_after_newer(r):
    assert accept(r, 101) == 1
    assert accept(r, 100) == 0   # 이미 다음 구간 번호를 썼으면 이전 구간 번호도 거부
    assert accept(r, 102) == 1
    assert r.get("totp:last:u1") == "102"


def test_totp_step_key_has_ttl_and_is_per_user(r):
    assert accept(r, 100, key="totp:last:a") == 1
    assert accept(r, 100, key="totp:last:b") == 1
    assert 0 < r.pttl("totp:last:a") <= 120000


def test_totp_login_failure_script_reused_for_totp_key(r):
    for _ in range(5):
        fail(r, key="totp:fail:u1")
    assert r.get("totp:fail:u1") == "5"
    assert r.pttl("totp:fail:u1") > 0
