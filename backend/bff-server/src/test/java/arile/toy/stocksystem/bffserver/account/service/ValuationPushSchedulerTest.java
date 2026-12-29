package arile.toy.stocksystem.bffserver.account.service;

import arile.toy.stocksystem.bffserver.account.dto.AccountResponse;
import arile.toy.stocksystem.bffserver.account.dto.AccountSnapshot;
import arile.toy.stocksystem.bffserver.account.dto.LeveragePositionInfo;
import arile.toy.stocksystem.bffserver.account.dto.StockInfo;
import arile.toy.stocksystem.bffserver.exception.server.RedisAccountNotFoundException;
import arile.toy.stocksystem.bffserver.portfolio.dto.PortfolioResponse;
import arile.toy.stocksystem.bffserver.portfolio.service.PortfolioCalculator;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.messaging.simp.SimpMessagingTemplate;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.BDDMockito.given;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

/** 시세 변경 평가 푸시 묶기 */
@DisplayName("[Push] 평가 푸시 묶기 테스트")
@ExtendWith(MockitoExtension.class)
class ValuationPushSchedulerTest {

    @Mock private AccountPullService accountPullService;
    @Mock private AccountCalculator accountCalculator;
    @Mock private PortfolioCalculator portfolioCalculator;
    @Mock private SimpMessagingTemplate messagingTemplate;

    @InjectMocks private ValuationPushScheduler sut;

    private static AccountSnapshot holding(String spotCode, String leverageKey) {
        Map<String, StockInfo> stocks = spotCode == null ? Map.of() : Map.of(spotCode, new StockInfo(10, 10, 1L, 1L));
        Map<String, LeveragePositionInfo> leverage = leverageKey == null ? Map.of()
                : Map.of(leverageKey, new LeveragePositionInfo(1, 1, 1L, 1L, 0L, "NORMAL"));
        return AccountSnapshot.of(1_000L, 0L, stocks, leverage, "NORMAL", "NORMAL");
    }

    @Test
    @DisplayName("보유 종목을 아직 모르는 사용자는 아무 틱에나 표시하고, 다음 주기에 한 번 읽어 계좌·포트폴리오를 함께 보낸다")
    void unknownUser_isPushedOnceWithSingleRead() {
        AccountSnapshot snapshot = holding("005930", null);
        given(accountPullService.getAccountMessage("u1")).willReturn(snapshot);
        AccountResponse account = mock(AccountResponse.class);
        PortfolioResponse portfolio = mock(PortfolioResponse.class);
        given(accountCalculator.calculate("u1", snapshot)).willReturn(account);
        given(portfolioCalculator.calculate("u1", snapshot)).willReturn(portfolio);

        sut.onTick("000660", Set.of("u1"));
        sut.onTick("000660", Set.of("u1"));   // 같은 주기 안의 여러 틱은 한 번으로
        sut.flush();

        verify(accountPullService, times(1)).getAccountMessage("u1");
        verify(messagingTemplate).convertAndSendToUser("u1", "/sub/account", account);
        verify(messagingTemplate).convertAndSendToUser("u1", "/sub/portfolio", portfolio);
    }

    @Test
    @DisplayName("보유하지 않은 종목의 틱은 무시한다 (현물·레버리지 보유 종목만 반응)")
    void nonHolder_isSkipped() {
        given(accountPullService.getAccountMessage("u1")).willReturn(holding("005930", "035720:X2"));
        sut.pushNow("u1");   // 보유 종목 학습

        sut.onTick("000660", Set.of("u1"));
        assertThat(sut.isDirty("u1")).isFalse();

        sut.onTick("035720", Set.of("u1"));
        assertThat(sut.isDirty("u1")).isTrue();
    }

    @Test
    @DisplayName("접속하지 않은 사용자는 표시하지 않는다")
    void disconnected_isNotMarked() {
        sut.onTick("005930", Set.of());

        sut.flush();

        verifyNoInteractions(accountPullService, messagingTemplate);
    }

    @Test
    @DisplayName("계좌가 없으면 보내지 않고, 이후 틱에도 다시 읽지 않는다 (계좌가 생기면 잔고 변경 이벤트로 알게 됨)")
    void noAccount_isRemembered() {
        given(accountPullService.getAccountMessage("u1")).willThrow(new RedisAccountNotFoundException("none"));

        sut.onTick("005930", Set.of("u1"));
        sut.flush();
        sut.onTick("005930", Set.of("u1"));
        sut.flush();

        verify(accountPullService, times(1)).getAccountMessage("u1");
        verify(messagingTemplate, never()).convertAndSendToUser(anyString(), anyString(), any());
    }

    @Test
    @DisplayName("계좌 계산이 실패해도 포트폴리오는 보낸다")
    void accountFailure_doesNotBlockPortfolio() {
        AccountSnapshot snapshot = holding("005930", null);
        given(accountPullService.getAccountMessage("u1")).willReturn(snapshot);
        given(accountCalculator.calculate("u1", snapshot)).willThrow(new IllegalStateException("boom"));
        PortfolioResponse portfolio = mock(PortfolioResponse.class);
        given(portfolioCalculator.calculate("u1", snapshot)).willReturn(portfolio);

        sut.pushNow("u1");

        verify(messagingTemplate).convertAndSendToUser(eq("u1"), eq("/sub/portfolio"), eq(portfolio));
    }
}
