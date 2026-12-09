package dev.voxydistant.network;

/** Burst capped at 100 ms or one maximum whole track packet; monotonic time, byte accounting. */
public final class ByteBudget {
    private long last;
    private double credit;
    private boolean initialized;
    public void update(long now, double bytesPerSecond) {
        if (!Double.isFinite(bytesPerSecond) || bytesPerSecond < 0) bytesPerSecond = 0;
        double cap = Math.max(65536, bytesPerSecond * 0.1);
        if (!initialized) { last = now; credit = Math.min(cap, bytesPerSecond / 20); initialized = true; }
        credit = Math.min(cap, credit + Math.max(0, now - last) / 1e9 * bytesPerSecond); last = now;
    }
    public int available() { return (int) Math.min(Integer.MAX_VALUE, credit); }
    public void spend(int bytes) {
        if (bytes < 0 || bytes > available()) throw new IllegalArgumentException("Bandwidth exceeded");
        credit -= bytes;
    }
}
