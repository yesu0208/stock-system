package arile.toy.stocksystem.accountserver.leverage.repository;

import arile.toy.stocksystem.accountserver.leverage.dto.LeveragePositionInfo;
import arile.toy.stocksystem.accountserver.leverage.dto.LeverageRatio;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
@Slf4j
public class LeverageAccountRedisRepository {

    private static final String KEY_PREFIX = "account:leverage:";
    private static final String POSITIONS_FIELD = "positions";
    private static final String MARGIN_STATUS_FIELD = "marginStatus";

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;

    // 포지션 하나만 원자적으로 바꾸는 Lua (AccountLuaConfig.leveragePositionUpsertScript)
    private RedisScript<Long> leveragePositionUpsertScript;

    @Autowired(required = false)
    public void setLeveragePositionUpsertScript(
            @Qualifier("leveragePositionUpsertScript")
            RedisScript<Long> script) {
        this.leveragePositionUpsertScript = script;
    }

    /**
     * 포지션 하나를 넣거나 바꿈 (다른 포지션은 건드리지 않음, Redis 안에서 원자적)
     * 스크립트가 없으면(단위 테스트) JSON 전체를 읽고-고치고-씀
     */
    public void upsertPosition(String username, String positionKey, LeveragePositionInfo info) {
        String json;
        try {
            json = objectMapper.writeValueAsString(info);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize leverage position. username={}, key={}", username, positionKey, e);
            return;
        }
        if (leveragePositionUpsertScript == null) {
            Map<String, LeveragePositionInfo> positions = getPositions(username);
            positions.put(positionKey, info);
            savePositions(username, positions);
            return;
        }
        redisTemplate.execute(leveragePositionUpsertScript, List.of(key(username)), positionKey, json);
    }

    /** 포지션 하나를 지움 (Redis 안에서 원자적) */
    public void removePosition(String username, String positionKey) {
        if (leveragePositionUpsertScript == null) {
            Map<String, LeveragePositionInfo> positions = getPositions(username);
            positions.remove(positionKey);
            savePositions(username, positions);
            return;
        }
        redisTemplate.execute(leveragePositionUpsertScript, List.of(key(username)), positionKey, "");
    }

    public Map<String, LeveragePositionInfo> getPositions(String username) {
        String json = (String) redisTemplate.opsForHash().get(key(username), POSITIONS_FIELD);
        if (json == null || json.isBlank()) return new HashMap<>();
        try {
            return objectMapper.readValue(json, new TypeReference<Map<String, LeveragePositionInfo>>() {});
        } catch (JsonProcessingException e) {
            log.warn("Failed to parse leverage positions(json). username={}", username, e);
            return new HashMap<>();
        }
    }

    public void savePositions(String username, Map<String, LeveragePositionInfo> positions) {
        try {
            String json = objectMapper.writeValueAsString(positions);
            redisTemplate.opsForHash().put(key(username), POSITIONS_FIELD, json);
        } catch (JsonProcessingException e) {
            log.error("Failed to serialize leverage positions. username={}", username, e);
        }
    }

    public void saveMarginStatus(String username, String marginStatus) {
        redisTemplate.opsForHash().put(key(username), MARGIN_STATUS_FIELD, marginStatus);
    }

    public String getMarginStatus(String username) {
        Object value = redisTemplate.opsForHash().get(key(username), MARGIN_STATUS_FIELD);
        return value != null ? (String) value : "NORMAL";
    }

    public static String positionKey(String stockCode, LeverageRatio leverageRatio) {
        return stockCode + ":" + leverageRatio.name();
    }

    private String key(String username) {
        return KEY_PREFIX + username;
    }
}
