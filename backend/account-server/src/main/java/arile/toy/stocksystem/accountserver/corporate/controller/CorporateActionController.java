package arile.toy.stocksystem.accountserver.corporate.controller;

import arile.toy.stocksystem.accountserver.batch.service.BatchLockGuard;
import arile.toy.stocksystem.accountserver.batch.service.BatchRunService;
import arile.toy.stocksystem.accountserver.corporate.dto.CorporateActionResult;
import arile.toy.stocksystem.accountserver.corporate.dto.DividendRequest;
import arile.toy.stocksystem.accountserver.corporate.dto.SplitRequest;
import arile.toy.stocksystem.accountserver.corporate.service.CorporateActionService;
import arile.toy.stocksystem.accountserver.market.holiday.HolidayRegistry;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 내부 API: 기업 행위 반영 (bff 관리자 API 가 장 마감 확인 후 호출)
 * 배치(이자·등급)와 겹치지 않게 배치 락을 잡고 실행 → 못 잡으면 409
 * 거래일 20:00 이후 오늘 정산이 끝나기 전에도 409 (20:05 미체결 정리 전에는 주문·예약이 남아 있음)
 */
@RestController
@RequestMapping("/internal/corporate-actions")
@RequiredArgsConstructor
public class CorporateActionController {

    private final CorporateActionService corporateActionService;
    private final BatchLockGuard batchLockGuard;
    private final BatchRunService batchRunService;
    private final HolidayRegistry holidayRegistry;

    @PostMapping("/split")
    public ResponseEntity<CorporateActionResult> split(@RequestBody SplitRequest request) {
        return runAfterSettle(() -> corporateActionService.applySplit(request));
    }

    @PostMapping("/dividend")
    public ResponseEntity<CorporateActionResult> dividend(@RequestBody DividendRequest request) {
        return runAfterSettle(() -> corporateActionService.applyDividend(request));
    }

    private ResponseEntity<CorporateActionResult> runAfterSettle(Supplier<CorporateActionResult> work) {
        if (batchRunService.isWaitingForSettle(isTradingDay(batchRunService.today()))) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }
        return batchLockGuard.runExclusive("CORPORATE_ACTION", work)
                .map(ResponseEntity::ok)
                .orElseGet(() -> ResponseEntity.status(HttpStatus.CONFLICT).build());
    }

    private boolean isTradingDay(LocalDate date) {
        DayOfWeek day = date.getDayOfWeek();
        return day != DayOfWeek.SATURDAY && day != DayOfWeek.SUNDAY && !holidayRegistry.isHoliday(date);
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, String>> badRequest(IllegalArgumentException e) {
        return ResponseEntity.badRequest().body(Map.of("message", e.getMessage()));
    }
}
