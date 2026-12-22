package com.payneteasy.dcagent.operator.service.gate;

import com.payneteasy.dcagent.operator.service.command.error.CommandApiError;
import com.payneteasy.mini.core.error.exception.ApiErrorException;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Supplier;

/**
 * Who changes what right now. A rollout holds its services and the repository for its whole run; a
 * manual push or signal holds one service, a git pull holds the repository. Whoever comes second is
 * refused (409) instead of waiting: the first may take an hour.
 */
public class OperatorGate {

    /** The working copy of the config repository. */
    public static final Object REPOSITORY = "the config repository";

    private final Map<Object, String>    holders  = new HashMap<>();
    private final ReentrantReadWriteLock repoLock = new ReentrantReadWriteLock(true);

    /** Held until closed. */
    @FunctionalInterface
    public interface Lease extends AutoCloseable {
        @Override
        void close();
    }

    /** @throws ApiErrorException 409 when one of the resources is held */
    public Lease acquire(String aHolder, Collection<?> aResources) {
        Set<Object> resources = Set.copyOf(aResources);
        synchronized (holders) {
            for (Object resource : resources) {
                String holder = holders.get(resource);
                if (holder != null) {
                    throw new ApiErrorException(CommandApiError.of(409, "Busy: " + holder + ". Try again when it is finished"));
                }
            }
            resources.forEach(it -> holders.put(it, aHolder));
        }
        return () -> {
            synchronized (holders) {
                resources.forEach(holders::remove);
            }
        };
    }

    /** Reads files of the repository; a pull does not change them meanwhile. */
    public <T> T readRepository(Supplier<T> aReader) {
        repoLock.readLock().lock();
        try {
            return aReader.get();
        } finally {
            repoLock.readLock().unlock();
        }
    }

    /** Changes the working copy; refused while a rollout runs. */
    public <T> T changeRepository(String aHolder, Supplier<T> aChange) {
        try (Lease lease = acquire(aHolder, Set.of(REPOSITORY))) {
            repoLock.writeLock().lock();
            try {
                return aChange.get();
            } finally {
                repoLock.writeLock().unlock();
            }
        }
    }
}
