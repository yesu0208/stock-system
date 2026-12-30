package arile.toy.stocksystem.stockserver.common.util;

import arile.toy.stocksystem.common.market.KrxPriceRules;

/**
 * 한국 주식시장(KRX) 호가 단위 계산 유틸.
 * 프론트엔드(AdvancedOrder.tsx, OrderPanel.tsx)의 getTickSize/getTickBaseline/
 * ceilToTick/floorToTick 로직과 동일하게 유지해야 함 — 값 불일치 시 프론트에 표시된
 * 예상 체결가와 실제 등록되는 주문가가 달라짐.
 *
 * 호가 단위 표는 common 모듈 KrxPriceRules 에 있음 (bff 도 같은 규칙으로 1차 검사), 이 클래스는 위임만 함
 */
public final class TickSizeCalculator {

    private TickSizeCalculator() {
    }

    public static int getTickSize(int price) {
        return KrxPriceRules.tickSize(price);
    }

    public static int getTickBaseline(int price) {
        return KrxPriceRules.tickBaseline(price);
    }

    /** 가장 가까운 호가 단위로 반올림 */
    public static int snapToTick(int price) {
        return KrxPriceRules.snapToTick(price);
    }

    /** 호가 단위로 올림 — 매수 스탑/익절가 등 "이 가격 이상" 보장이 필요한 경우 */
    public static int ceilToTick(int price) {
        return KrxPriceRules.ceilToTick(price);
    }

    /** 호가 단위로 내림 — 매도 스탑/손절가 등 "이 가격 이하" 보장이 필요한 경우 */
    public static int floorToTick(int price) {
        return KrxPriceRules.floorToTick(price);
    }
}
