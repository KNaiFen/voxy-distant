package dev.voxydistant.compat.sable;

import com.mojang.logging.LogUtils;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.platform.Platform;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;
import org.joml.Vector3d;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.Proxy;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;

/** Sable classes are resolved separately per physical side, after mod discovery. */
public final class SableBridge {
    private static final String SABLE = "dev.ryanhcode.sable.";
    private static final ClientSableView UNTRACKED = id -> null;
    private static final ClientSableView.Bounds EMPTY_BOUNDS = new ClientSableView.Bounds(1, 1, 1, 0, 0, 0);
    public interface ChunkPredicate { boolean test(int chunkX, int chunkZ); }
    public static final ChunkPredicate NO_PLOTS = (x, z) -> false;
    public static final ChunkPredicate ALL_PLOTS = (x, z) -> true;
    // Test only: overrides coordinate checks without linking Sable.
    static volatile ChunkPredicate plotOverride;
    private SableBridge() {}

    public static boolean isPlotChunk(Level level, int chunkX, int chunkZ) {
        if (level == null) return false;
        var override = plotOverride;
        if (override != null) return override.test(chunkX, chunkZ);
        return Platform.isLoaded("sable") && isPlotChunk(level, chunkX, chunkZ, PlotLink.INSTANCE);
    }

    static boolean isPlotChunk(Level level, int x, int z, PlotBinding binding) {
        if (binding == null || Capability.PLOT.failed.get()) return true;
        try {
            Object container = (Object) binding.getContainer.invokeExact(level);
            return container != null && binding.contains(container, x, z);
        } catch (Throwable e) {
            Capability.PLOT.fail(e);
            return true;
        }
    }

    public static boolean isPlotChunk(LevelChunk chunk) {
        return chunk != null && isPlotChunk(chunk.getLevel(), chunk.getPos().x, chunk.getPos().z);
    }

    /** Captures the container on the level thread. inBounds only reads its final grid coordinates. */
    public static ChunkPredicate plotFilter(Level level) {
        if (level == null) return NO_PLOTS;
        var override = plotOverride;
        if (override != null) return override;
        return Platform.isLoaded("sable") ? plotFilter(level, PlotLink.INSTANCE) : NO_PLOTS;
    }

    static ChunkPredicate plotFilter(Level level, PlotBinding binding) {
        if (binding == null || Capability.PLOT.failed.get()) return ALL_PLOTS;
        try {
            Object container = (Object) binding.getContainer.invokeExact(level);
            if (container == null) return NO_PLOTS;
            return (x, z) -> {
                try { return binding.contains(container, x, z); }
                catch (Throwable e) { Capability.PLOT.fail(e); return true; }
            };
        } catch (Throwable e) {
            Capability.PLOT.fail(e);
            return ALL_PLOTS;
        }
    }

    public static Server server() { return server(Platform.isLoaded("sable")); }
    static Server server(boolean sableLoaded) { return sableLoaded && !serverFailed() ? ServerBinding.INSTANCE : null; }
    static boolean serverFailed() { return Capability.SERVER.failed.get(); }
    public static boolean clientFailed() { return Capability.CLIENT.failed.get(); }

    public static ClientSableView client(Object level) {
        if (clientFailed()) return null;
        if (!Platform.isLoaded("sable")) return UNTRACKED;
        var bridge = ClientBinding.INSTANCE;
        if (bridge == null) return null;
        return client(level, bridge.getContainer, bridge);
    }

    static ClientSableView client(Object level, MethodHandle getContainer, Client bridge) {
        if (clientFailed()) return null;
        try {
            Object container = (Object) getContainer.invokeExact(level);
            return container == null ? UNTRACKED : id -> bridge.tracked(container, id);
        } catch (Throwable e) {
            Capability.CLIENT.fail(e);
            return null;
        }
    }

    public static UUID renderDataId(Object renderData) {
        if (renderData == null || clientFailed() || !Platform.isLoaded("sable")) return null;
        var bridge = ClientBinding.INSTANCE;
        return bridge == null ? null : renderDataId(renderData, bridge.renderSubLevel, bridge.id);
    }

    static UUID renderDataId(Object renderData, MethodHandle renderSubLevel, MethodHandle id) {
        if (renderData == null || clientFailed()) return null;
        try {
            Object subLevel = (Object) renderSubLevel.invokeExact(renderData);
            return subLevel == null ? null : (UUID) id.invokeExact(subLevel);
        } catch (Throwable e) {
            Capability.CLIENT.fail(e);
            return null;
        }
    }

