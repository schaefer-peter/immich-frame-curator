package dev.schaefer.immich.curator.ports;

import dev.schaefer.immich.curator.domain.CuratorState;

public interface CuratorStateStore {

    CuratorState load();

    void save(CuratorState state, boolean dryRun);

    /**
     * Acquires an exclusive, non-blocking lock for a state-mutating run.
     *
     * @throws IllegalStateException if another live run already holds the lock
     */
    RunLock acquireLock();

    interface RunLock extends AutoCloseable {

        @Override
        void close();
    }
}
