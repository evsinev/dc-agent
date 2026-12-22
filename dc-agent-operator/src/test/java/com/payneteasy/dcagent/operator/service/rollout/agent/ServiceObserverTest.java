package com.payneteasy.dcagent.operator.service.rollout.agent;

import com.payneteasy.dcagent.operator.service.rollout.FakeAgent;
import com.payneteasy.dcagent.operator.service.rollout.TestClock;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;
import org.junit.Test;

import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

public class ServiceObserverTest {

    private final TestClock       clock    = new TestClock();
    private final FakeAgent       agent    = new FakeAgent(clock);
    private final ServiceObserver observer = new ServiceObserver(agent, clock);
    private final AtomicInteger   views    = new AtomicInteger();

    private ObservedService observe(Set<Integer> aFailures) {
        views.set(0);
        agent.onView = it -> {
            if (aFailures.contains(views.incrementAndGet())) {
                throw new RolloutAgentException("connection refused");
            }
        };
        return observer.observe(new ServiceAddress("host", "http://host", "api-svc"));
    }

    @Test
    public void a_failed_answer_starts_the_three_seconds_again() {
        agent.stopped("host");
        assertThat(observe(Set.of()).state()).isEqualTo(ServiceRunState.STOPPED);
        assertThat(views).hasValue(4);

        // down at 0s, two failures, down at 3s: not enough
        assertThat(observe(Set.of(2, 3)).state()).isEqualTo(ServiceRunState.STOPPED);
        assertThat(views).hasValue(7);
    }

    @Test
    public void no_answers_are_not_a_state() {
        agent.stopped("host");

        assertThat(observe(Set.of(1, 2, 3))).isEqualTo(ObservedService.unknown("connection refused"));
        assertThat(observe(new java.util.AbstractSet<>() {
            @Override
            public boolean contains(Object aCall) {
                return (Integer) aCall % 2 == 0;
            }

            @Override
            public java.util.Iterator<Integer> iterator() {
                throw new UnsupportedOperationException();
            }

            @Override
            public int size() {
                throw new UnsupportedOperationException();
            }
        }).state()).isEqualTo(ServiceRunState.UNKNOWN);
    }

    @Test
    public void a_young_process_is_watched_and_an_old_one_is_not() {
        agent.running("host");
        assertThat(observe(Set.of()).state()).isEqualTo(ServiceRunState.RUNNING);
        assertThat(views).hasValue(4);

        agent.runningForHours("host");
        assertThat(observe(Set.of()).state()).isEqualTo(ServiceRunState.RUNNING);
        assertThat(views).hasValue(1);

        agent.running("host");
        agent.crashing.add("host");
        assertThat(observe(Set.of()).state()).isEqualTo(ServiceRunState.RESTARTING);
    }
}
