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
            outcomes.add(run(fixture, Collections.nCopies(requests, query(fixture))));
        }

        report("조회 " + requests + "건", outcomes);
        assertThat(outcomes).containsOnly(PAID_ONCE);
    }

    @ParameterizedTest(name = "조회 {0}건 + 스케줄러")
    @ValueSource(ints = {1, 9})
    @DisplayName("조회와 스케줄러가 겹쳐도 보상은 한 번만 지급된다")
    void queriesWithScheduler_payRewardOnce(int queries) throws Exception {
        List<Outcome> outcomes = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            Fixture fixture = createExpiredBattle();
            List<Runnable> tasks = new ArrayList<>(Collections.nCopies(queries, query(fixture)));
            tasks.add(battleFinishService::finishExpiredBattles);
            outcomes.add(run(fixture, tasks));
        }

        report("조회 " + queries + "건 + 스케줄러", outcomes);
        assertThat(outcomes).containsOnly(PAID_ONCE);
    }

    private Runnable query(Fixture fixture) {
        return () -> battleFinishService.finishSingleIfExpired(fixture.battle());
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
        Long battleId = jdbc.queryForObject("""
                INSERT INTO battles (fk_rival_id, fk_applicant_id, battle_status, duration, started_at, end_at, created_at, updated_at)
                VALUES (?, ?, 'IN_PROGRESS', 3, now() - interval '3 days 1 minute', now() - interval '1 minute', now(), now())
                RETURNING id
                """, Long.class, rivalId, winnerId);
        jdbc.update("""
                INSERT INTO user_exp_history (fk_user_id, date, earn_exp, acting_category, created_at)
                VALUES (?, ((now() - interval '2 days') AT TIME ZONE 'Asia/Seoul')::date, 100, 'STUDY_TIME', now())
                """, winnerId);
        return new Fixture(winnerId, loserId, battleRepositoryPort.findById(battleId).orElseThrow());
    }

    private int cookie(Long userId) {
        return jdbc.queryForObject("SELECT total_cookie FROM users WHERE id = ?", Integer.class, userId);
    }

    private int rewardCount(Long userId) {
        return jdbc.queryForObject(
                "SELECT count(*) FROM user_goods_history WHERE fk_user_id = ?", Integer.class, userId);
    }

    private static void report(String scenario, List<Outcome> outcomes) {
        Map<String, Long> counts = outcomes.stream()
                .collect(Collectors.groupingBy(Outcome::toString, TreeMap::new, Collectors.counting()));
        long duplicated = outcomes.stream().filter(o -> o.winnerRewards() > 1).count();
        System.out.printf("[RESULT] %s | 반복 %d | 중복 %d | %s%n", scenario, outcomes.size(), duplicated, counts);
    }

    private record Fixture(Long winnerId, Long loserId, Battle battle) {}

    private record Outcome(int winnerCookie, int winnerRewards, int loserCookie, int loserRewards, int errors) {}
}
