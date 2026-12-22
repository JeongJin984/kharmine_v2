package com.kharmine.core.seed;

import com.kharmine.common.application.community.BadgeService;
import com.kharmine.common.application.community.BadgeStore.Preference;
import com.kharmine.common.application.community.CommunityService;
import com.kharmine.common.application.community.CommunityService.Viewer;
import com.kharmine.common.application.community.CommunityStore.Position;
import com.kharmine.common.application.identity.UserAccountStore;
import com.kharmine.common.application.ledger.LedgerService;
import com.kharmine.common.domain.community.CommunityRules.BoardType;
import com.kharmine.common.domain.identity.EmailAddress;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 데모 커뮤니티 글: 사용자 A가 라벨 공개를 켜고 가상종목 X 게시판에 글을 쓰고, 사용자 B가 댓글을 단다.
 * 커뮤니티에 글이 하나라도 있으면 아무것도 하지 않는다. 모두 common의 유스케이스로 넣는다.
 */
@Component
@Profile(SeedConfiguration.PROFILE)
@Order(50)
class DemoCommunitySeeder implements DevSeeder {

    private static final Logger log = LoggerFactory.getLogger(DemoCommunitySeeder.class);

    private final UserAccountStore users;
    private final LedgerService ledger;
    private final CommunityService community;
    private final BadgeService badges;

    DemoCommunitySeeder(UserAccountStore users, LedgerService ledger, CommunityService community, BadgeService badges) {
        this.users = users;
        this.ledger = ledger;
        this.community = community;
        this.badges = badges;
    }

    @Override
    public String name() {
        return "demo community post";
    }

    @Override
    public void seed() {
        UUID userA = userId(DemoUsersSeeder.USER_A_EMAIL);
        UUID userB = userId(DemoUsersSeeder.USER_B_EMAIL);
        if (userA == null || userB == null) {
            log.info("Demo users do not exist. Demo community post was not created.");
            return;
        }
        Viewer viewerB = new Viewer(userB, false);
        if (!community.posts(viewerB, null, null, null, (Position) null, 1).items().isEmpty()) {
            log.info("Community already has posts. Demo community post left unchanged.");
            return;
        }
        UUID instrumentX = ledger.searchInstruments("XKRX", "KHX", 5).stream()
                .filter(row -> row.symbol().equals("KHX"))
                .map(row -> row.id())
                .findFirst()
                .orElse(null);
        if (instrumentX == null) {
            log.info("Demo instrument does not exist. Demo community post was not created.");
            return;
        }
        // 라벨 공개는 기본 꺼짐이다. 데모 사용자 A만 켜 둔다(라벨이 어떻게 보이는지 확인용).
        Preference preference = badges.preference(userA);
        if (!preference.enabled()) {
            badges.updatePreference(userA, preference.version(), true, List.of());
        }
        UUID postId = community.createPost(
                userA, BoardType.INSTRUMENT, instrumentX, "가상종목 X를 보는 관점 (데모)",
                """
                데모용으로 만든 글입니다. **실제 종목이 아닙니다.**

                - 글쓴이 옆의 라벨은 글쓴이가 직접 입력한 기록으로 계산한 것입니다.
                - 서비스가 보유를 확인한 것이 아닙니다.
                """);
        community.createComment(viewerB, postId, null, "데모 댓글입니다. 라벨 공개를 켜지 않아 제 댓글에는 라벨이 없습니다.");
        log.info("Demo community post created. posts=1 comments=1");
    }

    private UUID userId(String email) {
        return users.findByEmailNormalized(EmailAddress.parse(email).normalized()).map(account -> account.id()).orElse(null);
    }
}
