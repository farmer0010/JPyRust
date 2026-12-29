package com.jpyrust;

public record WorkerStats(int slots, int idle, int waiting, long failures) {

    public int busy() {
        return slots - idle;
    }
}
