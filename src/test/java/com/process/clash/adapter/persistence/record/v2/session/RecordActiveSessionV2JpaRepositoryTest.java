package com.process.clash.adapter.persistence.record.v2.session;

import com.process.clash.adapter.persistence.user.user.UserJpaEntity;
import com.process.clash.domain.common.enums.Major;
import com.process.clash.domain.record.v2.enums.RecordSessionTypeV2;
import com.process.clash.domain.user.user.enums.Role;
import com.process.clash.domain.user.user.enums.UserStatus;
import com.process.clash.domain.user.userrankhistory.enums.ExpTier;
import com.process.clash.domain.user.userrankhistory.enums.RankTier;
import com.process.clash.infrastructure.config.JpaAuditingConfig;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.autoconfigure.orm.jpa.TestEntityManager;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@DataJpaTest
@ActiveProfiles("test")
@Import(JpaAuditingConfig.class)
class RecordActiveSessionV2JpaRepositoryTest {

    private static final Instant START = Instant.parse("2026-01-19T21:00:00Z"); // 06:00 KST
    private static final Instant NOW = Instant.parse("2026-01-20T03:00:00Z");   // 12:00 KST

    @Autowired private TestEntityManager em;
    @Autowired private RecordActiveSessionV2JpaRepository repository;

    private UserJpaEntity user;

    @BeforeEach
    void setUp() {
        user = persistUser("user");
    }

    @Test
    @DisplayName("기간 안에 끝난 기록은 전체 시간을 더한다")
    void completedSession_countsFullDuration() {
        persistSession(user, START.plusSeconds(600), START.plusSeconds(1200));
        persistSession(user, START.plusSeconds(3600), START.plusSeconds(3900));

        assertThat(pointOf(user)).isEqualTo(900L);
    }

    @Test
    @DisplayName("진행 중인 기록은 현재 시각까지 더한다")
    void activeSession_countsUntilNow() {
        persistSession(user, NOW.minusSeconds(1800), null);

        assertThat(pointOf(user)).isEqualTo(1800L);
    }

    @Test
    @DisplayName("시작 시각 전에 시작한 진행 중인 기록은 시작 시각부터 더한다")
    void activeSessionStartedBeforePeriod_countsFromStart() {
        persistSession(user, START.minusSeconds(600), null);

        assertThat(pointOf(user)).isEqualTo(NOW.getEpochSecond() - START.getEpochSecond());
    }

    @Test
    @DisplayName("시작 시각에 걸친 기록은 시작 시각 이후만 더한다")
    void sessionAcrossStart_countsOnlyAfterStart() {
        persistSession(user, START.minusSeconds(600), START.plusSeconds(300));

        assertThat(pointOf(user)).isEqualTo(300L);
    }

    @Test
    @DisplayName("기간 전에 끝났거나 기간 후에 시작한 기록은 더하지 않는다")
    void sessionOutsidePeriod_isExcluded() {
        persistSession(user, START.minusSeconds(1200), START.minusSeconds(600));
        persistSession(user, NOW.plusSeconds(60), NOW.plusSeconds(120));

        assertThat(pointOf(user)).isZero();
    }

    @Test
    @DisplayName("기록이 없는 사용자도 0점으로 포함하고 점수가 높은 순으로 정렬한다")
    void ranking_includesUsersWithoutSessionsAndSortsByPoint() {
        UserJpaEntity top = persistUser("top");
        UserJpaEntity idle = persistUser("idle");
        persistSession(user, START.plusSeconds(60), START.plusSeconds(120));
        persistSession(top, START.plusSeconds(60), START.plusSeconds(660));

        assertThat(findRanking())
                .extracting(
                        RecordActiveSessionV2JpaRepository.StudyTimeRankingRow::getUserId,
                        RecordActiveSessionV2JpaRepository.StudyTimeRankingRow::getPoint
                )
                .containsExactly(
                        tuple(top.getId(), 600L),
                        tuple(user.getId(), 60L),
                        tuple(idle.getId(), 0L)
                );
    }

    private Long pointOf(UserJpaEntity target) {
        return findRanking().stream()
                .filter(row -> row.getUserId().equals(target.getId()))
                .findFirst()
                .orElseThrow()
                .getPoint();
    }

    private List<RecordActiveSessionV2JpaRepository.StudyTimeRankingRow> findRanking() {
        em.flush();
        em.clear();
        return repository.findStudyTimeRankingByUserIdAndPeriod(user.getId(), START, NOW, NOW);
    }

    private void persistSession(UserJpaEntity owner, Instant startedAt, Instant endedAt) {
        RecordActiveSessionV2JpaEntity session =
                RecordActiveSessionV2JpaEntity.create(owner, RecordSessionTypeV2.TASK, startedAt);
        session.changeEndedAt(endedAt);
        em.persist(session);
    }

    private UserJpaEntity persistUser(String username) {
        return em.persist(new UserJpaEntity(
                null, null, null, username, username + "@test.com", username, "password", Role.USER,
                null, 0, 0, Major.NONE, UserStatus.ACTIVE, null, false, RankTier.NONE, ExpTier.UNRANKED, 0
        ));
    }
}
