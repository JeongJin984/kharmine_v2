package com.kharmine.admin.web;

import com.kharmine.admin.web.AdminHomeController.Card;
import com.kharmine.admin.web.AdminHomeController.HomeCards;
import com.kharmine.common.application.marketdata.MarketDataAdminService;
import com.kharmine.common.domain.iam.Permissions;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/** 운영 현황의 시세 카드(batch:read). 지연·매핑 실패는 건수만, 키 인증 실패는 알림으로 맨 앞에 둔다. */
@Component
@Order(0)
class MarketDataHomeCards implements HomeCards {

    private final MarketDataAdminService marketData;

    MarketDataHomeCards(MarketDataAdminService marketData) {
        this.marketData = marketData;
    }

    @Override
    public List<Card> cards(Set<String> permissions) {
        if (!permissions.contains(Permissions.BATCH_READ)) {
            return List.of();
        }
        var status = marketData.status();
        List<Card> cards = new ArrayList<>();
        if (status.authFailureAt() != null) {
            cards.add(new Card("시세 키 인증 실패", "확인 필요", "최근 24시간 · 런북: 시세 키 교체", "/admin/market-data"));
        }
        cards.add(new Card("시세 지연·누락 종목", status.staleCount() + "개", "36시간 넘게 갱신 안 됨·실패", "/admin/market-data/stale"));
        cards.add(new Card("종목 매핑 실패", status.unmappedCount() + "개", "제공자 코드 없음·모호", "/admin/market-data/unmapped"));
        return cards;
    }
}
