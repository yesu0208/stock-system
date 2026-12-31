package arile.toy.stocksystem.accountserver.lua.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.script.DefaultRedisScript;

@Configuration
public class AccountLuaConfig {

    /**
     * 현금 예약. KEYS[2](요청 결과 키, AccountRequestKey)를 주면 같은 요청은 처음 결과(1/0)를 그대로 돌려줌
     * → stock-server 가 타임아웃 뒤 같은 requestId 로 재시도해도 두 번 예약되지 않음
     * ARGV[1] 금액, ARGV[2] 결과 키 TTL(초, KEYS[2] 가 있을 때만)
     */
    @Bean
    public DefaultRedisScript<Long> reserveCashScript() {
        return new DefaultRedisScript<>("""
            if #KEYS >= 2 then
                local prev = redis.call('GET', KEYS[2])
                if prev then
                    return tonumber(prev)
                end
            end

            local available = tonumber(redis.call('HGET', KEYS[1], 'availableCash') or '0')
            local amount = tonumber(ARGV[1])

            local result = 0
            if available >= amount then
                -- 음수는 (0 - x) 로 만듦: x 가 0 일 때 -x 는 Lua 의 -0 이 되어 Redis 가 "-0" 을 정수로 거부함
                redis.call('HINCRBY', KEYS[1], 'availableCash', 0 - amount)
                redis.call('HINCRBY', KEYS[1], 'reservedCash', amount)
                result = 1
            end

            if #KEYS >= 2 then
                redis.call('SET', KEYS[2], tostring(result), 'EX', tonumber(ARGV[2]))
            end
            return result
        """, Long.class);
    }

    /**
     * 예약 현금 환불. KEYS[2](요청 결과 키)를 주면 같은 환불은 한 번만 반영
     * ARGV[1] 금액, ARGV[2] 결과 키 TTL(초, KEYS[2] 가 있을 때만), ARGV[3] 예약 시각(epoch ms, 선택)
     * 반환 1 = 환불, 0 = 예약금이 환불액보다 적음,
     *      3 = 정산 이전 예약의 환불(예약 시각 <= 계좌의 settledAt) → 정산이 이미 풀었으므로 아무것도 하지 않음
     *          (예약금 합계에서 빼면 오늘 새로 잡힌 다른 예약이 풀려 버림)
     */
    @Bean
    public DefaultRedisScript<Long> refundCashScript() {
        return new DefaultRedisScript<>("""
            if #KEYS >= 2 then
                local prev = redis.call('GET', KEYS[2])
                if prev then
                    return tonumber(prev)
                end
            end

            local result = 0
            local settledAt = redis.call('HGET', KEYS[1], 'settledAt')
            if ARGV[3] and ARGV[3] ~= '' and settledAt and tonumber(ARGV[3]) <= tonumber(settledAt) then
                result = 3
            else
                local reserved = tonumber(redis.call('HGET', KEYS[1], 'reservedCash') or '0')
                local refund = tonumber(ARGV[1])
                if reserved >= refund then
                    redis.call('HINCRBY', KEYS[1], 'reservedCash', 0 - refund)
                    redis.call('HINCRBY', KEYS[1], 'availableCash', refund)
                    result = 1
                end
            end

            if #KEYS >= 2 then
                redis.call('SET', KEYS[2], tostring(result), 'EX', tonumber(ARGV[2]))
            end
            return result
        """, Long.class);
    }

