"""
account-server Lua 스크립트 실제 Redis 검증

AccountLuaConfig.java 의 텍스트 블록에서 Lua 를 그대로 꺼내 실제 Redis 로 실행한다
(Java 단위 테스트는 RedisTemplate 을 mock 하므로 스크립트 자체는 검증하지 못함).

실행:
  redis-server --port 6390 --daemonize yes
  pip install redis pytest
  REDIS_PORT=6390 pytest backend/account-server/src/test/lua -q
"""
import json
import os
import pathlib
import re

import pytest
import redis

CONFIG = (pathlib.Path(__file__).resolve().parents[2]
          / "main/java/arile/toy/stocksystem/accountserver/lua/config/AccountLuaConfig.java")
TTL = "604800"


def load_scripts():
    src = CONFIG.read_text(encoding="utf-8")
    scripts = {}
    for m in re.finditer(r'public DefaultRedisScript<Long> (\w+)\(\)\s*\{\s*return new DefaultRedisScript<>\(\s*"""(.*?)"""', src, re.S):
        scripts[m.group(1)] = m.group(2)
    return scripts


SCRIPTS = load_scripts()


@pytest.fixture()
def r():
    client = redis.Redis(port=int(os.environ.get("REDIS_PORT", "6390")), decode_responses=True)
    client.flushdb()
    yield client
    client.flushdb()


def run(r, name, keys, args):
    return r.eval(SCRIPTS[name], len(keys), *keys, *[str(a) for a in args])


def stocks(r):
    raw = r.hget("account:u1", "stocks")
    return json.loads(raw) if raw else {}


def seed(r, available=1_000_000, reserved=0, stock=None):
    r.hset("account:u1", mapping={"availableCash": available, "reservedCash": reserved})
    if stock is not None:
        r.hset("account:u1", "stocks", json.dumps(stock))


def test_all_scripts_found():
    for name in ("reserveCashScript", "refundCashScript", "reserveStockScript", "refundStockScript",
                 "voidCashReservationScript", "voidStockReservationScript",
                 "buyTradeScript", "sellTradeScript", "settleLeverageBuyScript",
                 "creditAvailableCashScript", "debitAvailableCashScript"):
        assert name in SCRIPTS, name


def test_buy_keeps_shares_reserved_for_pending_sell(r):
    # 10주 보유 중 4주를 매도 주문으로 예약(available 6) → 5주 추가 매수 체결
    seed(r, available=0, reserved=500_000,
         stock={"005930": {"quantity": 10, "totalAmount": 700_000, "totalCostAmount": 700_105, "availableQuantity": 6}})
    res = run(r, "buyTradeScript", ["account:u1", "account:applied:trade:005930:1"],
              [15, 1_050_000, 1_050_158, "005930", 5, 350_053, 0, TTL])
    assert res == 1
    s = stocks(r)["005930"]
    assert s["quantity"] == 15
    assert s["availableQuantity"] == 11   # 총수량(15)으로 덮어쓰면 매도 대기 4주가 풀린다
    assert int(r.hget("account:u1", "reservedCash")) == 500_000 - 350_053


def test_buy_first_purchase(r):
    seed(r, available=0, reserved=100_000)
    assert run(r, "buyTradeScript", ["account:u1", "k1"], [3, 90_000, 90_014, "000660", 3, 90_014, 0, TTL]) == 1
    assert stocks(r)["000660"]["availableQuantity"] == 3


def test_buy_is_applied_once(r):
    seed(r, available=0, reserved=200_000)
    args = [2, 100_000, 100_015, "005930", 2, 100_015, 0, TTL]
    assert run(r, "buyTradeScript", ["account:u1", "kb"], args) == 1
    assert run(r, "buyTradeScript", ["account:u1", "kb"], args) == 2   # 같은 tradeId 재시도는 무시
    assert int(r.hget("account:u1", "reservedCash")) == 200_000 - 100_015
    assert stocks(r)["005930"]["availableQuantity"] == 2
    assert r.ttl("kb") > 0


