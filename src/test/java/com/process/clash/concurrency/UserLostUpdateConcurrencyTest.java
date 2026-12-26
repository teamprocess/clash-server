package com.process.clash.concurrency;

import com.process.clash.adapter.persistence.user.user.UserJpaEntity;
import com.process.clash.adapter.persistence.user.user.UserJpaMapper;
import com.process.clash.adapter.persistence.user.user.UserJpaRepository;
import com.process.clash.adapter.persistence.user.user.UserPersistenceAdapter;
import com.process.clash.adapter.persistence.user.userattendance.UserAttendanceJpaMapper;
import com.process.clash.adapter.persistence.user.userattendance.UserAttendancePersistenceAdapter;
import com.process.clash.adapter.persistence.user.userexphistory.UserExpHistoryJpaMapper;
import com.process.clash.adapter.persistence.user.userexphistory.UserExpHistoryPersistenceAdapter;
import com.process.clash.adapter.persistence.user.usergoodshistory.UserGoodsHistoryJpaMapper;
import com.process.clash.adapter.persistence.user.usergoodshistory.UserGoodsHistoryPersistenceAdapter;
import com.process.clash.adapter.persistence.user.userstudytime.UserStudyTimeJpaMapper;
import com.process.clash.adapter.persistence.user.userstudytime.UserStudyTimePersistenceAdapter;
import com.process.clash.application.auth.electron.port.out.ElectronAuthConfigPort;
import com.process.clash.application.auth.electron.port.out.ElectronAuthStorePort;
import com.process.clash.application.common.actor.Actor;
import com.process.clash.application.common.util.TokenGenerator;
import com.process.clash.application.github.service.StudyDateCalculator;
import com.process.clash.application.major.data.MajorSubmitData;
import com.process.clash.application.major.service.MajorSubmitService;
import com.process.clash.application.ranking.service.DailyRankingRewardService;
import com.process.clash.application.ranking.service.RankingTierUpdateService;
import com.process.clash.application.shop.season.port.out.SeasonRepositoryPort;
import com.process.clash.application.shop.season.service.SeasonFinishService;
import com.process.clash.application.user.exp.service.StudyTimeExpGrantService;
import com.process.clash.application.user.user.data.ResetPasswordData;
import com.process.clash.application.user.user.data.UpdateMyPrivacyData;
import com.process.clash.application.user.user.data.UpdateMyProfileImageData;
import com.process.clash.application.user.user.port.out.PasswordResetTokenPort;
import com.process.clash.application.user.user.port.out.ProfileImageUploadPort;
import com.process.clash.application.user.user.service.ResetPasswordService;
import com.process.clash.application.user.user.service.UpdateMyPrivacyService;
import com.process.clash.application.user.user.service.UpdateMyProfileImageService;
import com.process.clash.application.user.userattendance.data.MarkAttendanceData;
import com.process.clash.application.user.userattendance.realtime.AttendanceRefetchNotifier;
import com.process.clash.application.user.userattendance.service.MarkAttendanceService;
import com.process.clash.application.user.userattendance.service.ResetAttendanceStreakService;
import com.process.clash.application.user.userrankhistory.port.out.UserRankHistoryRepositoryPort;
import com.process.clash.domain.common.enums.Major;
import com.process.clash.domain.user.user.enums.Role;
import com.process.clash.domain.user.user.enums.UserStatus;
import com.process.clash.domain.user.userattendance.entity.UserAttendance;
import com.process.clash.domain.user.userrankhistory.enums.ExpTier;
import com.process.clash.domain.user.userrankhistory.enums.RankTier;
import com.process.clash.infrastructure.config.JpaAuditingConfig;
import org.hibernate.resource.jdbc.spi.StatementInspector;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;

/**
 * 사용자를 수정하는 작업이 동시에 지급된 쿠키·경험치를 덮어쓰지 않는지 실제 PostgreSQL에서 확인한다.
 *
 * <p>어떤 순서로 실행되든 users의 합계는 이력(user_goods_history, user_exp_history)의 합과 같아야 한다.
 * <pre>
 * createdb -h 127.0.0.1 -p 5433 -U clash clash_lost_update
 * CONCURRENCY_TEST_DB_PORT=5433 ./gradlew test --tests '*UserLostUpdateConcurrencyTest'
 * </pre>
 *
 * <p>테스트마다 users와 연결된 테이블을 모두 비운다. 다른 DB를 지우지 않도록 호스트와 DB 이름은 고정한다.
 */
