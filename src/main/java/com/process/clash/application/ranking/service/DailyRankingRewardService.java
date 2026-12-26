package com.process.clash.application.ranking.service;

import com.process.clash.application.user.user.port.out.UserRepositoryPort;
import com.process.clash.application.user.userexphistory.port.out.UserExpHistoryRepositoryPort;
import com.process.clash.application.user.usergoodshistory.port.out.UserGoodsHistoryRepositoryPort;
import com.process.clash.domain.common.enums.GoodsActingCategory;
import com.process.clash.domain.user.user.entity.User;
import com.process.clash.domain.user.usergoodshistory.entity.UserGoodsHistory;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Slf4j
public class DailyRankingRewardService {

    private static final int[] COOKIE_REWARDS = {1000, 500, 300};
    private static final int REWARD_COUNT = 3;

    private final UserExpHistoryRepositoryPort userExpHistoryRepositoryPort;
    private final UserRepositoryPort userRepositoryPort;
    private final UserGoodsHistoryRepositoryPort userGoodsHistoryRepositoryPort;

    /**
     * 전날 하루 동안 쌓은 EXP 기준 상위 3명에게 쿠키 보상을 지급한다.
     * 1위: 1000 쿠키, 2위: 500 쿠키, 3위: 300 쿠키
     */
    @Transactional
    public void rewardDailyRankingWinners() {
        LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1);

        List<Long> topUserIds = userExpHistoryRepositoryPort.findTopUserIdsByDailyExp(yesterday, REWARD_COUNT);

        if (topUserIds.isEmpty()) {
            log.info("일별 랭킹 보상 지급 대상 없음. date={}", yesterday);
            return;
        }

        // 순위 순서로 한 명씩 잠그면 ID 순서로 갱신하는 다른 스케줄러와 교착이 생기므로 한 번에 잠근다
        Map<Long, User> usersById = userRepositoryPort.findAllByIdsForUpdate(topUserIds).stream()
                .collect(Collectors.toMap(User::id, Function.identity()));

        for (int i = 0; i < Math.min(topUserIds.size(), COOKIE_REWARDS.length); i++) {
            Long userId = topUserIds.get(i);
            int cookies = COOKIE_REWARDS[i];

            User user = usersById.get(userId);
            if (user == null) {
                log.warn("일별 랭킹 보상 지급 실패 - 유저 없음. rank={}, userId={}", i + 1, userId);
                continue;
            }

            userRepositoryPort.save(user.addCookie(cookies));
            userGoodsHistoryRepositoryPort.save(new UserGoodsHistory(null, null, GoodsActingCategory.DAILY_RANKING_REWARD, cookies, null, userId));
            log.info("일별 랭킹 보상 지급 완료. date={}, rank={}, userId={}, cookies={}", yesterday, i + 1, userId, cookies);
        }
    }
}