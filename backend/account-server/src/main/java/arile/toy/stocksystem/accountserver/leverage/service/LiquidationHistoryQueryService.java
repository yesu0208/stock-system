package arile.toy.stocksystem.accountserver.leverage.service;

import arile.toy.stocksystem.accountserver.leverage.dto.LiquidationHistoryItem;
import arile.toy.stocksystem.accountserver.leverage.dto.LiquidationHistoryResponse;
import arile.toy.stocksystem.accountserver.leverage.repository.LeverageLiquidationRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class LiquidationHistoryQueryService {

    static final int MAX_PAGE_SIZE = 100;

    private final LeverageLiquidationRepository leverageLiquidationRepository;

    @Transactional(readOnly = true)
    public LiquidationHistoryResponse getHistory(String username, int page, int size) {
        var slice = leverageLiquidationRepository.findByUsernameOrderByLiquidatedAtDescLiquidationIdDesc(
                username, PageRequest.of(Math.max(page, 0), Math.clamp(size, 1, MAX_PAGE_SIZE)));

        var items = slice.getContent().stream()
                .map(LiquidationHistoryItem::fromEntity)
                .toList();

        return new LiquidationHistoryResponse(items, slice.hasNext());
    }
}
