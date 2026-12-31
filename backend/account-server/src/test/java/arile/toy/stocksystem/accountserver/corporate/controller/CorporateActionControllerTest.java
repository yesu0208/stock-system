package arile.toy.stocksystem.accountserver.corporate.controller;

import arile.toy.stocksystem.accountserver.batch.service.BatchLockGuard;
import arile.toy.stocksystem.accountserver.batch.service.BatchRunService;
import arile.toy.stocksystem.accountserver.corporate.dto.CorporateActionResult;
import arile.toy.stocksystem.accountserver.corporate.service.CorporateActionService;
import arile.toy.stocksystem.accountserver.market.holiday.HolidayRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ValueOperations;
import org.springframework.http.MediaType;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Duration;
import java.time.LocalDate;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(CorporateActionController.class)
@Import(BatchLockGuard.class)
@ActiveProfiles("test")
@DisplayName("[Controller] 기업 행위 내부 API 테스트")
class CorporateActionControllerTest {

    private static final LocalDate THURSDAY = LocalDate.of(2026, 12, 24);
    private static final String DIVIDEND = """
            {"actionId":"a1","stockCode":"005930","amountPerShare":361}
            """;

    @Autowired private MockMvc mockMvc;
    @MockitoBean private CorporateActionService corporateActionService;
    @MockitoBean private BatchRunService batchRunService;
    @MockitoBean private HolidayRegistry holidayRegistry;
    @MockitoBean private StringRedisTemplate redisTemplate;

    private ValueOperations<String, String> ops;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        ops = mock(ValueOperations.class);
        given(redisTemplate.opsForValue()).willReturn(ops);
        given(ops.setIfAbsent(anyString(), anyString(), any(Duration.class))).willReturn(true);
        given(batchRunService.today()).willReturn(THURSDAY);
    }

    @Test
    @DisplayName("정산이 끝났으면 배치 락을 잡고 반영한 결과를 돌려준다")
    void applied() throws Exception {
        given(batchRunService.isWaitingForSettle(true)).willReturn(false);
        given(corporateActionService.applyDividend(any())).willReturn(new CorporateActionResult("a1", false, 3, 1_000));

        mockMvc.perform(post("/internal/corporate-actions/dividend").contentType(MediaType.APPLICATION_JSON).content(DIVIDEND))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.affectedUsers").value(3));
    }

    @Test
    @DisplayName("거래일 20:00 이후 오늘 정산 전이면 409, 반영하지 않고 락도 잡지 않는다")
    void waitingForSettle() throws Exception {
        given(batchRunService.isWaitingForSettle(true)).willReturn(true);

        mockMvc.perform(post("/internal/corporate-actions/dividend").contentType(MediaType.APPLICATION_JSON).content(DIVIDEND))
                .andExpect(status().isConflict());

        verifyNoInteractions(corporateActionService, ops);
    }

    @Test
    @DisplayName("주말·휴장일은 거래일이 아니므로 정산 대기를 거래일 아님으로 확인한다")
    void holiday() throws Exception {
        given(holidayRegistry.isHoliday(THURSDAY)).willReturn(true);
        given(batchRunService.isWaitingForSettle(false)).willReturn(false);
        given(corporateActionService.applyDividend(any())).willReturn(new CorporateActionResult("a1", false, 0, 0));

        mockMvc.perform(post("/internal/corporate-actions/dividend").contentType(MediaType.APPLICATION_JSON).content(DIVIDEND))
                .andExpect(status().isOk());

        verify(batchRunService).isWaitingForSettle(false);
    }
}
