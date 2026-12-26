package com.process.clash.concurrency;

import com.process.clash.adapter.persistence.user.user.UserJpaEntity;
import com.process.clash.adapter.persistence.user.user.UserJpaRepository;
import com.process.clash.domain.common.enums.Major;
import com.process.clash.domain.user.user.enums.Role;
import com.process.clash.domain.user.user.enums.UserStatus;
import com.process.clash.domain.user.userrankhistory.enums.ExpTier;
import com.process.clash.domain.user.userrankhistory.enums.RankTier;
import com.process.clash.infrastructure.config.JpaAuditingConfig;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.autoconfigure.orm.jpa.DataJpaTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/**
 * 실제 PostgreSQL에서 여러 트랜잭션을 동시에 실행하는 테스트의 공통 설정.
 *
 * <p>행 락과 부분 유니크 인덱스는 H2로 확인할 수 없어 PostgreSQL이 필요하다.
 * CONCURRENCY_TEST_DB_PORT가 없으면 건너뛴다. 이 조건은 상속되지 않으므로 하위 클래스마다 직접 붙인다.
 * <pre>
 * createdb -h 127.0.0.1 -p 5433 -U clash clash_concurrency
 * CONCURRENCY_TEST_DB_PORT=5433 ./gradlew test --tests '*concurrency*'
 * </pre>
 *
 * <p>테스트마다 users와 연결된 테이블을 모두 비운다. 다른 DB를 지우지 않도록 호스트와 DB 이름은 고정한다.
 *
 * <p>다른 스레드에서 데이터가 보이려면 커밋되어야 하므로 테스트 트랜잭션을 쓰지 않는다.
 */
@DataJpaTest(properties = {
        "spring.datasource.driver-class-name=org.postgresql.Driver",
        "spring.jpa.database-platform=org.hibernate.dialect.PostgreSQLDialect",
        "spring.jpa.hibernate.ddl-auto=validate",
        "spring.jpa.show-sql=false",
        "spring.flyway.enabled=true",
        // 커넥션 부족으로 기다리는 것을 락 대기로 착각하지 않도록 동시 요청 수보다 크게 잡는다
        "spring.datasource.hikari.maximum-pool-size=60"
})
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("test")
@Import(JpaAuditingConfig.class)
@Transactional(propagation = Propagation.NOT_SUPPORTED)
abstract class PostgresConcurrencyTestSupport {

    protected static final int REPEAT = Integer.parseInt(
            Optional.ofNullable(System.getenv("CONCURRENCY_TEST_REPEAT")).orElse("20"));

    @Autowired protected JdbcTemplate jdbc;
    @Autowired protected UserJpaRepository userJpaRepository;

    @DynamicPropertySource
    static void postgres(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () ->
                "jdbc:postgresql://127.0.0.1:" + System.getenv("CONCURRENCY_TEST_DB_PORT") + "/clash_concurrency");
        registry.add("spring.datasource.username", () -> "clash");
        registry.add("spring.datasource.password", () -> "clash");
    }

    @BeforeEach
    @AfterEach
    void clearData() {
        jdbc.execute("TRUNCATE TABLE users CASCADE");
    }

    protected Long saveUser(String username) {
        return userJpaRepository.save(new UserJpaEntity(
                null, null, null, username, username + "@test.com", username, "password", Role.USER,
                null, 0, 0, Major.NONE, UserStatus.ACTIVE, null, false, RankTier.NONE, ExpTier.UNRANKED, 0
        )).getId();
    }

    /** 모든 작업을 같은 순간에 시작하고, 작업마다 발생한 예외를 돌려준다. 성공한 작업은 빈 값이다. */
    protected static List<Optional<Throwable>> runConcurrently(List<Runnable> tasks) throws Exception {
        CyclicBarrier barrier = new CyclicBarrier(tasks.size());
        ExecutorService executor = Executors.newFixedThreadPool(tasks.size());
        try {
            List<Future<Optional<Throwable>>> futures = new ArrayList<>();
            for (Runnable task : tasks) {
                futures.add(executor.submit(() -> {
                    barrier.await(10, TimeUnit.SECONDS);
                    try {
                        task.run();
                        return Optional.empty();
                    } catch (Throwable t) {
                        return Optional.of(t);
                    }
                }));
            }
            List<Optional<Throwable>> results = new ArrayList<>();
            for (Future<Optional<Throwable>> future : futures) {
                results.add(future.get(60, TimeUnit.SECONDS));
            }
            return results;
        } finally {
            executor.shutdownNow();
        }
    }
}
