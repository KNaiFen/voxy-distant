import com.google.gson.JsonParser;
import cpw.mods.jarhandling.SecureJar;
import net.neoforged.fml.loading.FMLLoader;
import net.neoforged.fml.loading.LoadingModList;
import net.neoforged.fml.loading.moddiscovery.ModFile;
import net.neoforged.fml.loading.moddiscovery.ModFileParser;
import net.neoforged.neoforgespi.locating.IModFile;
import net.neoforged.neoforgespi.locating.ModFileDiscoveryAttributes;
import dev.voxydistant.compat.mixin.CreateMixinPlugin;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.*;
import java.nio.file.*;
import java.util.*;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import org.spongepowered.asm.launch.MixinBootstrap;
import org.spongepowered.asm.launch.platform.container.*;
import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.transformer.*;
import org.spongepowered.asm.service.*;

/** Transform actual dependency classes without launching Minecraft. */
public final class NeoForgeMixinCheck {
    static final class Properties implements IGlobalPropertyService {
        record Key(String name) implements IPropertyKey {}
        final Map<IPropertyKey, Object> values = new HashMap<>();
        public IPropertyKey resolveKey(String name) { return new Key(name); }
        public <T> T getProperty(IPropertyKey key) { return (T) values.get(key); }
        public void setProperty(IPropertyKey key, Object value) { values.put(key, value); }
        public <T> T getProperty(IPropertyKey key, T fallback) { return (T) values.getOrDefault(key, fallback); }
        public String getPropertyString(IPropertyKey key, String fallback) { return String.valueOf(values.getOrDefault(key, fallback)); }
    }
    static class Service extends MixinServiceAbstract implements IClassProvider, IClassBytecodeProvider, IClassTracker, ITransformerProvider {
        final ClassLoader resources = NeoForgeMixinCheck.class.getClassLoader();
        public String getName() { return "Voxy Distant offline mixin validation"; }
        public boolean isValid() { return true; }
        public MixinEnvironment.Phase getInitialPhase() { return MixinEnvironment.Phase.DEFAULT; }
        public IClassProvider getClassProvider() { return this; }
        public IClassBytecodeProvider getBytecodeProvider() { return this; }
        public ITransformerProvider getTransformerProvider() { return this; }
        public IClassTracker getClassTracker() { return this; }
        public IMixinAuditTrail getAuditTrail() { return null; }
        public Collection<String> getPlatformAgents() { return List.of(); }
        public IContainerHandle getPrimaryContainer() { return new ContainerHandleVirtual("offline"); }
        public InputStream getResourceAsStream(String name) { return resources.getResourceAsStream(name); }
        public URL[] getClassPath() { return new URL[0]; }
        public Class<?> findClass(String name) throws ClassNotFoundException { return findClass(name, false); }
        public Class<?> findClass(String name, boolean init) throws ClassNotFoundException { return Class.forName(name, init, resources); }
        public Class<?> findAgentClass(String name, boolean init) throws ClassNotFoundException { return findClass(name, init); }
        public ClassNode getClassNode(String name) throws ClassNotFoundException, IOException { return getClassNode(name, false, 0); }
        public ClassNode getClassNode(String name, boolean transformers) throws ClassNotFoundException, IOException { return getClassNode(name, transformers, 0); }
        public ClassNode getClassNode(String name, boolean transformers, int flags) throws ClassNotFoundException, IOException {
            try (InputStream in = getResourceAsStream(name.replace('.', '/') + ".class")) {
                if (in == null) throw new ClassNotFoundException(name);
                var node = new ClassNode(); new ClassReader(in).accept(node, flags);
                return node;
            }
        }
        public Collection<ITransformer> getTransformers() { return List.of(); }
        public Collection<ITransformer> getDelegatedTransformers() { return List.of(); }
        public void addTransformerExclusion(String name) {}
        public void registerInvalidClass(String name) {}
        public boolean isClassLoaded(String name) { return false; }
        public String getClassRestrictions(String name) { return ""; }
    }
    static void installService(Service service) throws Exception {
        Method getInstance = MixinService.class.getDeclaredMethod("getInstance"); getInstance.setAccessible(true);
        Object instance = getInstance.invoke(null);
        for (var entry : Map.of("service", service, "propertyService", new Properties()).entrySet()) {
            Field f = MixinService.class.getDeclaredField(entry.getKey()); f.setAccessible(true); f.set(instance, entry.getValue());
        }
    }