@EnabledIfEnvironmentVariable(named = "CONCURRENCY_TEST_DB_PORT", matches = "\\d+")
@DataJpaTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.show-sql=false",
        "spring.flyway.enabled=true",
        "spring.datasource.hikari.maximum-pool-size=60",
        // 운영 설정과 같게 맞춘다
        "spring.jpa.properties.hibernate.jdbc.batch_size=50",
        "spring.jpa.properties.hibernate.order_updates=true",
        "spring.jpa.properties.hibernate.order_inserts=true",
        "spring.jpa.properties.hibernate.session_factory.statement_inspector="
                + "com.process.clash.concurrency.UserLostUpdateConcurrencyTest$BeforeUserUpdate"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Transactional(propagation = Propagation.NOT_SUPPORTED)
@Import({
        JpaAuditingConfig.class, UserLostUpdateConcurrencyTest.Config.class,
        RankingTierUpdateService.class, SeasonFinishService.class, ResetAttendanceStreakService.class,
        UpdateMyPrivacyService.class, UpdateMyProfileImageService.class, ResetPasswordService.class,
        MajorSubmitService.class, MarkAttendanceService.class, StudyTimeExpGrantService.class,
        DailyRankingRewardService.class,
        UserPersistenceAdapter.class, UserJpaMapper.class,
        UserAttendancePersistenceAdapter.class, UserAttendanceJpaMapper.class,
        UserExpHistoryPersistenceAdapter.class, UserExpHistoryJpaMapper.class,
        UserGoodsHistoryPersistenceAdapter.class, UserGoodsHistoryJpaMapper.class,
        UserStudyTimePersistenceAdapter.class, UserStudyTimeJpaMapper.class
})
class UserLostUpdateConcurrencyTest {

    private static final int REPEAT = Integer.parseInt(
            Optional.ofNullable(System.getenv("CONCURRENCY_TEST_REPEAT")).orElse("20"));
    private static final int USERS = 20;
    private static final int INITIAL_EXP = 120_000;
    private static final int INITIAL_COOKIE = 1_000;
    private static final Instant STUDY_START = Instant.parse("2026-01-05T03:00:00Z");

    @Autowired private JdbcTemplate jdbc;
    @Autowired private UserJpaRepository userJpaRepository;
    @Autowired private RankingTierUpdateService rankingTierUpdateService;
    @Autowired private SeasonFinishService seasonFinishService;
    @Autowired private ResetAttendanceStreakService resetAttendanceStreakService;
    @Autowired private UpdateMyPrivacyService updateMyPrivacyService;
    @Autowired private UpdateMyProfileImageService updateMyProfileImageService;
    @Autowired private ResetPasswordService resetPasswordService;
    @Autowired private MajorSubmitService majorSubmitService;
    @Autowired private MarkAttendanceService markAttendanceService;
    @Autowired private StudyTimeExpGrantService studyTimeExpGrantService;
    @Autowired private DailyRankingRewardService dailyRankingRewardService;

    @MockitoBean private SeasonRepositoryPort seasonRepositoryPort;
    @MockitoBean private UserRankHistoryRepositoryPort userRankHistoryRepositoryPort;
    @MockitoBean private AttendanceRefetchNotifier attendanceRefetchNotifier;
    @MockitoBean private ProfileImageUploadPort profileImageUploadPort;
    @MockitoBean private PasswordResetTokenPort passwordResetTokenPort;
    @MockitoBean private ElectronAuthConfigPort electronAuthConfigPort;
    @MockitoBean private ElectronAuthStorePort electronAuthStorePort;
    @MockitoBean private TokenGenerator tokenGenerator;

