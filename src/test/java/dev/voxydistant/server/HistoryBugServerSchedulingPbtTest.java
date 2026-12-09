package dev.voxydistant.server;

import dev.voxydistant.movement.RequestShape;
import dev.voxydistant.network.ByteBudget;
import dev.voxydistant.network.Protocol;
import dev.voxydistant.objects.create.TrackData;
import dev.voxydistant.pbt.PropertyTestSupport;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Consumer;
import net.minecraft.resources.ResourceLocation;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.*;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Property-based tests for server scheduling, priority queue, byte budget, bandwidth fairness arbiter,
 * track read admission, and maintenance stats formatting:
 * commits 0b62122, 8627d70, 26cb8b6, 9d24e13, e488b9b, 83f2d69, aecbabb.
 */
public class HistoryBugServerSchedulingPbtTest {
    private static long posKey(Protocol.Want w) {
        return (w.x() & 0xffffffffL) | ((long) w.z() << 32);
    }

    private static Protocol.Want scanPoll(LinkedHashMap<Long, Protocol.Want> map, RequestShape shape, int px, int pz, boolean oldest) {
        if (map.isEmpty()) return null;
        Protocol.Want best;
        if (oldest) {
            best = map.firstEntry().getValue();
        } else {
            best = null;
            double bestScore = Double.POSITIVE_INFINITY;
            long bestDist = Long.MAX_VALUE;
            for (var c : map.values()) {
                long dx = (long) c.x() - px, dz = (long) c.z() - pz, dist = dx * dx + dz * dz;
                double score = shape == null ? dist : shape.score(c.x(), c.z());
                if (best == null) {
                    best = c; bestScore = score; bestDist = dist;
                } else {
                    int cmp = Double.compare(score, bestScore);
                    if (cmp == 0) cmp = Long.compare(dist, bestDist);
                    if (cmp == 0) cmp = Integer.compare(c.x(), best.x());
                    if (cmp == 0) cmp = Integer.compare(c.z(), best.z());
                    if (cmp < 0) { best = c; bestScore = score; bestDist = dist; }
                }
            }
        }
        map.remove(posKey(best));
        return best;
    }

    @Test
    void pendingRequestsHeapMatchesReferenceLinearScanAcrossRandomSequences() {
        PropertyTestSupport.forAll("PendingRequests_HeapMatchesLinearScan", 200, 0x2E4D146L, (rng, trial) -> {
            var pq = new PendingRequests();
            var ref = new LinkedHashMap<Long, Protocol.Want>();
            RequestShape shape = PropertyTestSupport.randomShape(rng, 128);
            int px = shape.playerX(), pz = shape.playerZ();

            for (int step = 0; step < 120; step++) {
                int op = rng.nextInt(10);
                if (op < 5) {
                    int x = px + rng.nextInt(-256, 257);
                    int z = pz + rng.nextInt(-256, 257);
                    var want = new Protocol.Want(x, z, step, rng.nextInt(5), step + 1L, rng.nextInt(5));
                    long k = posKey(want);
                    pq.put(k, want);
                    ref.put(k, want);
                } else if (op < 7 && !ref.isEmpty()) {
                    var keys = new ArrayList<>(ref.keySet());
                    long k = keys.get(rng.nextInt(keys.size()));
                    assertEquals(ref.remove(k), pq.remove(k));
                } else if (op == 7) {
                    shape = rng.nextInt(5) == 0 ? null : PropertyTestSupport.randomShape(rng, 128);
                    px = shape == null ? rng.nextInt(-200, 201) : shape.playerX();
                    pz = shape == null ? rng.nextInt(-200, 201) : shape.playerZ();
                } else {
                    boolean oldest = rng.nextInt(4) == 0;
                    assertEquals(scanPoll(ref, shape, px, pz, oldest), pq.poll(shape, px, pz, oldest));
                }
                assertEquals(ref.size(), pq.size());
            }
            while (!ref.isEmpty()) {
                assertEquals(scanPoll(ref, shape, px, pz, false), pq.poll(shape, px, pz, false));
            }
            assertNull(pq.poll(shape, px, pz, false));
        });
    }