    /**
     * 매도 가능 수량 예약. KEYS[2](요청 결과 키)를 주면 같은 요청은 처음 결과를 그대로 돌려줌
     * ARGV[1] 수량, ARGV[2] 종목코드, ARGV[3] 결과 키 TTL(초, KEYS[2] 가 있을 때만)
     */
    @Bean
    public DefaultRedisScript<Long> reserveStockScript() {
        return new DefaultRedisScript<>(
                """
                if #KEYS >= 2 then
                    local prev = redis.call('GET', KEYS[2])
                    if prev then
                        return tonumber(prev)
                    end
                end

                local stockCode = ARGV[2]
                local qtyToReserve = tonumber(ARGV[1])
                local result = 0

                local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                if stocksJson and stocksJson ~= '' then
                    local stocks = cjson.decode(stocksJson)
                    local stock = stocks[stockCode]

                    if stock then
                        local available = tonumber(stock.availableQuantity or stock.quantity or 0)
                        if available >= qtyToReserve then
                            stock.availableQuantity = available - qtyToReserve
                            stocks[stockCode] = stock
                            redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                            result = 1
                        end
                    end
                end

                if #KEYS >= 2 then
                    redis.call('SET', KEYS[2], tostring(result), 'EX', tonumber(ARGV[3]))
                end
                return result
                """,
                Long.class
        );
    }

    /**
     * 예약 수량 환불. KEYS[2](요청 결과 키)를 주면 같은 환불은 한 번만 반영,
     * 매도 가능 수량이 보유 수량을 넘지 않게 보정 (장 마감 정산으로 이미 풀린 뒤 늦게 도착한 환불 대비)
     * ARGV[1] 수량, ARGV[2] 종목코드, ARGV[3] 결과 키 TTL(초, KEYS[2] 가 있을 때만), ARGV[4] 예약 시각(epoch ms, 선택)
     * 반환 1 = 환불, 0 = 보유 종목 없음, 3 = 정산 이전 예약의 환불 → 아무것도 하지 않음
     */
    @Bean
    public DefaultRedisScript<Long> refundStockScript() {
        return new DefaultRedisScript<>(
                """
                if #KEYS >= 2 then
                    local prev = redis.call('GET', KEYS[2])
                    if prev then
                        return tonumber(prev)
                    end
                end

                local stockCode = ARGV[2]
                local qtyToRefund = tonumber(ARGV[1])
                local result = 0

                local settledAt = redis.call('HGET', KEYS[1], 'settledAt')
                local stale = ARGV[4] and ARGV[4] ~= '' and settledAt and tonumber(ARGV[4]) <= tonumber(settledAt)

                local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                if stale then
                    result = 3
                elseif stocksJson and stocksJson ~= '' then
                    local stocks = cjson.decode(stocksJson)
                    local stock = stocks[stockCode]

                    if stock then
                        local available = tonumber(stock.availableQuantity or stock.quantity or 0)
                        local quantity = tonumber(stock.quantity or 0)
                        local refunded = available + qtyToRefund
                        if refunded > quantity then
                            refunded = quantity
                        end
                        stock.availableQuantity = refunded
                        stocks[stockCode] = stock
                        redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                        result = 1
                    end
                end

                if #KEYS >= 2 then
                    redis.call('SET', KEYS[2], tostring(result), 'EX', tonumber(ARGV[3]))
                end
                return result
                """,
                Long.class
        );
    }

    /**
     * 결과를 모르는 현금 예약 무효화
     * stock-server 가 예약 요청의 응답을 끝내 받지 못했을 때(타임아웃 반복) 보냄.
     * KEYS[1] = account:{username}, KEYS[2] = 그 예약의 요청 결과 키, KEYS[3] = 무효화 표시 키
     * ARGV[1] 금액, ARGV[2] TTL(초), ARGV[3] 예약 시각(epoch ms, 선택)
     * 반환: 1 = 예약돼 있던 것을 되돌림, 2 = 이미 무효화함, 3 = 예약된 적 없음(늦게 도착할 예약은 실패하도록 고정),
     *       4 = 정산 이전 예약 → 정산이 이미 풀었으므로 잔고는 건드리지 않고 표시만
     */
    @Bean
    public DefaultRedisScript<Long> voidCashReservationScript() {
        return new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[3]) == 1 then
                return 2
            end

            local ttl = tonumber(ARGV[2])
            local prev = redis.call('GET', KEYS[2])

