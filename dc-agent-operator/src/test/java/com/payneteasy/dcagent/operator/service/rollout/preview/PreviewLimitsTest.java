package com.payneteasy.dcagent.operator.service.rollout.preview;

import com.payneteasy.dcagent.operator.service.error.ReadableException;
import com.payneteasy.dcagent.operator.service.rollout.FakeAgent;
import com.payneteasy.dcagent.operator.service.rollout.TestClock;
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
        List<AppTarget> targets = IntStream.range(0, 10).mapToObj(it -> new AppTarget("api-" + it, "api", "host-" + it, "http://host-" + it, aArchive)).toList();
        cache.put(new RolloutPreview(aId, null, "title", "yaml", null, targets, null, 0), 0);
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
