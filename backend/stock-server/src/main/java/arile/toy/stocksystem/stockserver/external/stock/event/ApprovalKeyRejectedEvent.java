package arile.toy.stocksystem.stockserver.external.stock.event;

/**
 * KIS 가 구독 요청의 승인키를 거절함 (예: "invalid approval : NOT FOUND")
 * → 오케스트레이터가 캐시된 승인키를 버리고 연결을 끊음 → 재연결 때 새 승인키 발급
 */
public record ApprovalKeyRejectedEvent(String message) {
}