            if not prev then
                redis.call('SET', KEYS[2], '0', 'EX', ttl)
                redis.call('SET', KEYS[3], '1', 'EX', ttl)
                return 3
            end

            local result = 1
            if prev == '1' then
                local settledAt = redis.call('HGET', KEYS[1], 'settledAt')
                if ARGV[3] and ARGV[3] ~= '' and settledAt and tonumber(ARGV[3]) <= tonumber(settledAt) then
                    result = 4
                else
                    local reserved = tonumber(redis.call('HGET', KEYS[1], 'reservedCash') or '0')
                    local amount = tonumber(ARGV[1])
                    -- 예약금이 그보다 적으면 남은 만큼만 (현금이 생기지 않도록)
                    if reserved < amount then
                        amount = reserved
                    end
                    redis.call('HINCRBY', KEYS[1], 'reservedCash', 0 - amount)
                    redis.call('HINCRBY', KEYS[1], 'availableCash', amount)
                end
            end

            -- 무효화한 예약의 결과를 실패(0)로 바꿔 둠: 같은 requestId 로 다시 예약을 요청해도 '예약됨'으로 착각하지 않게
            redis.call('SET', KEYS[2], '0', 'EX', ttl)
            redis.call('SET', KEYS[3], '1', 'EX', ttl)
            return result
        """, Long.class);
    }

    /**
     * 결과를 모르는 수량 예약 무효화 (voidCashReservationScript 와 같은 규칙)
     * ARGV[1] 수량, ARGV[2] 종목코드, ARGV[3] TTL(초), ARGV[4] 예약 시각(epoch ms, 선택)
     */
    @Bean
    public DefaultRedisScript<Long> voidStockReservationScript() {
        return new DefaultRedisScript<>(
                """
                if redis.call('EXISTS', KEYS[3]) == 1 then
                    return 2
                end

                local ttl = tonumber(ARGV[3])
                local prev = redis.call('GET', KEYS[2])

                if not prev then
                    redis.call('SET', KEYS[2], '0', 'EX', ttl)
                    redis.call('SET', KEYS[3], '1', 'EX', ttl)
                    return 3
                end

                local result = 1
                local settledAt = redis.call('HGET', KEYS[1], 'settledAt')
                if prev == '1' and ARGV[4] and ARGV[4] ~= '' and settledAt and tonumber(ARGV[4]) <= tonumber(settledAt) then
                    result = 4
                elseif prev == '1' then
                    local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                    if stocksJson and stocksJson ~= '' then
                        local stocks = cjson.decode(stocksJson)
                        local stock = stocks[ARGV[2]]
                        if stock then
                            local available = tonumber(stock.availableQuantity or stock.quantity or 0)
                            local quantity = tonumber(stock.quantity or 0)
                            local refunded = available + tonumber(ARGV[1])
                            if refunded > quantity then
                                refunded = quantity
                            end
                            stock.availableQuantity = refunded
                            stocks[ARGV[2]] = stock
                            redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                        end
                    end
                end

                -- 무효화한 예약의 결과를 실패(0)로 바꿔 둠 (같은 requestId 재요청 대비)
                redis.call('SET', KEYS[2], '0', 'EX', ttl)
                redis.call('SET', KEYS[3], '1', 'EX', ttl)
                return result
                """,
                Long.class
        );
    }

    /**
     * 매수 체결 반영
     * KEYS[1] = account:{username}, KEYS[2] = 체결 반영 표시 키 (AppliedTradeKey)
     * ARGV[1] 총수량, ARGV[2] 총매입액, ARGV[3] 총원가, ARGV[4] 종목코드,
     * ARGV[5] 이번 체결 수량, ARGV[6] 예약 해제액, ARGV[7] 가용현금 반환액, ARGV[8] 표시 키 TTL(초)
     * 반환: 1 = 반영, 2 = 이미 반영된 체결(재시도) → 아무것도 하지 않음, 0 = 예약 부족
     */
    @Bean
    public DefaultRedisScript<Long> buyTradeScript() {
        return new DefaultRedisScript<>(
                """
                -- DB 커밋 실패 후 재시도돼도 Redis 에 두 번 반영되지 않도록 체결 단위로 한 번만 실행
                if redis.call('EXISTS', KEYS[2]) == 1 then
                    return 2
                end

