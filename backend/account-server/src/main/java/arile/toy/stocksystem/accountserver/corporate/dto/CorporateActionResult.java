package arile.toy.stocksystem.accountserver.corporate.dto;

/** affectedUsers: 바뀐 사용자 수, cashPaid: 단주 대금·배당(세후) 합계 */
public record CorporateActionResult(String actionId, boolean alreadyApplied, int affectedUsers, long cashPaid) {
}
