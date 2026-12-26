package com.process.clash.concurrency;

import com.process.clash.adapter.persistence.rival.rival.RivalJpaMapper;
import com.process.clash.adapter.persistence.rival.rival.RivalPersistenceAdapter;
import com.process.clash.adapter.persistence.user.usernotice.UserNoticeJpaMapper;
import com.process.clash.adapter.persistence.user.usernotice.UserNoticePersistenceAdapter;
import com.process.clash.application.common.actor.Actor;
import com.process.clash.application.compete.realtime.CompeteRefetchNotifier;
import com.process.clash.application.compete.rival.rival.data.ApplyRivalData;
import com.process.clash.application.compete.rival.rival.exception.exception.conflict.AlreadyAppliedRivalException;
import com.process.clash.application.compete.rival.rival.policy.ApplyRivalPolicy;
import com.process.clash.application.compete.rival.rival.service.ApplyRivalService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;

@EnabledIfEnvironmentVariable(named = "CONCURRENCY_TEST_DB_PORT", matches = "\\d+")
@Import({
        ApplyRivalService.class, ApplyRivalPolicy.class,
        RivalPersistenceAdapter.class, RivalJpaMapper.class,
        UserNoticePersistenceAdapter.class, UserNoticeJpaMapper.class
})
class RivalApplyConcurrencyTest extends PostgresConcurrencyTestSupport {

    private static final int REQUESTS = 50;

    @Autowired private ApplyRivalService applyRivalService;
    @MockitoBean private CompeteRefetchNotifier competeRefetchNotifier;

    @Test
    @DisplayName("두 사람이 서로에게 동시에 신청해도 한 건만 저장되고 나머지는 중복 신청으로 거절된다")
    void mutualApplies_saveOnlyOne() throws Exception {
        List<Outcome> outcomes = new ArrayList<>();
        for (int i = 0; i < REPEAT; i++) {
            clearData();
            Long first = saveUser("first");
            Long second = saveUser("second");
            List<Runnable> tasks = new ArrayList<>();
            for (int n = 0; n < REQUESTS / 2; n++) {
                tasks.add(apply(first, second));
                tasks.add(apply(second, first));
            }

            List<Throwable> errors = runConcurrently(tasks).stream().flatMap(Optional::stream).toList();
            int conflicts = (int) errors.stream().filter(AlreadyAppliedRivalException.class::isInstance).count();
            errors.stream().filter(e -> !(e instanceof AlreadyAppliedRivalException)).forEach(Throwable::printStackTrace);
            int saved = jdbc.queryForObject("SELECT count(*) FROM rivals", Integer.class);
            outcomes.add(new Outcome(saved, conflicts, errors.size() - conflicts));
        }

        System.out.printf("[RESULT] 상호 신청 %d건 | 반복 %d | %s%n", REQUESTS, outcomes.size(), outcomes);
        assertThat(outcomes).containsOnly(new Outcome(1, REQUESTS - 1, 0));
    }

    private Runnable apply(Long from, Long to) {
        return () -> applyRivalService.execute(
                new ApplyRivalData.Command(new Actor(from), List.of(new ApplyRivalData.Id(to))));
    }

    private record Outcome(int saved, int conflicts, int otherErrors) {}
}
