package dev.voxydistant.compat.create;

import com.simibubi.create.content.contraptions.AbstractContraptionEntity;
import com.simibubi.create.content.contraptions.Contraption;
import com.simibubi.create.content.trains.entity.CarriageContraptionEntity;
import dev.voxydistant.compat.sable.SableVisualTags;
import dev.voxydistant.objects.SubLevelShapeCodec;
import dev.voxydistant.objects.sable.SubLevelData;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.levelgen.structure.templatesystem.StructureTemplate.StructureBlockInfo;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3d;
import org.joml.Quaterniond;
import org.joml.Quaternionfc;
import org.joml.Vector3d;
import org.joml.Vector3f;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.TreeMap;

/** Only linked when Create is installed. Sable supplies opaque candidates and plot bounds. */
public final class CreateSubLevelContraptions {
    private static final Vec3 X = new Vec3(1, 0, 0), Y = new Vec3(0, 1, 0), Z = new Vec3(0, 0, 1);
    private record Tilt(Field quaternion, Field direction) {}
    private static final ClassValue<Tilt> TILTS = new ClassValue<>() {
        protected Tilt computeValue(Class<?> type) { return new Tilt(field(type, "tiltQuat", Quaternionfc.class), field(type, "direction", Direction.class)); }
    };
    private static final double MIN_POSE_DOT = Math.cos(Math.toRadians(1) / 2);
    private static final double MIN_TRANSLATION_SQUARED = .25 * .25;
    private record Part(Contraption contraption, Quaterniond rotation, Vector3d translation) {}
    public record Sample(List<?> parts, long fingerprint, float radius) {}
    private CreateSubLevelContraptions() {}

    public static Sample sample(ServerLevel level, Collection<?> attached, AABB plot, SubLevelData.Pose pose) {
        TreeMap<Integer, AbstractContraptionEntity> candidates = null;
        for (Object candidate : attached) {
            if (candidate instanceof AbstractContraptionEntity entity) candidates = add(candidates, entity);
            if (candidates != null && candidates.size() == SubLevelShapeCodec.MAX_CONTRAPTIONS) break;
        }
        if (plot != null && (candidates == null || candidates.size() < SubLevelShapeCodec.MAX_CONTRAPTIONS)) {
            for (var entity : level.getEntitiesOfClass(AbstractContraptionEntity.class, plot)) {
                Vec3 anchor = entity.getAnchorVec();
                if (anchor.x >= plot.minX && anchor.x < plot.maxX && anchor.z >= plot.minZ && anchor.z < plot.maxZ) {
                    candidates = add(candidates, entity);
                    if (candidates != null && candidates.size() == SubLevelShapeCodec.MAX_CONTRAPTIONS) break;
                }
            }
        }
        if (candidates == null) return new Sample(List.of(), 0L, pose.boundingRadius());
        var parts = new ArrayList<Part>(candidates.size());
        long fingerprint = 0;
        double radiusSquared = pose.boundingRadius() * (double) pose.boundingRadius();
        for (var entity : candidates.values()) {
            var contraption = entity.getContraption();
            Part part = transform(entity, contraption);
            parts.add(part);
            fingerprint = 31 * fingerprint + entity.getId();
            fingerprint = 31 * fingerprint + ((ContraptionShapeAccess) contraption).voxyDistant$shapeRevision();
            fingerprint = 31 * fingerprint + contraption.getBlocks().size();
            AABB bounds = contraption.bounds;
            if (bounds == null) continue;
            var corner = new Vector3d();
            for (int i = 0; i < 8; i++) {
                corner.set((i & 1) == 0 ? bounds.minX : bounds.maxX, (i & 2) == 0 ? bounds.minY : bounds.maxY, (i & 4) == 0 ? bounds.minZ : bounds.maxZ);
                part.rotation.transform(corner).add(part.translation);
                radiusSquared = Math.max(radiusSquared, corner.distanceSquared(pose.rx(), pose.ry(), pose.rz()));
            }
        }
        return new Sample(List.copyOf(parts), fingerprint, (float) Math.min(4096, Math.sqrt(radiusSquared)));
    }

    public static boolean moved(List<?> accepted, List<?> sampled) {
        if (accepted.size() != sampled.size()) return true;
        for (int i = 0; i < accepted.size(); i++) {
            var a = (Part) accepted.get(i);
            var b = (Part) sampled.get(i);
            if (moved(a.rotation, a.translation, b.rotation, b.translation)) return true;
        }
        return false;
    }

    static boolean moved(Quaterniond a, Vector3d at, Quaterniond b, Vector3d bt) {
        return Math.abs(a.dot(b)) < MIN_POSE_DOT || at.distanceSquared(bt) >= MIN_TRANSLATION_SQUARED;
    }