    @Test
    void byteBudgetPreservesNonNegativeConservationAndCapUnderMonotonicPositiveTime() {
        PropertyTestSupport.forAll("ByteBudget_MonotonicConservation", 300, 0xB77EB0D6L, (rng, trial) -> {
            var budget = new ByteBudget();
            long now = 1_000_000L + rng.nextLong(1_000_000_000L); // strictly non-zero monotonic start
            for (int step = 0; step < 80; step++) {
                double rate = 1_000.0 + rng.nextDouble() * 50_000_000.0;
                now += rng.nextLong(0, 250_000_000L);
                budget.update(now, rate);
                int avail = budget.available();
                double cap = Math.max(65536.0, rate * 0.1);
                assertTrue(avail >= 0, "available negative: " + avail);
                assertTrue(avail <= (long) Math.ceil(cap) + 1, "available exceeded cap: " + avail + " > " + cap);

                if (avail > 0) {
                    int spend = rng.nextInt(avail + 1);
                    budget.spend(spend);
                    assertTrue(budget.available() >= 0 && budget.available() <= avail - spend + 1);
                }
                assertThrows(IllegalArgumentException.class, () -> budget.spend(-1));
                int over = budget.available() + 1;
                if (over > 0) assertThrows(IllegalArgumentException.class, () -> budget.spend(over));
            }
        });
    }

    @Test
    void objectSendArbiterEnforcesBudgetsAndPreventsTerrainOrObjectStarvation() {
        PropertyTestSupport.forAll("ObjectSendArbiter_BudgetConservationAndFairness", 150, 0x26CB8B6L, (rng, trial) -> {
            var arbiter = new ObjectSendArbiter();
            UUID peerA = new UUID(1, trial);
            UUID peerB = new UUID(2, trial);
            var total = new ByteBudget();
            var personalA = new ByteBudget();
            var personalB = new ByteBudget();
            var share = new ByteBudget();
            long now = 1_000_000_000L;
            double totalRate = 400_000.0 + rng.nextDouble() * 1_000_000.0;
            double shareRate = totalRate * 0.5;
            int terrainSent = 0, timelySent = 0, bulkSent = 0;

            for (int tick = 0; tick < 80; tick++) {
                now += 50_000_000L; // 50ms tick
                total.update(now, totalRate);
                personalA.update(now, totalRate * 0.7);
                personalB.update(now, totalRate * 0.7);
                share.update(now, shareRate);

                arbiter.begin(peerA);
                arbiter.begin(peerB);

                int timelySize = 256 + rng.nextInt(2048);
                if (arbiter.trySend(peerA, ObjectSendArbiter.Lane.TIMELY, timelySize, totalRate * 0.7, total, personalA, share, now, shareRate)) {
                    timelySent++;
                }
                int bulkSize = 4096 + rng.nextInt(28000); // within <= 65536 supported limit
                if (arbiter.trySend(peerB, ObjectSendArbiter.Lane.TRAIN, bulkSize, totalRate * 0.7, total, personalB, share, now, shareRate)) {
                    bulkSent++;
                }
                int terrainAvail = arbiter.terrainAvailable(peerA, total, personalA, now, shareRate);
                assertTrue(terrainAvail >= 0 && terrainAvail <= Math.min(total.available(), personalA.available()));
                int terrainChunk = Math.min(terrainAvail, 4096);
                if (terrainChunk > 0) {
                    total.spend(terrainChunk);
                    personalA.spend(terrainChunk);
                    terrainSent++;
                }

                assertTrue(total.available() >= 0 && personalA.available() >= 0 && personalB.available() >= 0 && share.available() >= 0);
                arbiter.end(peerA);
                arbiter.end(peerB);
            }
            assertTrue(timelySent > 0, "TIMELY lane starved");
            assertTrue(bulkSent > 0, "BULK lane starved");
            assertTrue(terrainSent > 0, "Terrain lane starved");
        });
    }

