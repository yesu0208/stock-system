package arile.toy.stocksystem.accountserver.corporate.dto;

/** 현금 배당: 1주당 amountPerShare 원 (원천징수 15.4% 를 떼고 입금) */
public record DividendRequest(String actionId, String stockCode, long amountPerShare) {
}