    private static final class ServerBinding { private static final Server INSTANCE = load(Capability.SERVER, Server::new); }
    private static final class ClientBinding { private static final Client INSTANCE = load(Capability.CLIENT, Client::new); }
    private static final class PlotLink {
        private static final PlotBinding INSTANCE = load(Capability.PLOT, PlotBinding::link);
    }
    record PlotBinding(MethodHandle getContainer, MethodHandle inBounds) {
        private static PlotBinding link() throws ReflectiveOperationException {
            var container = sable("api.sublevel.SubLevelContainer");
            return new PlotBinding(containerGetter(container, container, Level.class, Level.class),
                    method(container, "inBounds", boolean.class, int.class, int.class));
        }
        private boolean contains(Object container, int x, int z) throws Throwable {
            return Capability.PLOT.failed.get() || (boolean) inBounds.invokeExact(container, x, z);
        }
    }

    enum Capability {
        PLOT, CLIENT, SERVER;
        final AtomicBoolean linkWarning = new AtomicBoolean();
        final AtomicBoolean failed = new AtomicBoolean();

        void fail(Throwable e) {
            if (e instanceof Error error && !(error instanceof LinkageError)) throw error;
            if (failed.compareAndSet(false, true))
                LogUtils.getLogger().warn("Disabled the Sable {} bridge after a runtime failure", name(), e);
        }
    }

