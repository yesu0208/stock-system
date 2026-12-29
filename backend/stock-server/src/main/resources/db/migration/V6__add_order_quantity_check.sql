-- 주문 수량 불변식: 0 <= 남은 수량 <= 주문 수량
-- 어긋난 기존 행을 먼저 바로잡은 뒤 CHECK (MySQL 8.0.16+ 에서 강제)
UPDATE `orders`
SET `remaining_quantity` = LEAST(GREATEST(`remaining_quantity`, 0), `order_quantity`)
WHERE `remaining_quantity` < 0 OR `remaining_quantity` > `order_quantity`;

ALTER TABLE `orders`
    ADD CONSTRAINT `chk_orders_remaining_quantity`
        CHECK (`remaining_quantity` >= 0 AND `remaining_quantity` <= `order_quantity`);