def test_buy_insufficient_reserve_does_not_mark_applied(r):
    seed(r, available=0, reserved=10)
    assert run(r, "buyTradeScript", ["account:u1", "kx"], [1, 100, 100, "005930", 1, 101, 0, TTL]) == 0
    assert r.exists("kx") == 0   # 실패 시 표시 키를 남기지 않아야 재시도 가능


def test_sell_credits_net_once(r):
    seed(r, available=0, reserved=0,
         stock={"005930": {"quantity": 10, "totalAmount": 700_000, "totalCostAmount": 700_105, "availableQuantity": 6}})
    args = [6, 420_000, 420_063, "005930", 279_398, TTL]   # 4주 체결, 대금 280,000 - 비용 602
    assert run(r, "sellTradeScript", ["account:u1", "ks"], args) == 1
    assert run(r, "sellTradeScript", ["account:u1", "ks"], args) == 2
    assert int(r.hget("account:u1", "availableCash")) == 279_398
    s = stocks(r)["005930"]
    assert s["quantity"] == 6 and s["availableQuantity"] == 6


def test_sell_all_removes_stock(r):
    seed(r, stock={"005930": {"quantity": 2, "totalAmount": 1, "totalCostAmount": 1, "availableQuantity": 0}})
    assert run(r, "sellTradeScript", ["account:u1", "ks2"], [0, 0, 0, "005930", 100, TTL]) == 1
    assert "005930" not in stocks(r)


def test_leverage_and_cash_scripts_optional_key(r):
    seed(r, available=1000, reserved=5000)
    # 표시 키 없이 호출(이자 등 표시 키를 쓰지 않는 호출) → 매번 반영
    assert run(r, "debitAvailableCashScript", ["account:u1"], [100]) == 1
    assert run(r, "debitAvailableCashScript", ["account:u1"], [100]) == 1
    assert int(r.hget("account:u1", "availableCash")) == 800
    # 표시 키와 함께 → 한 번만
    assert run(r, "creditAvailableCashScript", ["account:u1", "kc"], [50, TTL]) == 1
    assert run(r, "creditAvailableCashScript", ["account:u1", "kc"], [50, TTL]) == 2
    assert run(r, "settleLeverageBuyScript", ["account:u1", "kl"], [3000, 1000, TTL]) == 1
    assert run(r, "settleLeverageBuyScript", ["account:u1", "kl"], [3000, 1000, TTL]) == 2
    assert int(r.hget("account:u1", "reservedCash")) == 2000
    assert int(r.hget("account:u1", "availableCash")) == 1850
    assert run(r, "settleLeverageBuyScript", ["account:u1"], [9_999_999, 0]) == 0


# ---------------------------------------------------------------- 예약·환불 멱등, 무효화

def test_reserve_cash_same_request_returns_first_result(r):
    seed(r, available=1000, reserved=0)
    assert run(r, "reserveCashScript", ["account:u1", "rq1"], [600, TTL]) == 1
    assert run(r, "reserveCashScript", ["account:u1", "rq1"], [600, TTL]) == 1   # 재시도: 다시 예약하지 않음
    assert int(r.hget("account:u1", "availableCash")) == 400
    assert int(r.hget("account:u1", "reservedCash")) == 600
    assert run(r, "reserveCashScript", ["account:u1", "rq2"], [600, TTL]) == 0   # 잔액 부족
    assert run(r, "reserveCashScript", ["account:u1", "rq2"], [100, TTL]) == 0   # 같은 요청은 처음 결과(실패) 유지
    assert run(r, "reserveCashScript", ["account:u1"], [100]) == 1               # 키 없이 호출하면 기존 동작


