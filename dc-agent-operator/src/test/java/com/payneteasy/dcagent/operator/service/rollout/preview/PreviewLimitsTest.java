package com.payneteasy.dcagent.operator.service.rollout.preview;

import com.payneteasy.dcagent.operator.service.checktext.CheckOperation;
import com.payneteasy.dcagent.operator.service.checktext.CheckOperationType;
import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.rollout.FakeAgent;
import com.payneteasy.dcagent.operator.service.rollout.TestClock;
import com.payneteasy.dcagent.operator.service.rollout.plan.ChangeGroup;
import com.payneteasy.dcagent.operator.service.rollout.plan.ChangeGroups;
import com.payneteasy.dcagent.operator.service.rollout.plan.RolloutPlan;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.TaskArchive;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.stream.IntStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

public class PreviewLimitsTest {

    private final PreviewCache cache = new PreviewCache(250_000);

    private static TaskArchive archive(int aSize) throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.setMethod(ZipOutputStream.DEFLATED);
            zip.setLevel(0);
            zip.putNextEntry(new ZipEntry("dc-docker.yml"));
            zip.write("name: api\n".getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("config/big"));
            zip.write(new byte[aSize]);
        }
        return TaskArchive.read(bytes.toByteArray());
    }

    private void put(String aId, TaskArchive aArchive) {
        put(aId, aArchive, new ChangeGroups());
    }

    private void put(String aId, TaskArchive aArchive, ChangeGroups aChanges) {
        RolloutPlan     plan    = new RolloutPlan(List.of(), aChanges.build(), List.of(), List.of(), "");
        List<AppTarget> targets = IntStream.range(0, 10).mapToObj(it -> new AppTarget("api-" + it, "api", "host-" + it, "http://host-" + it, aArchive)).toList();
        cache.put(new RolloutPreview(aId, null, "title", "yaml", null, targets, plan, 0), 0);
    }

    @Test
    public void big_tasks_push_out_older_previews() throws Exception {
        TaskArchive big = archive(100_000);
        put("1", big);
        put("2", big);
        put("3", big);

        assertThat(cache.find("1", 0)).isEmpty();
        assertThat(cache.find("2", 0)).isPresent();
        assertThat(cache.find("3", 0)).isPresent();
    }

    /** One file of one line, another one on every host. */
    private static ChangeGroups changes(TaskArchive aArchive, int aHosts, int aLength) {
        ChangeGroups groups = new ChangeGroups();
        for (int i = 0; i < aHosts; i++) {
            groups.add(new AppTarget("api-" + i, "api", "host-" + i, "http://host-" + i, aArchive)
                    , List.of(new CheckOperation(CheckOperationType.COPY_FILE, "/opt/api/app.json", "", List.of(i + "x".repeat(aLength)))));
        }
        return groups;
    }

    @Test
    public void diffs_count_as_well() throws Exception {
        TaskArchive small = archive(1);
        put("1", small, changes(small, 100, 1_000));
        put("2", small, changes(small, 100, 1_000));

        assertThat(cache.find("1", 0)).isEmpty();
        assertThat(cache.find("2", 0)).isPresent();
    }

    @Test
    public void a_diff_is_cut_and_says_so() throws Exception {
        List<ChangeGroup> groups = changes(archive(1), 3_000, 10_000).build();

        assertThat(groups).hasSize(3_000);
        assertThat(groups.get(0).diff().get(0)).startsWith("0xxx").endsWith(" ... and 8001 more characters");
        assertThat(groups.stream().flatMap(it -> it.diff().stream()).mapToLong(String::length).sum()).isLessThanOrEqualTo(4_000_000);
        assertThat(groups.get(2_999).diff()).isEmpty();
        assertThat(groups.get(2_999).hiddenLines()).isEqualTo(1);
    }

    @Test
    public void too_many_waiting_checks_are_refused_with_a_reason() throws Exception {
        FakeAgent       agent   = new FakeAgent(new TestClock());
        CountDownLatch  answer  = new CountDownLatch(1);
        TaskArchive     archive = archive(1);
        List<AppTarget> targets = IntStream.range(0, 600).mapToObj(it -> new AppTarget("api-" + it, "api", "host-" + it, "http://host-" + it, archive)).toList();
        AgentCalls      calls   = new AgentCalls(agent, new TestClock());
        agent.onCheck = it -> {
            try {
                answer.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        };
        try {
            assertThatThrownBy(() -> calls.check(targets)).isInstanceOf(ReadableException.class).hasMessageContaining("busy");
        } finally {
            answer.countDown();
        }
    }
}