    private static TreeMap<Integer, AbstractContraptionEntity> add(TreeMap<Integer, AbstractContraptionEntity> candidates, AbstractContraptionEntity entity) {
        if (!(entity instanceof CarriageContraptionEntity) && entity.isAlive() && entity.getContraption() != null
                && !entity.getContraption().getBlocks().isEmpty()) {
            if (candidates == null) candidates = new TreeMap<>();
            candidates.putIfAbsent(entity.getId(), entity);
        }
        return candidates;
    }

    private static Part transform(AbstractContraptionEntity entity, Contraption contraption) {
        Vec3 anchor = entity.getAnchorVec();
        Vec3 x = entity.applyRotation(X, 1), y = entity.applyRotation(Y, 1), z = entity.applyRotation(Z, 1);
        var rotation = new Matrix3d(x.x, x.y, x.z, y.x, y.y, y.z, z.x, z.y, z.z).getNormalizedRotation(new Quaterniond()).normalize();
        Tilt fields = TILTS.get(entity.getClass());
        Quaternionfc tilt = null;
        var pivot = new Vector3f();
        try {
            if (fields.direction != null && fields.quaternion != null && fields.direction.get(entity) instanceof Direction direction
                    && fields.quaternion.get(entity) instanceof Quaternionfc q) {
                tilt = q;
                pivot.set(direction.getStepX(), direction.getStepY(), direction.getStepZ()).mul(.75f);
            }
        } catch (IllegalAccessException e) { throw new IllegalStateException(e); }
        return new Part(contraption, rotation, SubLevelData.contraptionTranslation(new Vector3d(anchor.x, anchor.y, anchor.z), rotation, tilt, pivot));
    }

    public static final class Capture {
        private final Iterator<?> parts;
        private final int x, y, z;
        private final SubLevelShapeCodec.TagBudget budget;
        private Iterator<StructureBlockInfo> entries;
        private Part part;
        private List<SubLevelData.Block> blocks;
        private List<SubLevelData.LightEmitter> emitters;
        private List<SubLevelData.BlockEntityTag> tags;
        private int count;
        public final List<SubLevelData.SubContraption> result = new ArrayList<>();
        public Capture(List<?> parts, int x, int y, int z, SubLevelShapeCodec.TagBudget budget) {
            this.parts = parts.iterator(); this.x = x; this.y = y; this.z = z; this.budget = budget;
        }

        public boolean step(long deadline, java.util.function.LongSupplier nanoClock) {
            while (nanoClock.getAsLong() < deadline) {
                if (entries == null || !entries.hasNext()) {
                    if (part != null && !blocks.isEmpty()) {
                        var t = part.translation;
                        var q = part.rotation;
                        result.add(new SubLevelData.SubContraption((float) (t.x - x), (float) (t.y - y), (float) (t.z - z),
                                (float) q.x, (float) q.y, (float) q.z, (float) q.w, blocks, emitters, tags));
                    }
                    if (!parts.hasNext()) return true;
                    part = (Part) parts.next();
                    entries = part.contraption.getBlocks().values().iterator();
                    blocks = new ArrayList<>(); emitters = new ArrayList<>(); tags = new ArrayList<>();
                    continue;
                }
                var info = entries.next();
                var pos = info.pos(); var state = info.state();
                if (state.isAir()) continue;
                int px = pos.getX(), py = pos.getY(), pz = pos.getZ();
                if (++count > SubLevelShapeCodec.MAX_BLOCKS || Math.abs((long) px) > 4096 || Math.abs((long) py) > 2047 || Math.abs((long) pz) > 4096)
                    throw new SubLevelShapeCodec.LimitException();
                blocks.add(new SubLevelData.Block(px, py, pz, state));
                var nbt = info.nbt();
                int emission = state.getLightEmission();
                if (emission == 0 && nbt != null && nbt.contains("Material", Tag.TAG_COMPOUND))
                    emission = NbtUtils.readBlockState(BuiltInRegistries.BLOCK.asLookup(), nbt.getCompound("Material")).getLightEmission();
                emission = Math.max(0, Math.min(15, emission));
                if (emission > 0) emitters.add(new SubLevelData.LightEmitter(px, py, pz, emission));
                var update = ((ContraptionShapeAccess) part.contraption).voxyDistant$updateTags().get(pos);
                var tag = SableVisualTags.bounded(px, py, pz, update == null || update.isEmpty() ? nbt : update, budget);
                if (tag != null) tags.add(tag);
            }
            return false;
        }
    }

    private static Field field(Class<?> type, String name, Class<?> expected) {
        for (; type != null; type = type.getSuperclass()) try {
            Field field = type.getDeclaredField(name);
            if (expected.isAssignableFrom(field.getType()) && field.trySetAccessible()) return field;
        } catch (NoSuchFieldException ignored) { /* Search inherited fields. */ }
        return null;
    }
}
