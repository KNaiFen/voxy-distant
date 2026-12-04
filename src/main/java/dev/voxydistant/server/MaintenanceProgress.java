package dev.voxydistant.server;

import java.util.ArrayDeque;

/** Pause-aware active-time, sliding-window throughput, and ETA estimator for maintenance tasks. */
final class MaintenanceProgress {
    static final long WINDOW_NANOS = 30_000_000_000L;
    static final long SAMPLE_INTERVAL_NANOS = 1_000_000_000L;
    static final double WARMUP_SECONDS = 2.0;
    static final double WINDOW_TRANSITION_SECONDS = 5.0;
    static final long WARMUP_COLUMNS = 16;

    private record Sample(long activeNanos, long done) {}

    private final ArrayDeque<Sample> samples = new ArrayDeque<>();
    private long lastTickNanos;
    private long activeNanos;
    private long lastDone;
    private long lastRecordedActiveNanos = -SAMPLE_INTERVAL_NANOS;

    MaintenanceProgress(long startedNanos) {
        this.lastTickNanos = startedNanos;
        this.samples.addLast(new Sample(0L, 0L));
    }

    /** Advances active elapsed time (ignoring paused intervals) and updates sliding-window samples. */
    synchronized void update(long nowNanos, long done, boolean paused) {
        long clampedDone = Math.max(0L, done);
        if (lastTickNanos != 0L && nowNanos > lastTickNanos) {
            if (!paused) {
                activeNanos += nowNanos - lastTickNanos;
            }
        }
        lastTickNanos = nowNanos;
        lastDone = clampedDone;
        if (!paused && activeNanos - lastRecordedActiveNanos >= SAMPLE_INTERVAL_NANOS) {
            samples.addLast(new Sample(activeNanos, clampedDone));
            lastRecordedActiveNanos = activeNanos;
            long cutoff = activeNanos - WINDOW_NANOS;
            while (samples.size() > 2) {
                var iter = samples.iterator();
                iter.next();
                var second = iter.next();
                if (second.activeNanos() <= cutoff) {
                    samples.removeFirst();
                } else {
                    break;
                }
            }
        }
    }

    synchronized double activeSeconds() {
        return activeNanos / 1e9;
    }

    synchronized double overallRate() {
        double seconds = activeNanos / 1e9;
        return seconds <= 0.001 ? 0.0 : lastDone / seconds;
    }

    /** Returns recent sliding-window throughput (columns/sec), falling back to overall rate during early startup. */
    synchronized double recentRate() {
        double activeSec = activeNanos / 1e9;
        if (activeSec <= 0.001) return 0.0;
        if (activeSec < WINDOW_TRANSITION_SECONDS) {
            return lastDone / activeSec;
        }
        Sample oldest = samples.peekFirst();
        if (oldest == null) return lastDone / activeSec;
        double dt = (activeNanos - oldest.activeNanos()) / 1e9;
        if (dt < 1.0) return lastDone / activeSec;
        long delta = lastDone - oldest.done();
        return delta <= 0 ? 0.0 : delta / dt;
    }

    /**
     * Estimates remaining seconds for {@code total} expected items, or returns {@code -1.0}
     * when warm-up is incomplete, total is unknown, or recent throughput is zero.
     */
    synchronized double etaSeconds(long total, boolean running, boolean paused) {
        if (!running || paused || total <= 0) return -1.0;
        long remaining = total - lastDone;
        if (remaining <= 0) return 0.0;
        double activeSec = activeNanos / 1e9;
        if (activeSec < WARMUP_SECONDS || lastDone < WARMUP_COLUMNS) return -1.0;
        double rate = recentRate();
        if (rate <= 0.0) return -1.0;
        return remaining / rate;
    }
}