    // Bridge for ASM-instrumented StraightTrackSources property test (commit 9d24e13, e488b9b)
    private static TrackData.ChunkKey acceptedKey;
    private static final List<TrackData.ChunkKey> triedKeys = new ArrayList<>();
    private static boolean busyFlag;
    public static RemoteServer.TrackReadAdmission hookRead(TrackData.ChunkKey key, Consumer<?> cb) {
        triedKeys.add(key);
        if (busyFlag) return RemoteServer.TrackReadAdmission.BUSY;
        return key.equals(acceptedKey) ? RemoteServer.TrackReadAdmission.ACCEPTED : RemoteServer.TrackReadAdmission.DEFERRED;
    }

    private static Class<?> loadInstrumentedTrackSources() throws Exception {
        String name = "dev.voxydistant.server.objects.StraightTrackSources";
        byte[] original;
        try (var in = HistoryBugServerSchedulingPbtTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
            original = in.readAllBytes();
        }
        var writer = new ClassWriter(0);
        new ClassReader(original).accept(new ClassVisitor(Opcodes.ASM9, writer) {
            @Override
            public MethodVisitor visitMethod(int access, String method, String descriptor, String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM9, super.visitMethod(access, method, descriptor, signature, exceptions)) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String method, String descriptor, boolean itf) {
                        if (owner.equals("dev/voxydistant/server/RemoteServer") && method.equals("readTrackChunk")) {
                            owner = "dev/voxydistant/server/HistoryBugServerSchedulingPbtTest";
                            method = "hookRead";
                        }
                        super.visitMethodInsn(opcode, owner, method, descriptor, itf);
                    }
                };
            }
        }, 0);
        byte[] bytes = writer.toByteArray();
        return new ClassLoader(HistoryBugServerSchedulingPbtTest.class.getClassLoader()) {
            Class<?> define() { return defineClass(name, bytes, 0, bytes.length); }
        }.define();
    }

    @Test
    void straightTrackAdmissionEventuallyReachesTailCandidateForAnyPosition() throws Exception {
        Class<?> src = loadInstrumentedTrackSources();
        Method begin = src.getDeclaredMethod("begin"); begin.setAccessible(true);
        Method demand = src.getDeclaredMethod("demand", UUID.class, List.class); demand.setAccessible(true);
        Method tick = src.getDeclaredMethod("tick"); tick.setAccessible(true);
        Method reset = src.getDeclaredMethod("reset"); reset.setAccessible(true);

        PropertyTestSupport.forAll("StraightTrackSources_NoHeadOfLineStarvation", 80, 0x9D24E13L, (rng, trial) -> {
            reset.invoke(null);
            triedKeys.clear();
            busyFlag = false;
            int n = 1 + rng.nextInt(40);
            int targetIdx = rng.nextInt(n);
            var keys = new ArrayList<TrackData.ChunkKey>(n);
            var dim = ResourceLocation.fromNamespaceAndPath("minecraft", "overworld");
            for (int i = 0; i < n; i++) keys.add(new TrackData.ChunkKey(dim, i, trial));
            acceptedKey = keys.get(targetIdx);
            UUID peer = new UUID(0, trial);

            int maxTicks = (n + 7) / 8 + 2;
            boolean reached = false;
            for (int t = 0; t < maxTicks; t++) {
                begin.invoke(null);
                demand.invoke(null, peer, keys);
                tick.invoke(null);
                if (triedKeys.contains(acceptedKey)) {
                    reached = true;
                    break;
                }
            }
            assertTrue(reached, "Candidate at index " + targetIdx + "/" + n + " starved by head-of-line blocking");
        });
    }
}