    public static void main(String[] args) throws Exception {
        // Use the real mod metadata for the packaged Mixin plugin's loader queries.
        if (args.length < 1 || args.length > 2) throw new IllegalArgumentException("Expected Create JAR and optional Sable JAR");
        var mods = new ArrayList<ModFile>();
        for (String path : args)
            mods.add(new ModFile(SecureJar.from(Path.of(path)), ModFileParser::modsTomlParser,
                    IModFile.Type.MOD, ModFileDiscoveryAttributes.DEFAULT));
        var modList = LoadingModList.of(List.of(), mods, List.of(), List.of(), Map.of());
        var loading = FMLLoader.class.getDeclaredField("loadingModList");
        loading.setAccessible(true);
        loading.set(null, modList);

        var service = new Service();
        installService(service);
        MixinBootstrap.init();
        MixinEnvironment.init(MixinEnvironment.Phase.DEFAULT);
        var env = MixinEnvironment.getDefaultEnvironment().setSide(MixinEnvironment.Side.CLIENT);
        String config = "voxy_distant.mixins.json";
        Mixins.addConfiguration(config);
        var targets = new TreeMap<String, Set<String>>();
        var selected = new TreeSet<String>();
        var skipped = new TreeSet<String>();
        var plugin = new CreateMixinPlugin();
        try (var in = new InputStreamReader(Objects.requireNonNull(service.getResourceAsStream(config)), StandardCharsets.UTF_8)) {
            var json = JsonParser.parseReader(in).getAsJsonObject();
            String prefix = json.get("package").getAsString() + ".";
            for (String group : List.of("mixins", "client", "server")) {
                if (!json.has(group)) continue;
                for (var member : json.getAsJsonArray(group)) {
                    String shortName = member.getAsString(), name = prefix + shortName;
                    if (!plugin.shouldApplyMixin("", name)) { skipped.add(shortName); continue; }
                    selected.add(shortName);
                    var annotation = service.getClassNode(name).invisibleAnnotations.stream()
                            .filter(a -> a.desc.equals("Lorg/spongepowered/asm/mixin/Mixin;")).findFirst().orElseThrow();
                    for (int i = 0; i < annotation.values.size(); i += 2) {
                        String key = (String) annotation.values.get(i);
                        if (!key.equals("value") && !key.equals("targets")) continue;
                        for (Object target : (List<?>) annotation.values.get(i + 1)) {
                            String targetName = target instanceof Type type ? type.getClassName() : target.toString().replace('/', '.');
                            targets.computeIfAbsent(targetName, unused -> new TreeSet<>()).add(name);
                        }
                    }
                }
            }
        }
        var expectedSkipped = args.length == 2 ? Set.of("create.ThreadedTrainsMixin")
                : Set.of("create.ThreadedTrainsMixin", "sable.SableChunkedRenderMixin", "sable.SableSingleRenderMixin");
        if (!skipped.equals(expectedSkipped)) throw new AssertionError("Unexpected exclusions: " + skipped);
        var constructor = Class.forName("org.spongepowered.asm.mixin.transformer.MixinTransformer$Factory").getDeclaredConstructor();
        constructor.setAccessible(true);
        var transformer = ((IMixinTransformerFactory) constructor.newInstance()).createTransformer();
        com.llamalad7.mixinextras.MixinExtrasBootstrap.init();

        Set<String> applied = new TreeSet<>();
        for (var entry : targets.entrySet()) {
            var name = entry.getKey();
            byte[] original;
            try (var in = Objects.requireNonNull(service.getResourceAsStream(name.replace('.', '/') + ".class"), name)) {
                original = in.readAllBytes();
            }
            var node = new ClassNode();
            new ClassReader(transformer.transformClassBytes(name, name, original)).accept(node, 0);
            var actual = new TreeSet<String>();
            for (var method : node.methods) {
                if (method.visibleAnnotations == null) continue;
                for (var annotation : method.visibleAnnotations)
                    if (annotation.desc.equals("Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;"))
                        actual.add((String) annotation.values.get(annotation.values.indexOf("mixin") + 1));
            }
            if (!actual.containsAll(entry.getValue())) {
                var missing = new TreeSet<>(entry.getValue());
                missing.removeAll(actual);
                throw new AssertionError(name + " did not apply " + missing);
            }
            if (name.equals("dev.ryanhcode.sable.sublevel.render.vanilla.VanillaChunkedSubLevelRenderData"))
                checkSableGate(node, "renderChunkedSubLevel");
            if (name.equals("dev.ryanhcode.sable.sublevel.render.vanilla.VanillaSingleSubLevelRenderData"))
                checkSableGate(node, "renderSingleBlock");
            applied.addAll(entry.getValue());
            System.out.println("APPLIED " + name + " " + entry.getValue());
        }
        if (applied.size() != selected.size() || applied.size() + skipped.size() != 29)
            throw new AssertionError("Unexpected application count: " + applied);
        System.out.println("NEOFORGE_MIXIN_PASS Mixin " + env.getVersion() + " mixins=" + applied.size() + " targets=" + targets.size()
                + " skipped=" + skipped);
    }

    private static void checkSableGate(ClassNode node, String name) {
        var gateHandlers = new HashSet<String>();
        for (var handler : node.methods)
            for (var instruction : handler.instructions)
                if (instruction instanceof MethodInsnNode call
                        && call.owner.equals("dev/voxydistant/client/objects/SubLevelClient")
                        && call.name.equals("isVanillaRenderDataSuppressed")
                        && call.desc.equals("(Ljava/lang/Object;Lnet/minecraft/client/renderer/RenderType;)Z"))
                    gateHandlers.add(handler.name + handler.desc);
        for (var method : node.methods)
            if (method.name.equals(name))
                for (var instruction : method.instructions)
                    if (instruction instanceof MethodInsnNode call && call.owner.equals(node.name)
                            && gateHandlers.contains(call.name + call.desc)) return;
        throw new AssertionError(node.name + "." + name + " did not call the injected layer gate");
    }
}