def test_refund_cash_once(r):
    seed(r, available=0, reserved=500)
    assert run(r, "refundCashScript", ["account:u1", "rf1"], [300, TTL]) == 1
    assert run(r, "refundCashScript", ["account:u1", "rf1"], [300, TTL]) == 1
    assert int(r.hget("account:u1", "availableCash")) == 300
    assert int(r.hget("account:u1", "reservedCash")) == 200


def test_stock_reserve_refund_idempotent_and_capped(r):
    seed(r, stock={"005930": {"quantity": 10, "totalAmount": 1, "totalCostAmount": 1, "availableQuantity": 10}})
    assert run(r, "reserveStockScript", ["account:u1", "rs1"], [4, "005930", TTL]) == 1
    assert run(r, "reserveStockScript", ["account:u1", "rs1"], [4, "005930", TTL]) == 1
    assert stocks(r)["005930"]["availableQuantity"] == 6
    assert run(r, "refundStockScript", ["account:u1", "rr1"], [4, "005930", TTL]) == 1
    assert run(r, "refundStockScript", ["account:u1", "rr1"], [4, "005930", TTL]) == 1
    assert stocks(r)["005930"]["availableQuantity"] == 10
    # 정산 뒤 늦게 도착한 환불: 보유 수량을 넘지 않음
    assert run(r, "refundStockScript", ["account:u1", "rr2"], [4, "005930", TTL]) == 1
    assert stocks(r)["005930"]["availableQuantity"] == 10
    assert run(r, "reserveStockScript", ["account:u1", "rs9"], [1, "000660", TTL]) == 0   # 없는 종목


def test_void_cash_reservation(r):
    seed(r, available=1000, reserved=0)
    # 예약은 됐지만 응답을 못 받은 경우 → 무효화하면 되돌림, 두 번째 무효화는 무시
    assert run(r, "reserveCashScript", ["account:u1", "rv1"], [700, TTL]) == 1
    assert run(r, "voidCashReservationScript", ["account:u1", "rv1", "rv1:void"], [700, TTL]) == 1
    assert run(r, "voidCashReservationScript", ["account:u1", "rv1", "rv1:void"], [700, TTL]) == 2
    assert int(r.hget("account:u1", "availableCash")) == 1000
    assert int(r.hget("account:u1", "reservedCash")) == 0
    # 예약 요청이 아직 도착하지 않은 경우 → 늦게 도착해도 실패하도록 고정
    assert run(r, "voidCashReservationScript", ["account:u1", "rv2", "rv2:void"], [500, TTL]) == 3
    assert run(r, "reserveCashScript", ["account:u1", "rv2"], [500, TTL]) == 0
    assert int(r.hget("account:u1", "availableCash")) == 1000


def test_void_cash_after_settlement_creates_no_money(r):
    seed(r, available=1000, reserved=0)
    assert run(r, "reserveCashScript", ["account:u1", "rv3"], [700, TTL]) == 1
    # 장 마감 정산: available = DB 잔고, reserved = 0
    r.hset("account:u1", mapping={"availableCash": 1000, "reservedCash": 0})
    assert run(r, "voidCashReservationScript", ["account:u1", "rv3", "rv3:void"], [700, TTL]) == 1
    assert int(r.hget("account:u1", "availableCash")) == 1000


def test_void_stock_reservation(r):
    seed(r, stock={"005930": {"quantity": 5, "totalAmount": 1, "totalCostAmount": 1, "availableQuantity": 5}})
    assert run(r, "reserveStockScript", ["account:u1", "vs1"], [3, "005930", TTL]) == 1
    assert run(r, "voidStockReservationScript", ["account:u1", "vs1", "vs1:void"], [3, "005930", TTL]) == 1
    assert run(r, "voidStockReservationScript", ["account:u1", "vs1", "vs1:void"], [3, "005930", TTL]) == 2
    assert stocks(r)["005930"]["availableQuantity"] == 5
    assert run(r, "voidStockReservationScript", ["account:u1", "vs2", "vs2:void"], [3, "005930", TTL]) == 3
    assert run(r, "reserveStockScript", ["account:u1", "vs2"], [3, "005930", TTL]) == 0


