package com.jpyrust;

/**
 * A snapshot of a bridge's worker pool, from {@link JPyRustBridge#workerStats()}. Taking it does not occupy a worker.
 *
 * @param slots calls the pool can run at once: workers times threads per worker, or 0 before {@code initialize()} and for remote bridges
 * @param idle slots free right now
 * @param waiting calls waiting for a free slot
 * @param failures calls so far that ended in {@link WorkerCrashedException} or {@link WorkerTimeoutException}
 */
public record WorkerStats(int slots, int idle, int waiting, long failures) {

    /**
     * Slots running a call right now.
     *
     * @return {@code slots - idle}
     */
    public int busy() {
        return slots - idle;
    }
}