    interface Binding<T> { T resolve() throws ReflectiveOperationException; }
    static <T> T load(Capability capability, Binding<T> binding) {
        try { return binding.resolve(); }
        catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (capability.linkWarning.compareAndSet(false, true))
                LogUtils.getLogger().warn("Could not link the Sable {} bridge", capability.name(), e);
            return null;
        }
    }

    private static Class<?> sable(String name) throws ClassNotFoundException {
        return Class.forName(SABLE + name, false, SableBridge.class.getClassLoader());
    }

    private static MethodHandle containerGetter(Class<?> owner, Class<?> result, Class<?> level, Class<?> parameter)
            throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findStatic(owner, "getContainer", MethodType.methodType(result, level))
                .asType(MethodType.methodType(Object.class, parameter));
    }

    private static MethodHandle method(Class<?> owner, String name, Class<?> result, Class<?>... parameters)
            throws ReflectiveOperationException {
        var handle = MethodHandles.publicLookup().findVirtual(owner, name, MethodType.methodType(result, parameters));
        var signature = handle.type().changeParameterType(0, Object.class);
        if (result.getName().startsWith(SABLE)) signature = signature.changeReturnType(Object.class);
        for (int i = 0; i < parameters.length; i++)
            if (parameters[i].getName().startsWith(SABLE)) signature = signature.changeParameterType(i + 1, Object.class);
        return handle.asType(signature);
    }

    private static MethodHandle optional(String type, String name, Class<?> expectedReturn) {
        try { return optional(sable(type), name, expectedReturn); }
        catch (ClassNotFoundException | LinkageError e) { return null; }
    }

    static MethodHandle optional(Class<?> type, String name, Class<?> expectedReturn) {
        try {
            var method = type.getMethod(name);
            if (!expectedReturn.isAssignableFrom(method.getReturnType())) return null;
            return MethodHandles.publicLookup().unreflect(method).asType(MethodType.methodType(expectedReturn, Object.class));
        } catch (ReflectiveOperationException | LinkageError | SecurityException e) { return null; }
    }

    private static class Common {
        final Class<?> container = sable("api.sublevel.SubLevelContainer");
        final Class<?> subLevel = sable("sublevel.SubLevel"), plot = sable("sublevel.plot.LevelPlot");
        final Class<?> box = sable("companion.math.BoundingBox3ic");
        final MethodHandle id = method(subLevel, "getUniqueId", UUID.class), removed = method(subLevel, "isRemoved", boolean.class);
        final MethodHandle getPlot = method(subLevel, "getPlot", plot), plotBounds = method(plot, "getBoundingBox", box);
        final MethodHandle minX = method(box, "minX", int.class), minY = method(box, "minY", int.class), minZ = method(box, "minZ", int.class);
        final MethodHandle maxX = method(box, "maxX", int.class), maxY = method(box, "maxY", int.class), maxZ = method(box, "maxZ", int.class);
        Common() throws ReflectiveOperationException {}
        ClientSableView.Bounds bounds(Object plot) throws Throwable {
            if (plot == null) return EMPTY_BOUNDS;
            Object bounds = (Object) plotBounds.invokeExact(plot);
            if (bounds == null) return EMPTY_BOUNDS;
            return new ClientSableView.Bounds((int) minX.invokeExact(bounds), (int) minY.invokeExact(bounds), (int) minZ.invokeExact(bounds),
                    (int) maxX.invokeExact(bounds), (int) maxY.invokeExact(bounds), (int) maxZ.invokeExact(bounds));
        }
    }

    public static final class Server extends Common {
        private final Class<?> observer = sable("api.sublevel.SubLevelObserver"), holder = sable("sublevel.plot.PlotChunkHolder");
        private final Class<?> pose = sable("companion.math.Pose3dc"), worldBox = sable("companion.math.BoundingBox3dc");
        private final Class<?> serverPlotClass = sable("sublevel.plot.ServerLevelPlot");
        private final MethodHandle getContainer = containerGetter(container, sable("api.sublevel.ServerSubLevelContainer"), ServerLevel.class, ServerLevel.class);
        private final MethodHandle addObserver = method(container, "addObserver", void.class, observer);
        private final MethodHandle all = method(container, "getAllSubLevels", List.class);
        private final MethodHandle inBounds = method(container, "inBounds", boolean.class, int.class, int.class);
        private final MethodHandle plotAt = method(container, "getPlot", plot, int.class, int.class);
        private final MethodHandle plotSubLevel = method(plot, "getSubLevel", subLevel);
        private final MethodHandle logicalPose = method(subLevel, "logicalPose", sable("companion.math.Pose3d"));
        private final MethodHandle worldBounds = method(subLevel, "boundingBox", worldBox);
        private final MethodHandle worldMinX = method(worldBox, "minX", double.class), worldMinY = method(worldBox, "minY", double.class), worldMinZ = method(worldBox, "minZ", double.class);
        private final MethodHandle worldMaxX = method(worldBox, "maxX", double.class), worldMaxY = method(worldBox, "maxY", double.class), worldMaxZ = method(worldBox, "maxZ", double.class);
        private final MethodHandle position = method(pose, "position", Vector3dc.class), rotationPoint = method(pose, "rotationPoint", Vector3dc.class);
        private final MethodHandle orientation = method(pose, "orientation", Quaterniondc.class);
        private final MethodHandle chunks = method(plot, "getLoadedChunks", Collection.class);
        private final MethodHandle chunk = method(holder, "getChunk", LevelChunk.class);
        private final MethodHandle getContraptions = optional("sublevel.plot.ServerLevelPlot", "getContraptions", Collection.class);
        private final MethodHandle chunkMin = optional("sublevel.plot.LevelPlot", "getChunkMin", ChunkPos.class);
        private final MethodHandle chunkMax = optional("sublevel.plot.LevelPlot", "getChunkMax", ChunkPos.class);
        private Server() throws ReflectiveOperationException {}

        // Abort the enclosing source operation on a broken bridge so a partial capture is never persisted.
        private static RuntimeException failure(Throwable e) {
            Capability.SERVER.fail(e);
            return e instanceof RuntimeException runtime ? runtime : new IllegalStateException("Sable server bridge invocation failed", e);
        }

        Object container(ServerLevel level) {
            try { return (Object) getContainer.invokeExact(level); }
            catch (Throwable e) { throw failure(e); }
        }
        List<?> all(Object container) {
            try {
                var result = (List<?>) all.invokeExact(container);
                return result == null ? List.of() : result;
            } catch (Throwable e) { throw failure(e); }
        }
        UUID id(Object subLevel) {
            try { return (UUID) id.invokeExact(subLevel); }
            catch (Throwable e) { throw failure(e); }
        }
        boolean removed(Object subLevel) {
            try { return (boolean) removed.invokeExact(subLevel); }
            catch (Throwable e) { throw failure(e); }
        }
        Object plot(Object subLevel) {
            try { return (Object) getPlot.invokeExact(subLevel); }
            catch (Throwable e) { throw failure(e); }
        }
        ClientSableView.Bounds plotBounds(Object plot) {
            try { return bounds(plot); }
            catch (Throwable e) { throw failure(e); }
        }
        Collection<?> holders(Object plot) {
            try {
                var result = (Collection<?>) chunks.invokeExact(plot);
                return result == null ? List.of() : result;
            } catch (Throwable e) { throw failure(e); }
        }
        LevelChunk chunk(Object holder) {
            try { return (LevelChunk) chunk.invokeExact(holder); }
            catch (Throwable e) { throw failure(e); }
        }

        Collection<?> contraptions(Object plot) {
            if (getContraptions == null || !serverPlotClass.isInstance(plot)) return List.of();
            try {
                var result = (Collection<?>) getContraptions.invokeExact(plot);
                return result == null ? List.of() : result;
            } catch (Throwable e) { throw failure(e); }
        }
        AABB plotChunkBounds(Object plot, ClientSableView.Bounds bounds) {
            if (chunkMin == null || chunkMax == null) return null;
            try {
                ChunkPos min = (ChunkPos) chunkMin.invokeExact(plot), max = (ChunkPos) chunkMax.invokeExact(plot);
                return min == null || max == null ? null : new AABB(min.getMinBlockX(), (double) bounds.minY() - 16, min.getMinBlockZ(),
                        max.getMaxBlockX() + 1.0, (double) bounds.maxY() + 16, max.getMaxBlockZ() + 1.0);
            } catch (Throwable e) { throw failure(e); }
        }

        Object changedSubLevel(Object container, int chunkX, int chunkZ) {
            try {
                if (!(boolean) inBounds.invokeExact(container, chunkX, chunkZ)) return null;
                Object plot = (Object) plotAt.invokeExact(container, chunkX, chunkZ);
                return plot == null ? null : (Object) plotSubLevel.invokeExact(plot);
            } catch (Throwable e) { throw failure(e); }
        }

        void observe(Object container, BiConsumer<Object, Boolean> removal) {
            try { addObserver.invokeExact(container, removalObserver(observer, removal)); }
            catch (Throwable e) { throw failure(e); }
        }

        SubLevelData.Pose pose(Object subLevel, SubLevelData.Key key, long tick, int version, boolean dormant, ClientSableView.Bounds plotBounds) {
            try {
                Object pose = (Object) logicalPose.invokeExact(subLevel), world = (Object) worldBounds.invokeExact(subLevel);
                if (pose == null || world == null) return null;
                Vector3dc p = (Vector3dc) position.invokeExact(pose), r = (Vector3dc) rotationPoint.invokeExact(pose);
                Quaterniondc q = (Quaterniondc) orientation.invokeExact(pose);
                if (p == null || r == null || q == null) return null;
                double x = Math.max(Math.abs((double) worldMinX.invokeExact(world) - p.x()), Math.abs((double) worldMaxX.invokeExact(world) - p.x()));
                double y = Math.max(Math.abs((double) worldMinY.invokeExact(world) - p.y()), Math.abs((double) worldMaxY.invokeExact(world) - p.y()));
                double z = Math.max(Math.abs((double) worldMinZ.invokeExact(world) - p.z()), Math.abs((double) worldMaxZ.invokeExact(world) - p.z()));
                double px = Math.max(Math.abs(plotBounds.minX() - r.x()), Math.abs(plotBounds.maxX() + 1.0 - r.x()));
                double py = Math.max(Math.abs(plotBounds.minY() - r.y()), Math.abs(plotBounds.maxY() + 1.0 - r.y()));
                double pz = Math.max(Math.abs(plotBounds.minZ() - r.z()), Math.abs(plotBounds.maxZ() + 1.0 - r.z()));
                // Plot bounds remain conservative while Sable is still refreshing the world AABB.
                double radius = Math.max(Math.sqrt(px*px + py*py + pz*pz), Math.sqrt(x*x + y*y + z*z));
                return new SubLevelData.Pose(key, tick, p.x(), p.y(), p.z(), (float) q.x(), (float) q.y(), (float) q.z(), (float) q.w(),
                        r.x(), r.y(), r.z(), (float) Math.min(4096, radius), version, dormant);
            } catch (Throwable e) { throw failure(e); }
        }
    }

    private static final AtomicBoolean OBSERVER_WARNING = new AtomicBoolean();

    static Object removalObserver(Class<?> observer, BiConsumer<Object, Boolean> removal) {
        return Proxy.newProxyInstance(observer.getClassLoader(), new Class<?>[]{observer}, (self, method, args) -> {
            switch (method.getName()) {
                case "onSubLevelRemoved" -> {
                    if (args != null && args.length >= 2 && args[0] != null) {
                        try { removal.accept(args[0], args[1] instanceof Enum<?> reason && "UNLOADED".equals(reason.name())); }
                        catch (RuntimeException | LinkageError e) {
                            if (OBSERVER_WARNING.compareAndSet(false, true))
                                LogUtils.getLogger().warn("Sable LOD removal observer failed", e);
                        }
                    }
                }
                case "equals" -> { return self == args[0]; }
                case "hashCode" -> { return System.identityHashCode(self); }
                case "toString" -> { return "Voxy Distant Sable observer"; }
            }
            var result = method.getReturnType();
            return result.isPrimitive() && result != void.class ? Array.get(Array.newInstance(result, 1), 0) : null;
        });
    }

    static final class Client extends Common {
        private final Class<?> clientLevel = Class.forName("net.minecraft.client.multiplayer.ClientLevel", false, SableBridge.class.getClassLoader());
        private final Class<?> client = sable("sublevel.ClientSubLevel"), renderData = sable("sublevel.render.SubLevelRenderData");
        private final MethodHandle getContainer = containerGetter(container, sable("api.sublevel.ClientSubLevelContainer"), clientLevel, Object.class);
        private final MethodHandle getSubLevel = method(container, "getSubLevel", subLevel, UUID.class);
        private final MethodHandle finalized = method(client, "isFinalized", boolean.class);
        private final MethodHandle getRenderData = method(client, "getRenderData", renderData);
        private final MethodHandle compiled = method(renderData, "isSectionCompiled", boolean.class, int.class, int.class, int.class);
        private final MethodHandle renderSubLevel = method(renderData, "getSubLevel", client);
        private final Class<?> pose = sable("companion.math.Pose3dc");
        private final MethodHandle renderPose = method(client, "renderPose", pose);
        private final MethodHandle position = method(pose, "position", Vector3dc.class);
        private final MethodHandle rotationPoint = method(pose, "rotationPoint", Vector3dc.class);
        private final MethodHandle orientation = method(pose, "orientation", Quaterniondc.class);
        private Client() throws ReflectiveOperationException {}

        private ClientSableView.Tracked tracked(Object container, UUID id) {
            if (clientFailed()) return null;
            try {
                Object subLevel = (Object) getSubLevel.invokeExact(container, id);
                if (subLevel == null) return null;
                Object data = (Object) getRenderData.invokeExact(subLevel);
                return new ClientSableView.Tracked() {
                    public boolean removed() { return flag(Client.this.removed); }
                    public boolean finalized() { return flag(Client.this.finalized); }
                    private boolean flag(MethodHandle handle) {
                        try { return !clientFailed() && (boolean) handle.invokeExact(subLevel); }
                        catch (Throwable e) { Capability.CLIENT.fail(e); return false; }
                    }
                    public boolean hasRenderData() { return !clientFailed() && data != null; }
                    public ClientSableView.Bounds bounds() {
                        try { return clientFailed() ? EMPTY_BOUNDS : Client.this.bounds((Object) getPlot.invokeExact(subLevel)); }
                        catch (Throwable e) { Capability.CLIENT.fail(e); return EMPTY_BOUNDS; }
                    }
                    public boolean compiled(int x, int y, int z) {
                        try { return !clientFailed() && data != null && (boolean) compiled.invokeExact(data, x, y, z); }
                        catch (Throwable e) { Capability.CLIENT.fail(e); return false; }
                    }
                    public boolean canSuppressStaticLayers() {
                        String type = data.getClass().getName();
                        return type.equals(SABLE + "sublevel.render.vanilla.VanillaSingleSubLevelRenderData")
                                || type.equals(SABLE + "sublevel.render.vanilla.VanillaChunkedSubLevelRenderData");
                    }
                    public AABB renderBounds() {
                        try {
                            var box = bounds();
                            if (!box.nonempty()) return null;
                            Object rendered = (Object) renderPose.invokeExact(subLevel);
                            var center = (Vector3dc) position.invokeExact(rendered);
                            var pivot = (Vector3dc) rotationPoint.invokeExact(rendered);
                            var rotation = (Quaterniondc) orientation.invokeExact(rendered);
                            // Include a section of padding for static models extending beyond their host blocks.
                            var min = new Vector3d(Double.POSITIVE_INFINITY);
                            var max = new Vector3d(Double.NEGATIVE_INFINITY);
                            var corner = new Vector3d();
                            for (int i = 0; i < 8; i++) {
                                corner.set((i & 1) == 0 ? box.minX() - 16.0 : box.maxX() + 17.0,
                                        (i & 2) == 0 ? box.minY() - 16.0 : box.maxY() + 17.0,
                                        (i & 4) == 0 ? box.minZ() - 16.0 : box.maxZ() + 17.0).sub(pivot);
                                rotation.transform(corner).add(center);
                                min.min(corner); max.max(corner);
                            }
                            return new AABB(min.x, min.y, min.z, max.x, max.y, max.z);
                        } catch (Throwable e) { Capability.CLIENT.fail(e); return null; }
                    }
                };
            } catch (Throwable e) {
                Capability.CLIENT.fail(e);
                return null;
            }
        }
    }
}
