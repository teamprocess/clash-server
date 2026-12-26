package com.process.clash.concurrency;

import com.process.clash.adapter.persistence.rival.battle.BattleJpaMapper;
import com.process.clash.adapter.persistence.rival.battle.BattlePersistenceAdapter;
import com.process.clash.adapter.persistence.rival.rival.RivalJpaMapper;
import com.process.clash.adapter.persistence.rival.rival.RivalPersistenceAdapter;
import com.process.clash.adapter.persistence.user.user.UserJpaMapper;
import com.process.clash.adapter.persistence.user.user.UserPersistenceAdapter;
import com.process.clash.adapter.persistence.user.userexphistory.UserExpHistoryJpaMapper;
import com.process.clash.adapter.persistence.user.userexphistory.UserExpHistoryPersistenceAdapter;
import com.process.clash.adapter.persistence.user.usergoodshistory.UserGoodsHistoryJpaMapper;
import com.process.clash.adapter.persistence.user.usergoodshistory.UserGoodsHistoryPersistenceAdapter;
import com.process.clash.application.compete.rival.battle.port.out.BattleRepositoryPort;
import com.process.clash.application.compete.rival.battle.service.BattleFinishService;
import com.process.clash.domain.rival.battle.entity.Battle;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "CONCURRENCY_TEST_DB_PORT", matches = "\\d+")
@Import({
        BattleFinishService.class,
        BattlePersistenceAdapter.class, BattleJpaMapper.class,
        RivalPersistenceAdapter.class, RivalJpaMapper.class,
        UserPersistenceAdapter.class, UserJpaMapper.class,
        UserExpHistoryPersistenceAdapter.class, UserExpHistoryJpaMapper.class,
        UserGoodsHistoryPersistenceAdapter.class, UserGoodsHistoryJpaMapper.class
})
class BattleRewardConcurrencyTest extends PostgresConcurrencyTestSupport {

    // 3일 배틀 1개: 승자 300, 패자 150을 한 번씩만 받는다
    private static final Outcome PAID_ONCE = new Outcome(300, 1, 150, 1, 0);

    @Autowired private BattleFinishService battleFinishService;
    @Autowired private BattleRepositoryPort battleRepositoryPort;

    @ParameterizedTest(name = "동시 {0}건")
    @ValueSource(ints = {2, 10})
    @DisplayName("만료된 배틀을 동시에 조회해도 보상은 한 번만 지급된다")
    void concurrentQueries_payRewardOnce(int requests) throws Exception {
        List<Outcome> outcomes = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            Fixture fixture = createExpiredBattle();
            outcomes.add(run(fixture, Collections.nCopies(requests, query(fixture.battle()))));
        }

