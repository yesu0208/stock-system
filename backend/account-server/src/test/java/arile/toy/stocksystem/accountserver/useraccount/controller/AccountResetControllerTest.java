package arile.toy.stocksystem.accountserver.useraccount.controller;

import arile.toy.stocksystem.accountserver.batch.service.BatchLockGuard;
import arile.toy.stocksystem.accountserver.useraccount.service.AccountResetService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentMatchers;
import org.mockito.Mockito;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;

import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(AccountResetController.class)
@Import(BatchLockGuard.class)
@ActiveProfiles("test")
@DisplayName("[Controller] 계좌 초기화 내부 API 테스트")
class AccountResetControllerTest {

    @Autowired private MockMvc mockMvc;
    @MockitoBean private AccountResetService accountResetService;
    @MockitoBean private StringRedisTemplate redisTemplate;

    private ValueOperations<String, String> ops;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ops = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(ops);
    }

    @Test
    @DisplayName("배치 락 두 개를 잡고 초기화하면 200, 계좌가 없으면 404 — 끝나면 잡은 락을 푼다")
    void reset() throws Exception {
        given(ops.setIfAbsent(anyString(), anyString(), ArgumentMatchers.any(Duration.class))).willReturn(true);
        given(accountResetService.reset("u1")).willReturn(true);

        mockMvc.perform(post("/internal/accounts/u1/reset")).andExpect(status().isOk());
        mockMvc.perform(post("/internal/accounts/nobody/reset")).andExpect(status().isNotFound());

        verify(ops, Mockito.times(2)).setIfAbsent("lock:leverage:daily-batch", "ACCOUNT_RESET", Duration.ofMinutes(2));
        verify(redisTemplate, Mockito.times(2)).delete("lock:leverage:daily-batch");
        verify(redisTemplate, Mockito.times(2)).delete("lock:rank:daily-batch");
    }

    @Test
    @DisplayName("배치가 락을 잡고 있으면 409, 초기화하지 않고 남의 락을 지우지 않는다")
    void batchRunning() throws Exception {
        given(ops.setIfAbsent("lock:leverage:daily-batch", "ACCOUNT_RESET", Duration.ofMinutes(2))).willReturn(true);
        given(ops.setIfAbsent("lock:rank:daily-batch", "ACCOUNT_RESET", Duration.ofMinutes(2))).willReturn(false);

        mockMvc.perform(post("/internal/accounts/u1/reset")).andExpect(status().isConflict());

        verifyNoInteractions(accountResetService);
        verify(redisTemplate).delete("lock:leverage:daily-batch");      // 내가 잡은 것만 풂
        verify(redisTemplate, never()).delete("lock:rank:daily-batch");
    }
}
