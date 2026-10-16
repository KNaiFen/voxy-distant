package dev.voxydistant.objects;

/** Client-thread pose history. Sample ticks are nondecreasing within one object session. */
public final class PoseTimeline {
    /** Flags: crouch, sprint, swim, fallFly, invisible, teleport, sleeping in bits 0 through 6. */
    public record Sample(long sequence, long tick, double x, double y, double z,
                         float bodyYaw, float headYaw, float pitch, int flags,float worldYOffset) {
        public Sample(long sequence,long tick,double x,double y,double z,float bodyYaw,float headYaw,float pitch,int flags){
            this(sequence,tick,x,y,z,bodyYaw,headYaw,pitch,flags,0);
        }
    }

    private final Sample[] history = new Sample[4];
    private int size;

    public void reset() {
        java.util.Arrays.fill(this.history, null);
        this.size = 0;
    }

    public boolean empty() { return this.size == 0; }
    public Sample latest() { return this.empty() ? null : this.history[this.size - 1]; }

    /** Returns false for an old sequence. A same-tick sample replaces that tick's pose. */
    public boolean add(Sample sample) {
        Sample previous = this.latest();
        if (previous != null) {
            if (sample.sequence <= previous.sequence) return false;
            double dx = sample.x - previous.x, dy = sample.y - previous.y, dz = sample.z - previous.z;
            if ((sample.flags & 32) != 0 || dx * dx + dy * dy + dz * dz > 256) this.reset();
            else if (sample.tick == previous.tick) {
                this.history[this.size - 1] = sample;
                return true;
            }
        }
        if (this.size == this.history.length) {
            System.arraycopy(this.history, 1, this.history, 0, --this.size);
        }
        this.history[this.size++] = sample;
        return true;
    }

    /**
     * Null when empty. Returned sequence/tick identify the newest received sample,
     * while position/angles describe displayTick and flags switch at the next sample's tick.
     * Extrapolation stops after min(2 ticks, the last sampling interval).
     */
    public Sample sample(double displayTick) {
        if (this.empty()) return null;
        Sample newest = this.latest(), first = this.history[0];
        Sample from = first, to = first;
        double amount = 0;
        if (displayTick > first.tick) {
            for (int i = 1; i < this.size; i++) {
                from = this.history[i - 1];
                to = this.history[i];
                if (displayTick <= to.tick) break;
            }
            if (from != to) {
                long interval = to.tick - from.tick;
                double end = to.tick + Math.min(2, interval);
                amount = (Math.min(displayTick, end) - from.tick) / interval;
            }
        }
        return new Sample(newest.sequence, newest.tick,
                from.x + (to.x - from.x) * amount,
                from.y + (to.y - from.y) * amount,
                from.z + (to.z - from.z) * amount,
                angle(from.bodyYaw, to.bodyYaw, amount),
                angle(from.headYaw, to.headYaw, amount),
                angle(from.pitch, to.pitch, amount),
                amount < 1 ? from.flags : to.flags,
                (float)(from.worldYOffset+(to.worldYOffset-from.worldYOffset)*amount));
    }

    private static float angle(float from, float to, double amount) {
        double delta = ((double) to - from) % 360;
        if (delta >= 180) delta -= 360;
        if (delta < -180) delta += 360;
        return (float) (from + delta * amount);
    }
}
