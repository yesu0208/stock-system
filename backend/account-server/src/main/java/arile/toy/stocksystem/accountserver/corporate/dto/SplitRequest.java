package arile.toy.stocksystem.accountserver.corporate.dto;

/**
 * 액면분할·병합: 옛 주식 fromShares 주 → 새 주식 toShares 주 (예: 1→5 분할, 10→1 병합)
 * cashPricePerNewShare: 1주가 안 되는 단주를 현금으로 줄 때 새 주식 1주 값 (원)
 */
public record SplitRequest(String actionId, String stockCode, int fromShares, int toShares, long cashPricePerNewShare) {
}