                local reservedDecrease = tonumber(ARGV[6])
                local reserved = tonumber(redis.call('HGET', KEYS[1], 'reservedCash') or '0')
                if reserved < reservedDecrease then
                    return 0
                end

                redis.call('HINCRBY', KEYS[1], 'reservedCash', 0 - reservedDecrease)
                redis.call('HINCRBY', KEYS[1], 'availableCash', tonumber(ARGV[7]))

                local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                local stocks = {}
                if stocksJson and stocksJson ~= '' then
                    stocks = cjson.decode(stocksJson)
                end

                local stockCode = ARGV[4]
                local old = stocks[stockCode]

                -- availableQuantity 를 총수량으로 덮어쓰면 매도 주문으로 잡아둔 수량까지 풀려 이중 매도가 된다
                -- 매도 대기 수량은 그대로 두고 이번 체결 수량만 매도 가능 수량에 더함
                local oldAvailable = 0
                if old then
                    oldAvailable = tonumber(old.availableQuantity or old.quantity or 0)
                end

                stocks[stockCode] = {
                    quantity = tonumber(ARGV[1]),
                    totalAmount = tonumber(ARGV[2]),
                    totalCostAmount = tonumber(ARGV[3]),
                    availableQuantity = oldAvailable + tonumber(ARGV[5])
                }

                redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[8]))
                return 1
                """,
                Long.class
        );
    }

    /**
     * 매도 체결 반영 (대금 반영과 수수료·세금 차감을 한 번에)
     * KEYS[1] = account:{username}, KEYS[2] = 체결 반영 표시 키 (AppliedTradeKey)
     * ARGV[1] 남은 수량, ARGV[2] 남은 매입액, ARGV[3] 남은 원가, ARGV[4] 종목코드,
     * ARGV[5] 가용현금 증가액(체결대금 - 수수료 - 세금), ARGV[6] 표시 키 TTL(초)
     * 반환: 1 = 반영, 2 = 이미 반영된 체결(재시도)
     */
    @Bean
    public DefaultRedisScript<Long> sellTradeScript() {
        return new DefaultRedisScript<>(
                """
                if redis.call('EXISTS', KEYS[2]) == 1 then
                    return 2
                end

                -- 대금 반영과 비용 차감을 따로 쓰면, 두 번째 쓰기가 실패한 뒤 재시도할 때 대금이 두 번 들어간다
                redis.call('HINCRBY', KEYS[1], 'availableCash', tonumber(ARGV[5]))

                local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                local stocks = {}
                if stocksJson and stocksJson ~= '' then
                    stocks = cjson.decode(stocksJson)
                end

                local newQty = tonumber(ARGV[1])
                local stockCode = ARGV[4]

                if stocks[stockCode] then

                    local oldStock = stocks[stockCode]

                    if newQty > 0 then
                        -- 매도 가능 수량은 주문 시 이미 예약(차감)돼 있으므로 그대로 유지, 총수량을 넘지 않게만 보정
                        local available = tonumber(oldStock.availableQuantity or 0)
                        if available > newQty then
                            available = newQty
                        end
                        stocks[stockCode] = {
                            quantity = newQty,
                            totalAmount = tonumber(ARGV[2]),
                            totalCostAmount = tonumber(ARGV[3]),
                            availableQuantity = available
                        }
                    else
                        stocks[stockCode] = nil
                    end
                end

                redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[6]))
                return 1
                """,
                Long.class
        );
    }

    /**
     * 레버리지 매수 체결 정산. KEYS[2](반영 표시 키)를 주면 같은 체결은 한 번만 반영
     * ARGV[1] 예약 해제액, ARGV[2] 가용현금 반환액, ARGV[3] 표시 키 TTL(초, KEYS[2] 가 있을 때만)
     */
    @Bean
    public DefaultRedisScript<Long> settleLeverageBuyScript() {
        return new DefaultRedisScript<>("""
            if #KEYS >= 2 and redis.call('EXISTS', KEYS[2]) == 1 then
                return 2
            end

            local reservedDecrease = tonumber(ARGV[1])
            local availableIncrease = tonumber(ARGV[2])

            local reserved = tonumber(redis.call('HGET', KEYS[1], 'reservedCash') or '0')
            if reserved < reservedDecrease then
                return 0
            end

            redis.call('HINCRBY', KEYS[1], 'reservedCash', 0 - reservedDecrease)
            redis.call('HINCRBY', KEYS[1], 'availableCash', availableIncrease)

            if #KEYS >= 2 then
                redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[3]))
            end
            return 1
        """, Long.class);
    }

    /** 가용현금 증가. KEYS[2](반영 표시 키)를 주면 한 번만 반영. ARGV[1] 금액, ARGV[2] TTL(초) */
    @Bean
    public DefaultRedisScript<Long> creditAvailableCashScript() {
        return new DefaultRedisScript<>("""
            if #KEYS >= 2 and redis.call('EXISTS', KEYS[2]) == 1 then
                return 2
            end

            local amount = tonumber(ARGV[1])
            redis.call('HINCRBY', KEYS[1], 'availableCash', amount)

            if #KEYS >= 2 then
                redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[2]))
            end
            return 1
        """, Long.class);
    }

    /** 가용현금 무조건 차감. KEYS[2](반영 표시 키)를 주면 한 번만 반영. ARGV[1] 금액, ARGV[2] TTL(초) */
    @Bean
    public DefaultRedisScript<Long> debitAvailableCashScript() {
        return new DefaultRedisScript<>("""
            if #KEYS >= 2 and redis.call('EXISTS', KEYS[2]) == 1 then
                return 2
            end

            local amount = tonumber(ARGV[1])
            redis.call('HINCRBY', KEYS[1], 'availableCash', 0 - amount)

            if #KEYS >= 2 then
                redis.call('SET', KEYS[2], '1', 'EX', tonumber(ARGV[2]))
            end
            return 1
        """, Long.class);
    }

    /**
     * 레버리지 포지션 하나만 원자적으로 바꿈 (account:leverage:{u} 의 positions JSON 안의 한 항목)
     * 예약·환불(웹 스레드)과 체결 반영(스트림)이 동시에 돌아도 서로의 변경을 덮어쓰지 않게 Redis 안에서 처리
     * KEYS[1] account:leverage:{username}
     * ARGV[1] 포지션 키 ({종목}:{레버리지})
     * ARGV[2] 포지션 JSON (빈 문자열이면 삭제)
     * 저장된 JSON 이 깨져 있으면 빈 목록에서 시작 (Java getPositions 와 같은 처리)
     */
    @Bean
    public DefaultRedisScript<Long> leveragePositionUpsertScript() {
        return new DefaultRedisScript<>("""
            local raw = redis.call('HGET', KEYS[1], 'positions')
            local positions = {}
            if raw and raw ~= '' then
                local ok, decoded = pcall(cjson.decode, raw)
                if ok and type(decoded) == 'table' then
                    positions = decoded
                end
            end

            if ARGV[2] == '' then
                positions[ARGV[1]] = nil
            else
                positions[ARGV[1]] = cjson.decode(ARGV[2])
            end

            local encoded = '{}'
            if next(positions) ~= nil then
                encoded = cjson.encode(positions)
            end
            redis.call('HSET', KEYS[1], 'positions', encoded)
            return 1
        """, Long.class);
    }
}