def test_zero_amounts_do_not_fail(r):
    # 부호를 붙인 0(-0)을 넘기면 Redis 가 "value is not an integer" 로 거부한다 (레버리지 매수 정산의 예약 해제액 0 등)
    seed(r, available=1000, reserved=0)
    assert run(r, "settleLeverageBuyScript", ["account:u1", "kz"], [0, -345, TTL]) == 1
    assert run(r, "debitAvailableCashScript", ["account:u1"], [0]) == 1
    assert run(r, "reserveCashScript", ["account:u1"], [0]) == 1
    assert int(r.hget("account:u1", "availableCash")) == 655


def test_void_blocks_reuse_of_same_request(r):
    # 등록 실패 보상: 예약 → 무효화(환불) 뒤 같은 requestId 로 다시 예약하면 '예약됨'이 아니라 실패여야 함
    seed(r, available=1000, reserved=0)
    assert run(r, "reserveCashScript", ["account:u1", "ru1"], [400, TTL]) == 1
    assert run(r, "voidCashReservationScript", ["account:u1", "ru1", "ru1:void"], [400, TTL]) == 1
    assert run(r, "reserveCashScript", ["account:u1", "ru1"], [400, TTL]) == 0
    assert int(r.hget("account:u1", "availableCash")) == 1000
    assert int(r.hget("account:u1", "reservedCash")) == 0


# ---------------------------------------------------------------- 정산 이전 예약의 늦은 환불·무효화

SETTLED_AT = 1_766_000_000_000          # 장 마감 정산 시각 (epoch ms)
BEFORE = SETTLED_AT - 60_000            # 정산 1분 전에 잡힌 예약
AFTER = SETTLED_AT + 60_000             # 정산 뒤(다음 거래일)에 잡힌 예약


def test_stale_cash_refund_does_not_release_todays_reservation(r):
    # 정산으로 예약금이 0 이 된 뒤, 오늘 새 주문이 700,105 를 예약한 상태
    seed(r, available=299_895, reserved=700_105)
    r.hset("account:u1", "settledAt", SETTLED_AT)
    # 어제 예약분(500,000)의 환불이 늦게 도착
    res = run(r, "refundCashScript", ["account:u1", "account:req:old-refund"], [500_000, TTL, BEFORE])
    assert res == 3
    assert int(r.hget("account:u1", "reservedCash")) == 700_105   # 오늘 예약이 풀리지 않음
    assert int(r.hget("account:u1", "availableCash")) == 299_895
    # 같은 요청을 다시 보내도 같은 결과 (처리 완료로 기억)
    assert run(r, "refundCashScript", ["account:u1", "account:req:old-refund"], [500_000, TTL, BEFORE]) == 3


def test_fresh_cash_refund_after_settlement_applies(r):
    seed(r, available=299_895, reserved=700_105)
    r.hset("account:u1", "settledAt", SETTLED_AT)
    res = run(r, "refundCashScript", ["account:u1", "account:req:new-refund"], [700_105, TTL, AFTER])
    assert res == 1
    assert int(r.hget("account:u1", "reservedCash")) == 0
    assert int(r.hget("account:u1", "availableCash")) == 1_000_000


def test_refund_without_reserved_at_keeps_old_behavior(r):
    seed(r, available=0, reserved=100)
    r.hset("account:u1", "settledAt", SETTLED_AT)
    assert run(r, "refundCashScript", ["account:u1", "account:req:r"], [100, TTL]) == 1


