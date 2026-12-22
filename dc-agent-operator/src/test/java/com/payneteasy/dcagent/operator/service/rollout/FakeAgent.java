package com.payneteasy.dcagent.operator.service.rollout;

import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceActionType;
import com.payneteasy.dcagent.core.remote.agent.controlplane.model.ServiceStateType;
import com.payneteasy.dcagent.operator.service.checktext.CheckReport;
import com.payneteasy.dcagent.operator.service.checktext.CheckTextParser;
import com.payneteasy.dcagent.operator.service.rollout.agent.IRolloutAgent;
import com.payneteasy.dcagent.operator.service.rollout.agent.RolloutAgentException;
import com.payneteasy.dcagent.operator.service.rollout.agent.ServiceSnapshot;
import com.payneteasy.dcagent.operator.service.rollout.resolve.AppTarget;
import com.payneteasy.dcagent.operator.service.rollout.resolve.ServiceAddress;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Consumer;

/** Agents of all hosts with a supervise that behaves like the real one: one service per host. */
public class FakeAgent implements IRolloutAgent {

    /** Changes of hosts in the order they were made. */
    public final List<String>        changes     = Collections.synchronizedList(new ArrayList<>());
    /** What a check answers, by host; no entry — nothing to do. */
    public final Map<String, String> checks      = Collections.synchronizedMap(new HashMap<>());
    public final Set<String>         unreachable = Collections.synchronizedSet(new HashSet<>());
    /** Hosts whose service exits right after every start. */
    public final Set<String>         crashing    = Collections.synchronizedSet(new HashSet<>());
    /** Hosts where a push fails halfway. */
    public final Set<String>         brokenPush  = Collections.synchronizedSet(new HashSet<>());
    /** Hosts where a signal is delivered, but its answer is lost. */
    public final Set<String>         lostAnswer  = Collections.synchronizedSet(new HashSet<>());
    /** Hosts whose service rereads its files on HUP. */
    public final Set<String>         reloading   = Collections.synchronizedSet(new HashSet<>());
    /** Called with "push host" or "svc -h host" right before it happens. */
    public volatile Consumer<String> before      = it -> { };

    /** Called at the start of every check and every view with the host. */
    public volatile Consumer<String> onCheck     = it -> { };
    public volatile Consumer<String> onView      = it -> { };

    /** Hosts whose service has a {@code down} file: the agent does not tell that it is stopping. */
    public final Set<String>         downFile    = Collections.synchronizedSet(new HashSet<>());
    /** Hosts whose process does not end when it is told to stop. */
    public final Set<String>         slowStop    = Collections.synchronizedSet(new HashSet<>());
    /** Hosts that do not tell since when the service is in its state. */
    public final Set<String>         timeless    = Collections.synchronizedSet(new HashSet<>());

    private final Map<String, Process> processes = new HashMap<>();
    private final TestClock            clock;
    private long                       nextPid   = 100;

    public FakeAgent(TestClock aClock) {
        clock = aClock;
    }

    /** One changed line in a file of a mounted directory. */
    public static String configChange(String aService) {
        return change("/opt/" + aService + "/conf/app.yaml");
    }

    public static String change(String aPath) {
        return "\uD83D\uDDC3️  Will copy file /tmp/docker-api-1797909176000-0a1b2c3d/x to " + aPath + " ...\n"
                + "  --- x\n  +++ modified.txt\n  @@ -1,1 +1,1 @@\n  -a: 0\n  +a: 1\n";
    }

    public synchronized void running(String aHost) {
        processes.put(aHost, new Process(nextPid++, clock.now(), true));
    }

    public synchronized void restartedWithSamePid(String aHost) {
        processes.put(aHost, new Process(processes.get(aHost).pid, clock.now() + 2, true));
    }

    public synchronized void stopped(String aHost) {
        processes.put(aHost, new Process(0, clock.now(), false));
    }

    /** Started long ago: no need to look for a loop. */
    public synchronized void runningForHours(String aHost) {
        processes.put(aHost, new Process(nextPid++, clock.now() - 3_600_000, true));
    }

    public synchronized boolean isRunning(String aHost) {
        return processes.get(aHost).pid > 0;
    }

    @Override
    public CheckReport check(AppTarget aTarget) {
        onCheck.accept(aTarget.host());
        checkReachable(aTarget.host());
        return new CheckTextParser().parse(checks.getOrDefault(aTarget.host(), "\n"));
    }

    @Override
    public void push(AppTarget aTarget) {
        checkReachable(aTarget.host());
        apply("push " + aTarget.host());
        if (brokenPush.contains(aTarget.host())) {
            throw new RolloutAgentException(aTarget.host() + " answered 500: No space left on device");
        }
        checks.remove(aTarget.host());
    }

    @Override
    public ServiceSnapshot view(ServiceAddress aService) {
        onView.accept(aService.host());
        return snapshot(aService);
    }

    private synchronized ServiceSnapshot snapshot(ServiceAddress aService) {
        checkReachable(aService.host());
        Process process = processes.get(aService.host());
        if (process == null) {
            throw new RolloutAgentException(aService.host() + ": cannot read the run file of " + aService.serviceName());
        }
        if (process.wanted && crashing.contains(aService.host())) {
            // a second of life, then supervise waits a second
            long second = (clock.now() - process.when) / 1000;
            process = second % 2 == 0
                    ? new Process(process.pid + 10_000 + second, process.when + second * 1000, true)
                    : new Process(0, process.when + second * 1000, true);
        }
        return new ServiceSnapshot(stateOf(aService.host(), process), null, true, process.pid, timeless.contains(aService.host()) ? 0 : process.when
                , "log of " + aService.host());
    }

    private ServiceStateType stateOf(String aHost, Process aProcess) {
        if (downFile.contains(aHost)) {
            return aProcess.pid > 0 ? ServiceStateType.UP_NORMALLY_DOWN : ServiceStateType.DOWN;
        }
        return aProcess.pid > 0 ? ServiceStateType.UP : ServiceStateType.DOWN_NORMALLY_UP;
    }

    @Override
    public void signal(ServiceAddress aService, ServiceActionType aAction) {
        checkReachable(aService.host());
        apply("svc " + aAction.getOption() + " " + aService.host());
        synchronized (this) {
            Process process = processes.get(aService.host());
            boolean start   = switch (aAction) {
                case DOWN      -> false;
                case UP        -> process.pid == 0;
                case HANGUP    -> process.pid > 0 && !reloading.contains(aService.host());
                case TERMINATE -> process.pid > 0;
                default        -> throw new IllegalArgumentException("A rollout does not send " + aAction);
            };
            if (start) {
                processes.put(aService.host(), new Process(nextPid++, clock.now() + 1, true));
            } else if (aAction == ServiceActionType.DOWN && !slowStop.contains(aService.host())) {
                processes.put(aService.host(), new Process(0, clock.now() + 1, false));
            }
        }
        if (lostAnswer.contains(aService.host())) {
            throw new RolloutAgentException(aService.host() + ": read timed out");
        }
    }

    private void apply(String aChange) {
        before.accept(aChange);
        changes.add(aChange);
    }

    private void checkReachable(String aHost) {
        if (unreachable.contains(aHost)) {
            throw new RolloutAgentException(aHost + ": connection refused");
        }
    }

    private record Process(long pid, long when, boolean wanted) {
    }
}