    /** 확인할 작업. batch는 한 트랜잭션에서 여러 사용자를 바꾼다. */
    enum Target {
        RANK_TIER(true), SEASON_RESET(true), ATTENDANCE_RESET(true),
        PRIVACY(false), PROFILE_IMAGE(false), PASSWORD(false), MAJOR(false);

        final boolean batch;

        Target(boolean batch) {
            this.batch = batch;
        }
    }

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () ->
                "jdbc:postgresql://127.0.0.1:" + System.getenv("CONCURRENCY_TEST_DB_PORT") + "/clash_lost_update");
        registry.add("spring.datasource.username", () -> "clash");
        registry.add("spring.datasource.password", () -> "clash");
    }

    @BeforeEach
    void setUp() {
        clearData();
        when(seasonRepositoryPort.findCurrentSeason()).thenReturn(Optional.empty());
        when(profileImageUploadPort.isValidProfileImageUrl(any(), anyString())).thenReturn(true);
        // 토큰 문자열에 사용자 ID를 담는다
        when(passwordResetTokenPort.getTokenPayload(anyString())).thenAnswer(invocation -> Optional.of(
                new PasswordResetTokenPort.TokenPayload(
                        Long.valueOf(invocation.getArgument(0)), "state", "redirect")));
    }

    @AfterEach
    void clearData() {
        jdbc.execute("TRUNCATE TABLE users CASCADE");
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Target.class)
    @DisplayName("사용자를 읽고 저장하는 사이에 지급된 쿠키와 경험치가 남는다")
    void grantBetweenReadAndWrite_isKept(Target target) throws Exception {
        Long userId = createUsers(1).getFirst();
        ExecutorService executor = Executors.newSingleThreadExecutor();
        AtomicReference<Future<?>> grant = new AtomicReference<>();
        try {
            BeforeUserUpdate.HOOK.set(() -> {
                Future<?> future = executor.submit(() -> grantCookieAndExp(userId));
                grant.set(future);
                try {
                    future.get(1, TimeUnit.SECONDS);
                } catch (TimeoutException e) {
                    // 행 락으로 막힌 경우다. 이 작업이 커밋되면 지급이 이어진다.
                } catch (InterruptedException | ExecutionException e) {
                    throw new IllegalStateException(e);
                }
            });
            execute(target, List.of(userId)).forEach(Runnable::run);

            assertThat(grant.get()).as("users UPDATE 직전에 지급이 실행되어야 한다").isNotNull();
            grant.get().get(10, TimeUnit.SECONDS);
        } finally {
            BeforeUserUpdate.HOOK.remove();
            executor.shutdownNow();
        }

        Balance balance = balance(userId);
        System.out.printf("[FORCED] %s | %s%n", target, balance);
        assertThat(balance.cookie()).as("쿠키").isEqualTo(balance.cookieHistory());
        assertThat(balance.exp()).as("경험치").isEqualTo(balance.expHistory());
        assertThat(balance.cookieHistory()).isGreaterThan(INITIAL_COOKIE);
        assertApplied(target, userId);
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(Target.class)
    @DisplayName("같은 순간에 시작해도 지급된 쿠키와 경험치가 남는다")
    void concurrentGrants_areKept(Target target) throws Exception {
        int lost = 0;
        List<Throwable> errors = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            clearData();
            List<Long> userIds = createUsers(USERS);
            List<Runnable> tasks = new ArrayList<>(execute(target, userIds));
            userIds.forEach(id -> tasks.add(() -> grantCookieAndExp(id)));

            errors.addAll(runConcurrently(tasks));
            lost += (int) userIds.stream().map(this::balance).filter(Balance::mismatched).count();
        }

        System.out.printf("[RACE] %s | 사용자 %d | 불일치 %d | 오류 %d%n",
                target, REPEAT * USERS, lost, errors.size());
        assertThat(errors).isEmpty();
        assertThat(lost).as("이력과 합계가 다른 사용자 수").isZero();
    }

    @ParameterizedTest(name = "{0}")
    @EnumSource(value = Target.class, names = {"RANK_TIER", "SEASON_RESET", "ATTENDANCE_RESET"})
    @DisplayName("6시에 함께 도는 일별 랭킹 보상과 겹쳐도 교착 없이 모두 반영된다")
    void dailyRankingReward_doesNotDeadlock(Target target) throws Exception {
        int lost = 0;
        List<Throwable> errors = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            clearData();
            List<Long> userIds = createUsers(USERS);
            addYesterdayRanking(userIds);
            List<Runnable> tasks = new ArrayList<>(execute(target, userIds));
            tasks.add(dailyRankingRewardService::rewardDailyRankingWinners);

            errors.addAll(runConcurrently(tasks));
            lost += (int) userIds.stream().map(this::balance).filter(Balance::mismatched).count();
        }

        System.out.printf("[DAILY] %s | 반복 %d | 불일치 %d | 오류 %d%n", target, REPEAT, lost, errors.size());
        assertThat(errors).isEmpty();
        assertThat(lost).as("이력과 합계가 다른 사용자 수").isZero();
    }

    /** 순위와 ID 순서를 반대로 만들어, 순위 순서로 잠그면 교착이 생기게 한다. */
    private void addYesterdayRanking(List<Long> userIds) {
        LocalDate yesterday = LocalDate.now(ZoneId.of("Asia/Seoul")).minusDays(1);
        for (int i = 0; i < 3; i++) {
            int exp = 1_000 + i;
            jdbc.update("""
                    INSERT INTO user_exp_history (fk_user_id, date, earn_exp, acting_category, created_at)
                    VALUES (?, ?, ?, 'GITHUB', now())
                    """, userIds.get(i), yesterday, exp);
            jdbc.update("UPDATE users SET total_exp = total_exp + ? WHERE id = ?", exp, userIds.get(i));
        }
    }

    private List<Runnable> execute(Target target, List<Long> userIds) {
        if (target.batch) {
            return List.of(switch (target) {
                case RANK_TIER -> rankingTierUpdateService::updateRankTiers;
                case SEASON_RESET -> seasonFinishService::resetAllUsersExp;
                case ATTENDANCE_RESET -> resetAttendanceStreakService::resetStreakForMissedAttendance;
                default -> throw new IllegalArgumentException(target.name());
            });
        }
        return userIds.stream().<Runnable>map(id -> () -> executeForUser(target, id)).toList();
    }

    private void executeForUser(Target target, Long userId) {
        Actor actor = new Actor(userId);
        switch (target) {
            case PRIVACY -> updateMyPrivacyService.execute(new UpdateMyPrivacyData.Command(actor, true));
            case PROFILE_IMAGE -> updateMyProfileImageService.execute(
                    new UpdateMyProfileImageData.Command(actor, "https://example.com/new.png"));
            case PASSWORD -> resetPasswordService.execute(
                    new ResetPasswordData.ResetCommand(userId.toString(), "newPassword123"));
            case MAJOR -> majorSubmitService.execute(new MajorSubmitData.Command(actor, Major.SERVER));
            default -> throw new IllegalArgumentException(target.name());
        }
    }

    /** 작업 자체의 결과도 저장되었는지 확인한다. */
    private void assertApplied(Target target, Long userId) {
        String condition = switch (target) {
            case RANK_TIER -> "current_rank_tier = 'MASTER'";
            // 지급이 초기화보다 나중에 끝나면 새로 받은 경험치만 남는다
            case SEASON_RESET -> "total_exp < " + INITIAL_EXP;
            // 초기화 뒤에 출석하면 1이 된다
            case ATTENDANCE_RESET -> "current_attendance_streak <= 1";
            case PRIVACY -> "is_private";
            case PROFILE_IMAGE -> "profile_image = 'https://example.com/new.png'";
            case PASSWORD -> "password <> 'password'";
            case MAJOR -> "major = 'SERVER'";
        };
        assertThat(jdbc.queryForObject(
                "SELECT count(*) FROM users WHERE id = ? AND " + condition, Integer.class, userId))
                .as("%s 결과 저장", target).isEqualTo(1);
    }

    /** 출석 쿠키와 학습 시간 경험치를 실제 서비스로 지급한다. 두 서비스 모두 사용자 행을 잠근다. */
    private void grantCookieAndExp(Long userId) {
        markAttendanceService.execute(new MarkAttendanceData.Command(new Actor(userId)));
        studyTimeExpGrantService.grant(userId, STUDY_START, STUDY_START.plusSeconds(600));
    }

    /** 이력과 합계가 맞고, 어제 출석하지 않은 사용자를 만든다. */
    private List<Long> createUsers(int count) {
        LocalDate yesterday = UserAttendance.currentAttendanceDate().minusDays(1);
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            String name = "user" + i;
            Long id = userJpaRepository.save(new UserJpaEntity(
                    null, null, null, name, name + "@test.com", name, "password", Role.USER, null,
                    INITIAL_EXP, INITIAL_COOKIE, Major.NONE, UserStatus.ACTIVE, null, false,
                    RankTier.NONE, ExpTier.fromExp(INITIAL_EXP), 5
            )).getId();
            jdbc.update("""
                    INSERT INTO user_exp_history (fk_user_id, date, earn_exp, acting_category, created_at)
                    VALUES (?, '2026-01-01', ?, 'GITHUB', now())
                    """, id, INITIAL_EXP);
            jdbc.update("""
                    INSERT INTO user_goods_history (fk_user_id, goods_acting_category, variation, created_at)
                    VALUES (?, 'ATTENDANCE_DAILY_REWARD', ?, now())
                    """, id, INITIAL_COOKIE);
            jdbc.update("""
                    INSERT INTO user_attendances (fk_user_id, attendance_date, is_attended, created_at, updated_at)
                    VALUES (?, ?, false, now(), now())
                    """, id, yesterday);
            ids.add(id);
        }
        return ids;
    }

    private Balance balance(Long userId) {
        return jdbc.queryForObject("""
                SELECT u.total_cookie, u.total_exp,
                       (SELECT sum(variation) FROM user_goods_history WHERE fk_user_id = u.id) AS cookie_history,
                       (SELECT sum(earn_exp) FROM user_exp_history WHERE fk_user_id = u.id) AS exp_history
                FROM users u WHERE u.id = ?
                """, (rs, row) -> new Balance(
                rs.getInt("total_cookie"), rs.getInt("cookie_history"),
                rs.getInt("total_exp"), rs.getInt("exp_history")), userId);
    }

    /** 모든 작업을 같은 순간에 시작하고 발생한 예외를 돌려준다. */
    private static List<Throwable> runConcurrently(List<Runnable> tasks) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        try {
            List<CompletableFuture<Void>> futures = tasks.stream()
                    .map(task -> CompletableFuture.runAsync(() -> {
                        try {
                            barrier.await(10, TimeUnit.SECONDS);
                        } catch (Exception e) {
                            throw new IllegalStateException(e);
                        }
                        task.run();
                    }, executor))
                    .toList();
            List<Throwable> errors = new ArrayList<>();
            for (CompletableFuture<Void> future : futures) {
                try {
                    future.get(60, TimeUnit.SECONDS);
                } catch (ExecutionException e) {
                    errors.add(e.getCause());
                }
            }
            return errors;
        } finally {
            executor.shutdownNow();
        }
    }

    private record Balance(int cookie, int cookieHistory, int exp, int expHistory) {
        boolean mismatched() {
            return cookie != cookieHistory || exp != expHistory;
        }
    }

    /** 현재 스레드가 처음으로 users를 UPDATE하기 직전에 HOOK을 한 번 실행한다. */
    public static class BeforeUserUpdate implements StatementInspector {

        static final ThreadLocal<Runnable> HOOK = new ThreadLocal<>();

        @Override
        public String inspect(String sql) {
            Runnable hook = HOOK.get();
            if (hook != null && sql.stripLeading().toLowerCase().startsWith("update users")) {
                HOOK.remove();
                hook.run();
            }
            return sql;
        }
    }

    @TestConfiguration
    static class Config {

        @Bean
        StudyDateCalculator studyDateCalculator() {
            return new StudyDateCalculator(ZoneId.of("Asia/Seoul"), 6);
        }

        @Bean
        PasswordEncoder passwordEncoder() {
            return new BCryptPasswordEncoder();
        }
    }
}