def test_stale_stock_refund_does_not_release_todays_sell(r):
    # 10주 중 오늘 매도 주문이 4주 예약
    seed(r, stock={"005930": {"quantity": 10, "totalAmount": 1, "totalCostAmount": 1, "availableQuantity": 6}})
    r.hset("account:u1", "settledAt", SETTLED_AT)
    res = run(r, "refundStockScript", ["account:u1", "account:req:old"], [4, "005930", TTL, BEFORE])
    assert res == 3
    assert stocks(r)["005930"]["availableQuantity"] == 6


def test_stale_void_marks_without_touching_balance(r):
    seed(r, available=0, reserved=700_105)
    r.hset("account:u1", "settledAt", SETTLED_AT)
    r.set("account:req:old-reserve", "1")   # 정산 전 예약 성공 기록
    res = run(r, "voidCashReservationScript",
              ["account:u1", "account:req:old-reserve", "account:req:old-reserve:void"], [500_000, TTL, BEFORE])
    assert res == 4
    assert int(r.hget("account:u1", "reservedCash")) == 700_105
    assert r.get("account:req:old-reserve") == "0"           # 같은 ID 재사용은 막음
    assert r.get("account:req:old-reserve:void") == "1"


def test_stale_stock_void_marks_only(r):
    seed(r, stock={"005930": {"quantity": 10, "totalAmount": 1, "totalCostAmount": 1, "availableQuantity": 6}})
    r.hset("account:u1", "settledAt", SETTLED_AT)
    r.set("account:req:old", "1")
    res = run(r, "voidStockReservationScript",
              ["account:u1", "account:req:old", "account:req:old:void"], [4, "005930", TTL, BEFORE])
    assert res == 4
    assert stocks(r)["005930"]["availableQuantity"] == 6


# ---- 레버리지 포지션 하나만 원자적으로 ----

def positions(r):
    raw = r.hget("account:leverage:u1", "positions")
    return json.loads(raw) if raw else None


def test_leverage_position_upsert_keeps_other_positions(r):
    other = {"quantity": 3, "availableQuantity": 3, "purchaseAmount": 300000, "costAmount": 300050,
             "loanAmount": 100000, "marginStatus": "NORMAL"}
    r.hset("account:leverage:u1", mapping={"positions": json.dumps({"000660:X1_5": other}), "marginStatus": "NORMAL"})
    mine = {"quantity": 10, "availableQuantity": 6, "purchaseAmount": 2500000000, "costAmount": 2500375000,
            "loanAmount": 1500000000, "marginStatus": "MARGIN_CALL"}

    assert run(r, "leveragePositionUpsertScript", ["account:leverage:u1"], ["005930:X2", json.dumps(mine)]) == 1

    assert positions(r) == {"000660:X1_5": other, "005930:X2": mine}   # 큰 금액(25억)도 정확히
    assert r.hget("account:leverage:u1", "marginStatus") == "NORMAL"     # 다른 필드는 그대로


def test_leverage_position_overwrite_and_remove(r):
    run(r, "leveragePositionUpsertScript", ["account:leverage:u1"], ["005930:X2", json.dumps({"quantity": 1})])
    run(r, "leveragePositionUpsertScript", ["account:leverage:u1"], ["005930:X2", json.dumps({"quantity": 2})])
    assert positions(r) == {"005930:X2": {"quantity": 2}}

    run(r, "leveragePositionUpsertScript", ["account:leverage:u1"], ["005930:X2", ""])
    assert r.hget("account:leverage:u1", "positions") == "{}"             # 빈 목록은 {} (Java 가 빈 맵으로 읽음)

    run(r, "leveragePositionUpsertScript", ["account:leverage:u1"], ["000660:X2", ""])   # 없는 포지션 삭제
    assert r.hget("account:leverage:u1", "positions") == "{}"


def test_leverage_position_upsert_on_broken_json_starts_empty(r):
    r.hset("account:leverage:u1", "positions", "not-json")
    run(r, "leveragePositionUpsertScript", ["account:leverage:u1"], ["005930:X2", json.dumps({"quantity": 1})])
    assert positions(r) == {"005930:X2": {"quantity": 1}}
