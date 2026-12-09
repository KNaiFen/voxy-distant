package dev.voxydistant.objects;

import dev.voxydistant.objects.sable.SubLevelData.Pose;

import java.util.Arrays;

/** Client-thread history of strictly increasing ticks; the newest tick can be replaced. */
public final class QuaternionPoseTimeline {
    private final Pose[] history = new Pose[4];
    private int start, size;

    public Pose latest() { return size == 0 ? null : at(size - 1); }

    public void reset() {
        Arrays.fill(history, null);
        start = size = 0;
    }

    private Pose at(int index) { return history[(start + index) & 3]; }

    public enum Update { OLD, ACCEPTED, JUMP }

    public Update add(Pose pose) {
        Pose previous = latest();
        Update result = Update.ACCEPTED;
        if (previous != null) {
            if (pose.tick() < previous.tick()) return Update.OLD;
            if (distanceSquared(pose.x() - previous.x(), pose.y() - previous.y(), pose.z() - previous.z()) > 256
                    || distanceSquared(pose.rx() - previous.rx(), pose.ry() - previous.ry(), pose.rz() - previous.rz()) > 256) {
                reset();
                result = Update.JUMP;
            } else if (pose.tick() == previous.tick()) {
                history[(start + size - 1) & 3] = pose;
                return result;
            }
        }
        history[(start + size) & 3] = pose;
        if (size == history.length) start = (start + 1) & 3;
        else size++;
        return result;
    }

    public Pose sample(double displayTick) {
        if (size == 0) return null;
        if (!Double.isFinite(displayTick)) return latest();
        Pose from = at(0);
        if (size == 1 || displayTick <= from.tick()) return from;
        Pose to = at(1);
        for (int i = 2; displayTick > to.tick() && i < size; i++) {
            from = to;
            to = at(i);
        }
        long interval = to.tick() - from.tick();
        double amount = Math.min(displayTick - from.tick(), interval + Math.min(2, interval)) / interval;
        double dot = (double) from.qx() * to.qx() + (double) from.qy() * to.qy()
                + (double) from.qz() * to.qz() + (double) from.qw() * to.qw();
        boolean validRotation = validQuaternion(from.qx(), from.qy(), from.qz(), from.qw())
                && validQuaternion(to.qx(), to.qy(), to.qz(), to.qw());
        double fromNorm = validRotation ? inverseLength(from.qx(), from.qy(), from.qz(), from.qw()) : 0;
        double toNorm = validRotation ? inverseLength(to.qx(), to.qy(), to.qz(), to.qw()) : 0;
        dot *= fromNorm * toNorm;
        double angle = Math.acos(Math.min(1.0, Math.abs(dot)));
        double left = 1 - amount, right = amount;
        if (angle > 1e-7) {
            double sine = Math.sin(angle);
            left = Math.sin(left * angle) / sine;
            right = Math.sin(right * angle) / sine;
        }
        if (dot < 0) right = -right;
        left *= fromNorm; right *= toNorm;
        double x = left * from.qx() + right * to.qx(), y = left * from.qy() + right * to.qy();
        double z = left * from.qz() + right * to.qz(), w = left * from.qw() + right * to.qw();
        double inv = inverseLength(x, y, z, w);
        if (!validRotation || !Double.isFinite(inv)) { x = y = z = 0; w = 1; }
        else { x *= inv; y *= inv; z *= inv; w *= inv; }
        Pose state = amount < 1 ? from : to;
        return new Pose(state.key(), state.tick(), lerp(from.x(), to.x(), amount), lerp(from.y(), to.y(), amount),
                lerp(from.z(), to.z(), amount), (float) x, (float) y, (float) z, (float) w,
                lerp(from.rx(), to.rx(), amount), lerp(from.ry(), to.ry(), amount), lerp(from.rz(), to.rz(), amount),
                state.boundingRadius(), state.shapeVersion(), state.dormant());
    }

    private static double distanceSquared(double x, double y, double z) { return x*x + y*y + z*z; }
    private static double inverseLength(double x, double y, double z, double w) { return 1.0 / Math.sqrt(x*x + y*y + z*z + w*w); }
    private static boolean validQuaternion(float x, float y, float z, float w) {
        double lengthSquared = (double) x*x + (double) y*y + (double) z*z + (double) w*w;
        return Double.isFinite(lengthSquared) && lengthSquared > 0;
    }
    private static double lerp(double from, double to, double amount) { return from + (to - from) * amount; }
}
