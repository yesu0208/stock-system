package arile.toy.stocksystem.accountserver.lua.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.script.DefaultRedisScript;

@Configuration
public class AccountLuaConfig {

    @Bean
    public DefaultRedisScript<Long> reserveCashScript() {
        return new DefaultRedisScript<>("""
            local available = tonumber(redis.call('HGET', KEYS[1], 'availableCash') or '0')
            local amount = tonumber(ARGV[1])

            if available < amount then
                return 0
            end

            redis.call('HINCRBY', KEYS[1], 'availableCash', -amount)
            redis.call('HINCRBY', KEYS[1], 'reservedCash', amount)
            return 1
        """, Long.class);
    }

    @Bean
    public DefaultRedisScript<Long> refundCashScript() {
        return new DefaultRedisScript<>("""
            local reserved = tonumber(redis.call('HGET', KEYS[1], 'reservedCash') or '0')
            local refund = tonumber(ARGV[1])

            if reserved < refund then
                return 0
            end

            redis.call('HINCRBY', KEYS[1], 'reservedCash', -refund)
            redis.call('HINCRBY', KEYS[1], 'availableCash', refund)
            return 1
        """, Long.class);
    }

    @Bean
    public DefaultRedisScript<Long> reserveStockScript() {
        return new DefaultRedisScript<>(
                """
                local stockCode = ARGV[2]
                local qtyToReserve = tonumber(ARGV[1])
        
                local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                if not stocksJson or stocksJson == '' then
                    return 0
                end
        
                local stocks = cjson.decode(stocksJson)
                local stock = stocks[stockCode]
        
                if not stock then
                    return 0
                end
        
                local available = tonumber(stock.availableQuantity or stock.quantity or 0)
        
                if available < qtyToReserve then
                    return 0
                end
        
                stock.availableQuantity = available - qtyToReserve
        
                stocks[stockCode] = stock
                redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                return 1
                """,
                Long.class
        );
    }

    @Bean
    public DefaultRedisScript<Long> refundStockScript() {
        return new DefaultRedisScript<>(
                """
                local stockCode = ARGV[2]
                local qtyToRefund = tonumber(ARGV[1])
        
                local stocksJson = redis.call('HGET', KEYS[1], 'stocks')
                if not stocksJson or stocksJson == '' then
                    return 0
                end
        
                local stocks = cjson.decode(stocksJson)
                local stock = stocks[stockCode]
        
                if not stock then
                    return 0
                end
        
                local available = tonumber(stock.availableQuantity or stock.quantity or 0)
        
                stock.availableQuantity = available + qtyToRefund
        
                stocks[stockCode] = stock
                redis.call('HSET', KEYS[1], 'stocks', cjson.encode(stocks))
                return 1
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
}
