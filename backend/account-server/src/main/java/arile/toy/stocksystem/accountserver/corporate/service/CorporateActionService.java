package arile.toy.stocksystem.accountserver.corporate.service;

import arile.toy.stocksystem.accountserver.corporate.dto.CorporateActionResult;
import arile.toy.stocksystem.accountserver.corporate.dto.DividendRequest;
import arile.toy.stocksystem.accountserver.corporate.dto.SplitRequest;
import arile.toy.stocksystem.accountserver.ledger.entity.LedgerRefType;
import arile.toy.stocksystem.accountserver.ledger.service.CashLedgerRecorder;
import arile.toy.stocksystem.accountserver.leverage.entity.LeveragePositionEntity;
import arile.toy.stocksystem.accountserver.leverage.repository.LeveragePositionRepository;
import arile.toy.stocksystem.accountserver.leverage.service.LeveragePositionSettleService;
import arile.toy.stocksystem.accountserver.useraccount.entity.ProcessedRequestEntity;
import arile.toy.stocksystem.accountserver.useraccount.entity.UserAccountEntity;
import arile.toy.stocksystem.accountserver.useraccount.repository.ProcessedRequestRepository;
import arile.toy.stocksystem.accountserver.useraccount.repository.UserAccountRepository;
import arile.toy.stocksystem.accountserver.useraccount.service.UserAccountService;
import arile.toy.stocksystem.accountserver.userstock.entity.UserStockEntity;
import arile.toy.stocksystem.accountserver.userstock.repository.UserStockRepository;
import arile.toy.stocksystem.accountserver.userstock.service.UserStockService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

