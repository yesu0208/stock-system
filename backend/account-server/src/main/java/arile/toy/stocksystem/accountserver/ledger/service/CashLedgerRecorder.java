package arile.toy.stocksystem.accountserver.ledger.service;

import arile.toy.stocksystem.accountserver.ledger.entity.CashLedgerEntity;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.repository.CashLedgerRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 현금 원장 기록기. 호출한 쪽 트랜잭션(체결 반영·이자·청산)에 함께 묶인다.
 *
 * 사용 예 (현물 매도):
 * <pre>
 *   ledger.entries(username, balanceBefore, "trade:005930:123")
 *         .add(TRADE, +tradeAmount).add(FEE, -fee).add(TAX, -tax)
 *         .save();
 * </pre>
 * 금액이 0 인 줄은 남기지 않는다.
 */
@Component
@RequiredArgsConstructor
public class CashLedgerRecorder {

    private final CashLedgerRepository cashLedgerRepository;

    public Entries entries(String username, long balanceBefore, String refId) {
        return new Entries(username, balanceBefore, refId);
    }

    public final class Entries {
        private final String username;
        private final String refId;
        private long balance;
        private final List<CashLedgerEntity> rows = new ArrayList<>();

        private Entries(String username, long balanceBefore, String refId) {
            this.username = username;
            this.balance = balanceBefore;
            this.refId = refId;
        }

        public Entries add(LedgerRefType type, long amount) {
            if (amount == 0) {
                return this;
            }
            balance += amount;
            rows.add(CashLedgerEntity.of(username, type, refId, amount, balance));
            return this;
        }

        /** @return 마지막 줄 반영 뒤 잔고 (호출부가 계좌 잔고와 같은지 확인할 때 사용) */
        public long save() {
            if (!rows.isEmpty()) {
                cashLedgerRepository.saveAll(rows);
            }
            return balance;
        }
    }
}
