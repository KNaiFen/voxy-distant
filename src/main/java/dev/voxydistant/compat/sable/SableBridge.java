package dev.voxydistant.compat.sable;

import com.mojang.logging.LogUtils;
import dev.voxydistant.objects.sable.SubLevelData;
import dev.voxydistant.platform.Platform;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.level.chunk.LevelChunk;
import org.joml.Quaterniondc;
import org.joml.Vector3dc;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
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
    private static final AtomicBoolean LINK_WARNING = new AtomicBoolean();
    public interface ChunkPredicate { boolean test(int chunkX, int chunkZ); }
    public static final ChunkPredicate NO_PLOTS = (x, z) -> false;
    // Test only: overrides coordinate checks without linking Sable.
    static volatile ChunkPredicate plotOverride;
    private SableBridge() {}

    public static boolean isPlotChunk(Level level, int chunkX, int chunkZ) {
        if (level == null) return false;
        var override = plotOverride;
        if (override != null) return override.test(chunkX, chunkZ);
        var binding = PlotBinding.INSTANCE;
        if (binding == null) return false;
        Object container = binding.container(level);
        return container != null && plotContains(binding.inBounds, container, chunkX, chunkZ);
    }

    public static boolean isPlotChunk(LevelChunk chunk) {
        return chunk != null && isPlotChunk(chunk.getLevel(), chunk.getPos().x, chunk.getPos().z);
    }

    /** Captures the container on the level thread. inBounds only reads its final grid coordinates. */
    public static ChunkPredicate plotFilter(Level level) {
        if (level == null) return NO_PLOTS;
        var override = plotOverride;
        if (override != null) return override;
        var binding = PlotBinding.INSTANCE;
        if (binding == null) return NO_PLOTS;
        Object container = binding.container(level);
        if (container == null) return NO_PLOTS;
        var inBounds = binding.inBounds;
        return (x, z) -> plotContains(inBounds, container, x, z);
    }

    public static Server server() { return server(Platform.isLoaded("sable")); }
    static Server server(boolean sableLoaded) { return sableLoaded ? ServerBinding.INSTANCE : null; }
    public static ClientSableView client(Object level) {
        if (!Platform.isLoaded("sable")) return UNTRACKED;
        var bridge = ClientBinding.INSTANCE;
        if (bridge == null) return null;
        Object container = call(bridge.getContainer, level);
        if (container == null) return UNTRACKED;
        return id -> {
            Object subLevel = call(bridge.getSubLevel, container, id);
            if (subLevel == null) return null;
            Object renderData = call(bridge.getRenderData, subLevel);
            return new ClientSableView.Tracked() {
                public boolean removed() { return call(bridge.removed, subLevel); }
                public boolean finalized() { return call(bridge.finalized, subLevel); }
                public boolean hasRenderData() { return renderData != null; }
                public ClientSableView.Bounds bounds() { return bridge.bounds(call(bridge.getPlot, subLevel)); }
                public boolean compiled(int x, int y, int z) { return call(bridge.compiled, renderData, x, y, z); }
            };
        };
    }

    public static UUID renderDataId(Object renderData) {
        if (renderData == null || !Platform.isLoaded("sable")) return null;
        var bridge = ClientBinding.INSTANCE;
        return bridge == null ? null : renderDataId(renderData, bridge.renderSubLevel, bridge.id);
    }

    static UUID renderDataId(Object renderData, MethodHandle renderSubLevel, MethodHandle id) {
        Object subLevel = call(renderSubLevel, renderData);
        return subLevel == null ? null : call(id, subLevel);
    }

    private static final class ServerBinding { private static final Server INSTANCE = load(Server::new); }
    private static final class ClientBinding { private static final Client INSTANCE = load(Client::new); }
    private record PlotBinding(MethodHandle getContainer, MethodHandle inBounds) {
        private static final PlotBinding INSTANCE = Platform.isLoaded("sable") ? load(PlotBinding::link) : null;
        private static PlotBinding link() throws ReflectiveOperationException {
            var container = sable("api.sublevel.SubLevelContainer");
            var get = MethodHandles.publicLookup().findStatic(container, "getContainer", MethodType.methodType(container, Level.class));
            return new PlotBinding(get.asType(MethodType.methodType(Object.class, Level.class)),
                    method(container, "inBounds", boolean.class, int.class, int.class)
                            .asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class)));
        }
        private Object container(Level level) {
            try { return (Object) getContainer.invokeExact(level); }
            catch (RuntimeException | Error e) { throw e; }
            catch (Throwable e) { throw new IllegalStateException("Sable plot container lookup failed", e); }
        }
    }
    private static boolean plotContains(MethodHandle inBounds, Object container, int x, int z) {
        try { return (boolean) inBounds.invokeExact(container, x, z); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable e) { throw new IllegalStateException("Sable plot bounds check failed", e); }
    }
    private interface Binding<T> { T resolve() throws ReflectiveOperationException; }
    private static <T> T load(Binding<T> binding) {
        try { return binding.resolve(); }
        catch (ReflectiveOperationException | LinkageError | SecurityException e) {
            if (LINK_WARNING.compareAndSet(false, true)) LogUtils.getLogger().warn("Voxy Distant could not link the Sable 2.0 bridge", e);
            return null;
        }
    }

    private static Class<?> sable(String name) throws ClassNotFoundException {
        return Class.forName(SABLE + name, false, SableBridge.class.getClassLoader());
    }
    private static MethodHandle method(Class<?> type, String name, Class<?> result, Class<?>... parameters) throws ReflectiveOperationException {
        return MethodHandles.publicLookup().findVirtual(type, name, MethodType.methodType(result, parameters));
    }
    private static MethodHandle optional(String type, String name) {
        try { return MethodHandles.publicLookup().unreflect(sable(type).getMethod(name)); }
        catch (ReflectiveOperationException | LinkageError | SecurityException e) { return null; }
    }
    static <T> T call(MethodHandle handle, Object a) {
        return invoke(handle, new Object[]{a});
    }
    static <T> T call(MethodHandle handle, Object a, Object b) {
        return invoke(handle, new Object[]{a, b});
    }
    static <T> T call(MethodHandle handle, Object a, Object b, Object c) {
        return invoke(handle, new Object[]{a, b, c});
    }
    static <T> T call(MethodHandle handle, Object a, Object b, Object c, Object d) {
        return invoke(handle, new Object[]{a, b, c, d});
    }
    @SuppressWarnings("unchecked")
    private static <T> T invoke(MethodHandle handle, Object[] arguments) {
        try { return (T) handle.invokeWithArguments(arguments); }
        catch (RuntimeException | Error e) { throw e; }
        catch (Throwable e) { throw new IllegalStateException("Sable bridge invocation failed", e); }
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
        ClientSableView.Bounds bounds(Object plot) {
            Object bounds = call(plotBounds, plot);
            return new ClientSableView.Bounds(call(minX, bounds), call(minY, bounds), call(minZ, bounds),
                    call(maxX, bounds), call(maxY, bounds), call(maxZ, bounds));
        }
    }

    public static final class Server extends Common {
        private final Class<?> observer = sable("api.sublevel.SubLevelObserver"), holder = sable("sublevel.plot.PlotChunkHolder");
        private final Class<?> pose = sable("companion.math.Pose3dc"), worldBox = sable("companion.math.BoundingBox3dc");
        private final MethodHandle getContainer = MethodHandles.publicLookup().findStatic(container, "getContainer",
                MethodType.methodType(sable("api.sublevel.ServerSubLevelContainer"), ServerLevel.class));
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
        private final MethodHandle getContraptions = optional("sublevel.plot.ServerLevelPlot", "getContraptions");
        private final MethodHandle chunkMin = optional("sublevel.plot.LevelPlot", "getChunkMin");
        private final MethodHandle chunkMax = optional("sublevel.plot.LevelPlot", "getChunkMax");
        private Server() throws ReflectiveOperationException {}

        public Object container(ServerLevel level) { return call(getContainer, level); }
        public List<?> all(Object container) { return call(all, container); }
        public UUID id(Object subLevel) { return call(id, subLevel); }
        public boolean removed(Object subLevel) { return call(removed, subLevel); }
        public Object plot(Object subLevel) { return call(getPlot, subLevel); }
        public ClientSableView.Bounds plotBounds(Object plot) { return bounds(plot); }
        public Collection<?> holders(Object plot) { return call(chunks, plot); }
        public LevelChunk chunk(Object holder) { return call(chunk, holder); }

        public Collection<?> contraptions(Object plot) { return getContraptions == null ? List.of() : call(getContraptions, plot); }
        public AABB plotChunkBounds(Object plot, ClientSableView.Bounds bounds) {
            if (chunkMin == null || chunkMax == null) return null;
            ChunkPos min = call(chunkMin, plot), max = call(chunkMax, plot);
            return new AABB(min.getMinBlockX(), (double) bounds.minY() - 16, min.getMinBlockZ(),
                    max.getMaxBlockX() + 1.0, (double) bounds.maxY() + 16, max.getMaxBlockZ() + 1.0);
        }

        public Object changedSubLevel(Object container, int chunkX, int chunkZ) {
            if (!SableBridge.<Boolean>call(inBounds, container, chunkX, chunkZ)) return null;
            Object plot = call(plotAt, container, chunkX, chunkZ);
            return plot == null ? null : call(plotSubLevel, plot);
        }

        public void observe(Object container, BiConsumer<Object, Boolean> removal) {
            Object proxy = Proxy.newProxyInstance(observer.getClassLoader(), new Class<?>[]{observer}, (self, method, args) -> {
                switch (method.getName()) {
                    case "onSubLevelRemoved" -> removal.accept(args[0], ((Enum<?>) args[1]).name().equals("UNLOADED"));
                    case "equals" -> { return self == args[0]; }
                    case "hashCode" -> { return System.identityHashCode(self); }
                    case "toString" -> { return "Voxy Distant Sable observer"; }
                }
                return null;
            });
            call(addObserver, container, proxy);
        }

        public SubLevelData.Pose pose(Object subLevel, SubLevelData.Key key, long tick, int version, boolean dormant, ClientSableView.Bounds plotBounds) {
            Object pose = call(logicalPose, subLevel), world = call(worldBounds, subLevel);
            Vector3dc p = call(position, pose), r = call(rotationPoint, pose);
            Quaterniondc q = call(orientation, pose);
            double x = Math.max(Math.abs(SableBridge.<Double>call(worldMinX, world) - p.x()), Math.abs(SableBridge.<Double>call(worldMaxX, world) - p.x()));
            double y = Math.max(Math.abs(SableBridge.<Double>call(worldMinY, world) - p.y()), Math.abs(SableBridge.<Double>call(worldMaxY, world) - p.y()));
            double z = Math.max(Math.abs(SableBridge.<Double>call(worldMinZ, world) - p.z()), Math.abs(SableBridge.<Double>call(worldMaxZ, world) - p.z()));
            double px = Math.max(Math.abs(plotBounds.minX() - r.x()), Math.abs(plotBounds.maxX() + 1.0 - r.x()));
            double py = Math.max(Math.abs(plotBounds.minY() - r.y()), Math.abs(plotBounds.maxY() + 1.0 - r.y()));
            double pz = Math.max(Math.abs(plotBounds.minZ() - r.z()), Math.abs(plotBounds.maxZ() + 1.0 - r.z()));
            // Plot bounds remain conservative while Sable is still refreshing the world AABB.
            double radius = Math.max(Math.sqrt(px*px + py*py + pz*pz), Math.sqrt(x*x + y*y + z*z));
            return new SubLevelData.Pose(key, tick, p.x(), p.y(), p.z(), (float) q.x(), (float) q.y(), (float) q.z(), (float) q.w(),
                    r.x(), r.y(), r.z(), (float) Math.min(4096, radius), version, dormant);
        }
    }

    private static final class Client extends Common {
        private final Class<?> clientLevel = Class.forName("net.minecraft.client.multiplayer.ClientLevel", false, SableBridge.class.getClassLoader());
        private final Class<?> client = sable("sublevel.ClientSubLevel"), renderData = sable("sublevel.render.SubLevelRenderData");
        private final MethodHandle getContainer = MethodHandles.publicLookup().findStatic(container, "getContainer",
                MethodType.methodType(sable("api.sublevel.ClientSubLevelContainer"), clientLevel));
        private final MethodHandle getSubLevel = method(container, "getSubLevel", subLevel, UUID.class);
        private final MethodHandle finalized = method(client, "isFinalized", boolean.class);
        private final MethodHandle getRenderData = method(client, "getRenderData", renderData);
        private final MethodHandle compiled = method(renderData, "isSectionCompiled", boolean.class, int.class, int.class, int.class);
        private final MethodHandle renderSubLevel = method(renderData, "getSubLevel", client);
        private Client() throws ReflectiveOperationException {}
    }
}