/**
 * 기업 행위 반영 (관리자 입력 → 장이 모두 끝난 뒤 실행)
 *  - 액면분할·병합: 수량 × toShares / fromShares (내림), 매입금액·원가·대출은 그대로 (주당 평단만 바뀜)
 *    1주가 안 되는 단주는 새 주식 1주 값으로 현금 지급 (원장 CORPORATE_ACTION)
 *    레버리지 포지션이 0주가 되면 단주 대금으로 대출을 갚고 포지션 삭제 (모자라면 잔고가 음수 → 다음 배치가 평소 규칙대로 처리)
 *  - 현금 배당: 보유 수량(현물 + 레버리지) × 1주당 배당금, 원천징수 15.4%(소득세 14% + 지방소득세 1.4%) 절사 후 입금
 *    원장: DIVIDEND(+세전) · TAX(−세금)
 *  - 같은 actionId 는 한 번만 (processed_requests 'corporate:{actionId}')
 *  - 커밋 뒤 바뀐 사용자의 Redis(현금·보유·레버리지)를 DB 기준으로 다시 씀
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CorporateActionService {

    /** 배당소득 원천징수 15.4% = 154 / 1000 */
    static final long DIVIDEND_TAX_NUMERATOR = 154L;
    static final long DIVIDEND_TAX_DENOMINATOR = 1_000L;

    private final UserStockRepository userStockRepository;
    private final LeveragePositionRepository leveragePositionRepository;
    private final UserAccountRepository userAccountRepository;
    private final ProcessedRequestRepository processedRequestRepository;
    private final CashLedgerRecorder cashLedgerRecorder;
    private final UserAccountService userAccountService;
    private final UserStockService userStockService;
    private final LeveragePositionSettleService leveragePositionSettleService;

    @Transactional
    public CorporateActionResult applySplit(SplitRequest request) {
        validateCommon(request.actionId(), request.stockCode());
        if (request.fromShares() <= 0 || request.toShares() <= 0 || request.fromShares() == request.toShares()) {
            throw new IllegalArgumentException("fromShares·toShares 는 1 이상이고 서로 달라야 합니다.");
        }
        if (request.cashPricePerNewShare() < 0) {
            throw new IllegalArgumentException("cashPricePerNewShare 는 0 이상이어야 합니다.");
        }
        if (alreadyApplied(request.actionId())) {
            return new CorporateActionResult(request.actionId(), true, 0, 0);
        }

        Map<String, Long> cashByUser = new TreeMap<>();
        Set<String> affected = new TreeSet<>();

        for (UserStockEntity stock : userStockRepository.findByStockCode(request.stockCode())) {
            Converted c = convert(stock.getQuantity(), request);
            affected.add(stock.getUsername());
            if (c.newQuantity() == 0) {
                userStockRepository.delete(stock);
            } else {
                stock.setQuantity(c.newQuantity());
                userStockRepository.save(stock);
            }
            cashByUser.merge(stock.getUsername(), c.cashInLieu(), Long::sum);
        }

        for (LeveragePositionEntity position : leveragePositionRepository.findByStockCode(request.stockCode())) {
            Converted c = convert(position.getQuantity(), request);
            Converted available = convert(position.getAvailableQuantity(), request);
            affected.add(position.getUsername());
            long cash = c.cashInLieu();
            if (c.newQuantity() == 0) {
                cash -= position.getLoanAmount();   // 0주 → 대출 상환 후 포지션 정리
                leveragePositionRepository.delete(position);
            } else {
                position.setQuantity(c.newQuantity());
                position.setAvailableQuantity(Math.min(available.newQuantity(), c.newQuantity()));
                leveragePositionRepository.save(position);
            }
            cashByUser.merge(position.getUsername(), cash, Long::sum);
        }

        long paid = 0;
        for (Map.Entry<String, Long> entry : cashByUser.entrySet()) {
            if (entry.getValue() == 0) {
                continue;
            }
            credit(entry.getKey(), "corporate:" + request.actionId(), Map.of(LedgerRefType.CORPORATE_ACTION, entry.getValue()));
            paid += entry.getValue();
        }

        log.info("Corporate action split applied. actionId={}, stockCode={}, {}→{}, users={}, cash={}",
                request.actionId(), request.stockCode(), request.fromShares(), request.toShares(), affected.size(), paid);
        rebuildAfterCommit(affected);
        return new CorporateActionResult(request.actionId(), false, affected.size(), paid);
    }

    @Transactional
    public CorporateActionResult applyDividend(DividendRequest request) {
        validateCommon(request.actionId(), request.stockCode());
        if (request.amountPerShare() <= 0) {
            throw new IllegalArgumentException("amountPerShare 는 1 이상이어야 합니다.");
        }
        if (alreadyApplied(request.actionId())) {
            return new CorporateActionResult(request.actionId(), true, 0, 0);
        }

        Map<String, Long> sharesByUser = new TreeMap<>();
        userStockRepository.findByStockCode(request.stockCode())
                .forEach(s -> sharesByUser.merge(s.getUsername(), (long) s.getQuantity(), Long::sum));
        leveragePositionRepository.findByStockCode(request.stockCode())
                .forEach(p -> sharesByUser.merge(p.getUsername(), (long) p.getQuantity(), Long::sum));

        long paid = 0;
        Set<String> affected = new TreeSet<>();
        for (Map.Entry<String, Long> entry : sharesByUser.entrySet()) {
            long gross = Math.multiplyExact(entry.getValue(), request.amountPerShare());
            if (gross <= 0) {
                continue;
            }
            long tax = dividendTax(gross);
            credit(entry.getKey(), "corporate:" + request.actionId(),
                    tax > 0 ? Map.of(LedgerRefType.DIVIDEND, gross, LedgerRefType.TAX, -tax)
                            : Map.of(LedgerRefType.DIVIDEND, gross));
            affected.add(entry.getKey());
            paid += gross - tax;
        }

        log.info("Corporate action dividend applied. actionId={}, stockCode={}, perShare={}, users={}, netPaid={}",
                request.actionId(), request.stockCode(), request.amountPerShare(), affected.size(), paid);
        rebuildAfterCommit(affected);
        return new CorporateActionResult(request.actionId(), false, affected.size(), paid);
    }

    static long dividendTax(long gross) {
        return Math.multiplyExact(gross, DIVIDEND_TAX_NUMERATOR) / DIVIDEND_TAX_DENOMINATOR;
    }

    /** 새 수량(내림)과 단주 대금(내림) */
    record Converted(int newQuantity, long cashInLieu) {
    }

    static Converted convert(int quantity, SplitRequest request) {
        if (quantity <= 0) {
            return new Converted(0, 0);
        }
        long scaled = Math.multiplyExact((long) quantity, request.toShares());
        long newQuantity = scaled / request.fromShares();
        long fraction = scaled % request.fromShares();   // 단위: 1/fromShares 주
        long cash = Math.multiplyExact(fraction, request.cashPricePerNewShare()) / request.fromShares();
        return new Converted(Math.toIntExact(newQuantity), cash);
    }

    private void credit(String username, String refId, Map<LedgerRefType, Long> rows) {
        UserAccountEntity account = userAccountRepository.findByUsernameForUpdate(username)
                .orElseThrow(() -> new IllegalStateException("Account not found: " + username));
        var entries = cashLedgerRecorder.entries(username, account.getBalance(), refId);
        long delta = 0;
        // 기록 순서 고정: DIVIDEND/CORPORATE_ACTION 먼저, TAX 나중
        for (LedgerRefType type : new LedgerRefType[]{LedgerRefType.CORPORATE_ACTION, LedgerRefType.DIVIDEND, LedgerRefType.TAX}) {
            Long amount = rows.get(type);
            if (amount != null && amount != 0) {
                entries.add(type, amount);
                delta += amount;
            }
        }
        entries.save();
        account.setBalance(account.getBalance() + delta);
        userAccountRepository.save(account);
    }

    private boolean alreadyApplied(String actionId) {
        String key = "corporate:" + actionId;
        if (processedRequestRepository.existsById(key)) {
            log.info("Corporate action already applied. actionId={}", actionId);
            return true;
        }
        processedRequestRepository.save(ProcessedRequestEntity.of(key, true));
        return false;
    }

    private static void validateCommon(String actionId, String stockCode) {
        if (actionId == null || actionId.isBlank() || actionId.length() > 100) {
            throw new IllegalArgumentException("actionId 는 1~100자여야 합니다.");
        }
        if (stockCode == null || !stockCode.matches("\\d{6}")) {
            throw new IllegalArgumentException("stockCode 는 6자리 숫자여야 합니다.");
        }
    }

    private void rebuildAfterCommit(Set<String> usernames) {
        if (usernames.isEmpty()) {
            return;
        }
        Set<String> target = Set.copyOf(usernames);
        Runnable rebuild = () -> {
            userAccountService.rebuildAccounts(target);
            userStockService.settleStocks(target);
            leveragePositionSettleService.settleLeveragePositions(target);
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    rebuild.run();
                }
            });
        } else {
            rebuild.run();
        }
    }
}