        report("조회 " + requests + "건", outcomes, PAID_ONCE);
        assertThat(outcomes).containsOnly(PAID_ONCE);
    }

    @ParameterizedTest(name = "조회 {0}건 + 스케줄러")
    @ValueSource(ints = {1, 9})
    @DisplayName("조회와 스케줄러가 겹쳐도 보상은 한 번만 지급된다")
    void queriesWithScheduler_payRewardOnce(int queries) throws Exception {
        List<Outcome> outcomes = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            Fixture fixture = createExpiredBattle();
            List<Runnable> tasks = new ArrayList<>(Collections.nCopies(queries, query(fixture.battle())));
            tasks.add(battleFinishService::finishExpiredBattles);
            outcomes.add(run(fixture, tasks));
        }

        report("조회 " + queries + "건 + 스케줄러", outcomes, PAID_ONCE);
        assertThat(outcomes).containsOnly(PAID_ONCE);
    }

    @ParameterizedTest(name = "스케줄러 포함: {0}")
    @ValueSource(booleans = {false, true})
    @DisplayName("승자가 서로 반대인 두 배틀을 동시에 끝내도 교착 상태 없이 각각 한 번씩 지급된다")
    void battlesWithOppositeWinners_finishWithoutDeadlock(boolean withScheduler) throws Exception {
        List<Outcome> outcomes = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            Fixture fixture = createExpiredBattle();
            Battle opposite = saveExpiredBattle(fixture.battle().rivalId(), fixture.loserId(), 10);
            List<Runnable> tasks = new ArrayList<>(List.of(query(fixture.battle()), query(opposite)));
            if (withScheduler) {
                tasks.add(battleFinishService::finishExpiredBattles);
            }
            outcomes.add(run(fixture, tasks));
        }

        // 두 사람 모두 한 번 이기고 한 번 진다: 300 + 150
        Outcome bothPaidOnce = new Outcome(450, 2, 450, 2, 0);
        report("엇갈린 배틀 2건" + (withScheduler ? " + 스케줄러" : ""), outcomes, bothPaidOnce);
        assertThat(outcomes).containsOnly(bothPaidOnce);
    }

    private Runnable query(Battle battle) {
        return () -> battleFinishService.finishSingleIfExpired(battle);
    }

    private Outcome run(Fixture fixture, List<Runnable> tasks) throws Exception {
        List<Optional<Throwable>> results = runConcurrently(tasks);
        results.stream().flatMap(Optional::stream).forEach(Throwable::printStackTrace);
        return new Outcome(
                cookie(fixture.winnerId()), rewardCount(fixture.winnerId()),
                cookie(fixture.loserId()), rewardCount(fixture.loserId()),
                (int) results.stream().filter(Optional::isPresent).count()
        );
    }

    /** 방금 끝난 3일 배틀. 승자만 기간 안에 경험치를 얻었다. */
    private Fixture createExpiredBattle() {
        clearData();
        Long winnerId = saveUser("winner");
        Long loserId = saveUser("loser");
        Long rivalId = jdbc.queryForObject("""
                INSERT INTO rivals (fk_first_user_id, fk_second_user_id, rival_linking_status, created_at, updated_at)
                VALUES (?, ?, 'ACCEPTED', now(), now()) RETURNING id
                """, Long.class, winnerId, loserId);
        return new Fixture(winnerId, loserId, saveExpiredBattle(rivalId, winnerId, 0));
    }

    /** endedDaysAgo일 전에 끝난 3일 배틀. winnerId만 기간 안에 경험치를 얻었다. */
    private Battle saveExpiredBattle(Long rivalId, Long winnerId, int endedDaysAgo) {
        Long battleId = jdbc.queryForObject("""
                INSERT INTO battles (fk_rival_id, fk_applicant_id, battle_status, duration, started_at, end_at, created_at, updated_at)
                VALUES (?, ?, 'IN_PROGRESS', 3,
                        now() - interval '3 days 1 minute' - ? * interval '1 day',
                        now() - interval '1 minute' - ? * interval '1 day', now(), now())
                RETURNING id
                """, Long.class, rivalId, winnerId, endedDaysAgo, endedDaysAgo);
        jdbc.update("""
                INSERT INTO user_exp_history (fk_user_id, date, earn_exp, acting_category, created_at)
                VALUES (?, ((now() - interval '2 days' - ? * interval '1 day') AT TIME ZONE 'Asia/Seoul')::date, 100, 'STUDY_TIME', now())
                """, winnerId, endedDaysAgo);
        return battleRepositoryPort.findById(battleId).orElseThrow();
    }

    private int cookie(Long userId) {
        return jdbc.queryForObject("SELECT total_cookie FROM users WHERE id = ?", Integer.class, userId);
    }

    private int rewardCount(Long userId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM user_goods_history WHERE fk_user_id = ?", Integer.class, userId);
    }

    private static void report(String scenario, List<Outcome> outcomes, Outcome expected) {
        Map<String, Long> counts = outcomes.stream()
                .collect(Collectors.groupingBy(Outcome::toString, TreeMap::new, Collectors.counting()));
        long duplicated = outcomes.stream().filter(o -> o.winnerRewards() > expected.winnerRewards()).count();
        System.out.printf("[RESULT] %s | 반복 %d | 중복 %d | %s%n", scenario, outcomes.size(), duplicated, counts);
    }

    private record Fixture(Long winnerId, Long loserId, Battle battle) {}

    private record Outcome(int winnerCookie, int winnerRewards, int loserCookie, int loserRewards, int errors) {}
}
