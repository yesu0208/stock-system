package arile.toy.stocksystem.stockserver.market.phase;

import arile.toy.stocksystem.stockserver.sharding.StockGroupProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.LocalDate;

@Component
@RequiredArgsConstructor
public class AfterMarketCloseCoordinator {

    private static final String CLOSE_GROUP = "CLOSE";
    private static final Duration TTL = Duration.ofHours(2);

    private final StringRedisTemplate redisTemplate;
    private final StockGroupProperties stockGroupProperties;

    // 이 서버의 그룹 이름 (완료 표시에 씀)
    @Value("${server.group}")
    private String serverGroup;

    // 완료한 그룹 이름을 집합에 넣음 (INCR 로 세면 같은 그룹이 재시작·중복 실행될 때 두 번 세어 다른 그룹을 기다리지 않고 정산한다)
    private String doneGroupsKey() {
        return "after-market:close:done-groups:" + LocalDate.now();
    }

    /** 모든 그룹이 끝났을 때 정산을 한 번만 실행하기 위한 표시 */
    private String settleTriggerKey() {
        return "after-market:close:settle-trigger:" + LocalDate.now();
    }

    private long totalTradingGroups() {
        return stockGroupProperties.getGroups().keySet().stream()
                .filter(group -> !CLOSE_GROUP.equals(group))
                .count();
    }

    /**
     * 이 그룹의 정리 완료를 표시하고, 모든 그룹이 끝났으면 정산 담당이 될지 판단.
     * 두 그룹이 거의 동시에 끝나도 SETNX 로 한 서버만 true 를 받음 (정산·마감 알림이 두 번 나가지 않게)
     */
    public boolean markDoneAndCheckLast() {
        String key = doneGroupsKey();
        redisTemplate.opsForSet().add(key, serverGroup);
        redisTemplate.expire(key, TTL);

        Long done = redisTemplate.opsForSet().size(key);
        if (done == null || done < totalTradingGroups()) {
            return false;
        }
        return Boolean.TRUE.equals(redisTemplate.opsForValue().setIfAbsent(settleTriggerKey(), serverGroup, TTL));
    }
}
