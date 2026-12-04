package dev.voxydistant.client.objects;

import com.mojang.logging.LogUtils;
import com.mojang.authlib.GameProfile;
import dev.voxydistant.client.objects.ArmorModelExtractor.Geometry;
import dev.voxydistant.client.objects.ArmorModelExtractor.Rejected;
import dev.voxydistant.client.objects.PlayerMeshes.Part;
import dev.voxydistant.compat.mixin.CompositeRenderTypeAccessor;
import dev.voxydistant.compat.mixin.ModelPartAccessor;
import dev.voxydistant.compat.mixin.RenderTypeStateAccessor;
import dev.voxydistant.objects.PlayerArmor.Piece;
import dev.voxydistant.objects.PlayerArmor.Slot;
import me.cortex.voxy.client.core.rendering.objects.ObjectMesh;
import net.minecraft.client.Minecraft;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.geom.PartPose;
import net.minecraft.client.player.RemotePlayer;
import net.minecraft.client.renderer.RenderStateShard;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
//? if >=1.21.1 {
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.DyedItemColor;
import net.neoforged.neoforge.client.ClientHooks;
import net.neoforged.neoforge.client.extensions.common.IClientItemExtensions;
//?} else {
/*import net.minecraft.world.item.DyeableLeatherItem;
import net.minecraftforge.client.ForgeHooksClient;
*///?}
import org.joml.Vector4f;
import org.lwjgl.system.MemoryUtil;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Supplier;

/** Render-thread armor appearances and shared, independently bounded geometry. */
final class ArmorModels implements AutoCloseable {
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final int MAX_LAYERS = 4;
    private static final int MAX_APPEARANCES = 256;
    private static final int MAX_WARNINGS = 256;
    private static final int MAX_CUSTOM_MODELS = 64;
    private static final int MAX_CUSTOM_GPU_BYTES = 16 * 1024 * 1024;
    private static final Part[] PARTS = Part.values();
    private static final GameProfile DUMMY_PROFILE = new GameProfile(
            UUID.fromString("4196b991-cbb0-4372-9b9d-98c4de0de1e0"), "VoxyArmorProbe");

    record Layer(int layerIndex, ResourceLocation texture, Vector4f tint) {}
    record Appearance(List<Layer> layers, ObjectMesh mesh, ShapeKey shape) {
        float radius() { return shape == null ? 0f : shape.geometry.radius(); }
    }

    private record Key(Slot slot, Piece piece) {}
    private record Warning(Slot slot, ResourceLocation item, String reason) {}
    private static final Appearance UNAVAILABLE = new Appearance(List.of(), null, null);
    private final LinkedHashMap<Key, Appearance> appearances = new LinkedHashMap<>(16, .75f, true);
    private final HashSet<Warning> warnings = new HashSet<>();
    private final MeshCache<ShapeKey, ObjectMesh> meshes = new MeshCache<>(MAX_CUSTOM_MODELS, MAX_CUSTOM_GPU_BYTES, ObjectMesh::free,
            key -> appearances.values().removeIf(appearance -> key.equals(appearance.shape)));
    private RemotePlayer dummy;
    private HumanoidModel<?> innerModel, outerModel;

    Appearance lookup(Slot slot, Piece piece) {
        var appearance = appearances.get(new Key(slot, piece));
        if (appearance != null && appearance.shape != null) meshes.get(appearance.shape);
        return appearance;
    }

    /** A null return means the upload must wait for retired meshes to be freed. */
    Appearance probe(Minecraft mc, Slot slot, Piece piece) {
        var key = new Key(slot, piece);
        Appearance appearance;
        try {
            appearance = resolve(mc, key);
        } catch (Rejected e) {
            warn(key, e.getMessage(), null);
            appearance = UNAVAILABLE;
        } catch (RuntimeException | LinkageError e) {
            warn(key, "armor hook or capture failed", e);
            appearance = UNAVAILABLE;
        }
        if (appearance != null) {
            appearances.put(key, appearance);
            if (appearances.size() > MAX_APPEARANCES) appearances.pollFirstEntry();
        }
        return appearance;
    }

    private Appearance resolve(Minecraft mc, Key key) {
        var slot = key.slot;
        var piece = key.piece;
        if (!(BuiltInRegistries.ITEM.get(piece.itemId()) instanceof ArmorItem armor) || armor.getEquipmentSlot() != slot.equipmentSlot)
            throw new Rejected("missing item or wrong equipment slot");
        var stack = new ItemStack(armor);
        if (piece.dyed()) {
//? if >=1.21.1 {
            stack.set(DataComponents.DYED_COLOR, new DyedItemColor(piece.rgb24(), false));
//?} else {
/*            if (armor instanceof DyeableLeatherItem dyeable) dyeable.setColor(stack, piece.rgb24());
*///?}
        }
        if (dummy == null || dummy.level() != mc.level) dummy = new RemotePlayer(mc.level, DUMMY_PROFILE);
        var context = dummy;
        var inventory = context.getInventory().armor;
        int index = slot.equipmentSlot.getIndex();
        inventory.set(index, stack);
        try {
            var original = template(mc, slot);
//? if >=1.21.1 {
            var custom = ClientHooks.getArmorModel(context, stack, slot.equipmentSlot, original);
//?} else {
/*            var custom = ForgeHooksClient.getArmorModel(context, stack, slot.equipmentSlot, original);
*///?}
            boolean standard = custom == null || custom == original;
            var humanoid = standard ? null : ArmorModelExtractor.requireHumanoid(custom);
            var layers = layers(mc, context, key, armor, stack);
            if (layers.isEmpty()) throw new Rejected("no usable armor texture");
            if (standard) return new Appearance(layers, null, null);
            for (var layer : layers) {
                if (!isOpaque(custom.renderType(layer.texture))) throw new Rejected("unsupported armor render type");
            }
            var geometry = ArmorModelExtractor.extract(humanoid, slot, part -> (ModelPartAccessor) (Object) part);
            if (geometry == null) throw new Rejected("no usable armor geometry");
            var shape = new ShapeKey(slot, piece.itemId(), geometry);
            var allocation = meshes.retain(shape, geometry.bytes(), () -> {
                var data = MemoryUtil.memAllocFloat(geometry.vertices().length);
                try {
                    data.put(geometry.vertices()).flip();
                    return new ObjectMesh(data, PARTS.length, geometry.radius());
                } finally {
                    MemoryUtil.memFree(data);
                }
            });
            return allocation == null ? null : new Appearance(layers, allocation.mesh, allocation.key);
        } finally {
            inventory.set(index, ItemStack.EMPTY);
        }
    }

    private HumanoidModel<?> template(Minecraft mc, Slot slot) {
        boolean inner = slot == Slot.LEGS;
        var model = inner ? innerModel : outerModel;
        if (model == null) {
            model = new HumanoidModel<>(mc.getEntityModels().bakeLayer(inner ? ModelLayers.PLAYER_INNER_ARMOR : ModelLayers.PLAYER_OUTER_ARMOR));
            if (inner) innerModel = model;
            else outerModel = model;
        }
        model.young = model.riding = model.crouching = false;
        model.attackTime = 0;
        model.rightArmPose = model.leftArmPose = HumanoidModel.ArmPose.EMPTY;
        for (var part : PARTS) reset(ArmorModelExtractor.root(model, part), part, ArmorMeshes.visible(slot, part));
        reset(model.hat, Part.HEAD, slot == Slot.HEAD);
        return model;
    }

    private static void reset(ModelPart part, Part pivot, boolean visible) {
        part.loadPose(PartPose.offset(pivot.pivotX, pivot.pivotY(false), 0));
        part.visible = visible;
        part.skipDraw = false;
    }

    private List<Layer> layers(Minecraft mc, RemotePlayer context, Key key, ArmorItem armor, ItemStack stack) {
        var result = new ArrayList<Layer>(MAX_LAYERS);
        var slot = key.slot;
        boolean inner = slot == Slot.LEGS;
//? if >=1.21.1 {
        var declared = armor.getMaterial().value().layers();
        var extensions = IClientItemExtensions.of(stack);
        int defaultDye = extensions.getDefaultDyeColor(stack);
        if (declared.size() > MAX_LAYERS) warn(key, "only the first four armor layers are supported", null);
        for (int i = 0; i < Math.min(declared.size(), MAX_LAYERS); i++) {
            var layer = declared.get(i);
            int argb = extensions.getArmorLayerTintColor(stack, context, layer, i, defaultDye);
            int alpha = argb >>> 24;
            if (argb == 0 || alpha != 0 && alpha <= 25) continue;
            var texture = ClientHooks.getArmorTexture(context, stack, layer, inner, slot.equipmentSlot);
            addLayer(mc, result, i, texture, argb);
        }
//?} else {
/*        String name = armor.getMaterial().getName();
        int separator = name.indexOf(':');
        String namespace = separator == -1 ? "minecraft" : name.substring(0, separator);
        String path = name.substring(separator + 1);
        String base = namespace + ":textures/models/armor/" + path + "_layer_" + (inner ? 2 : 1);
        int color = armor instanceof DyeableLeatherItem dyeable ? dyeable.getColor(stack) : 0xFFFFFF;
        addLayer(mc, result, 0, ResourceLocation.tryParse(ForgeHooksClient.getArmorTexture(context, stack,
                base + ".png", slot.equipmentSlot, null)), color);
        if (armor instanceof DyeableLeatherItem)
            addLayer(mc, result, 1, ResourceLocation.tryParse(ForgeHooksClient.getArmorTexture(context, stack,
                    base + "_overlay.png", slot.equipmentSlot, "overlay")), 0xFFFFFF);
*///?}
        return List.copyOf(result);
    }

    private static void addLayer(Minecraft mc, List<Layer> layers, int index, ResourceLocation texture, int color) {
        if (texture != null && (mc.getTextureManager().getTexture(texture, null) != null
                || mc.getResourceManager().getResource(texture).isPresent())) {
            layers.add(new Layer(index, texture, new Vector4f((color >> 16 & 255) / 255f,
                    (color >> 8 & 255) / 255f, (color & 255) / 255f, 1f)));
        }
    }

    static boolean isOpaque(RenderType type) {
        return type instanceof CompositeRenderTypeAccessor access
                && hasNoBlend(((RenderTypeStateAccessor) (Object) access.voxyDistant$state()).voxyDistant$transparencyState());
    }

    static boolean hasNoBlend(RenderStateShard.TransparencyStateShard state) { return state == ArmorState.NO_BLEND; }

    abstract static class ArmorState extends RenderStateShard {
        static final TransparencyStateShard NO_BLEND = NO_TRANSPARENCY;
        private ArmorState() { super("voxy_distant", () -> {}, () -> {}); }
    }

    private void warn(Key key, String reason, Throwable error) {
        if (warnings.size() < MAX_WARNINGS && warnings.add(new Warning(key.slot, key.piece.itemId(), reason)))
            LOG.warn("Distant armor {} {}: {}", key.slot, key.piece.itemId(), reason, error);
    }

    void submitted() { meshes.submitted(); }

    @Override public void close() {
        appearances.clear();
        meshes.close();
        warnings.clear();
        dummy = null;
        innerModel = outerModel = null;
    }

    /** Hooks can vary by dye: share a GPU mesh only after validating this variant and matching its geometry. */
    static final class ShapeKey {
        private final Slot slot;
        private final ResourceLocation item;
        private final Geometry geometry;
        private final int hash;

        ShapeKey(Slot slot, ResourceLocation item, Geometry geometry) {
            this.slot = slot;
            this.item = item;
            this.geometry = geometry;
            hash = 31 * (31 * slot.hashCode() + item.hashCode()) + Arrays.hashCode(geometry.vertices());
        }

        @Override public int hashCode() { return hash; }
        @Override public boolean equals(Object other) {
            return this == other || other instanceof ShapeKey key && hash == key.hash && slot == key.slot
                    && item.equals(key.item) && Arrays.equals(geometry.vertices(), key.geometry.vertices());
        }
    }

    /** Tracks active and retired allocation bytes; eviction during collection never frees a mesh. */
    static final class MeshCache<K, M> implements AutoCloseable {
        record Allocation<K, M>(K key, M mesh, int bytes) {}
        private final LinkedHashMap<K, Allocation<K, M>> active = new LinkedHashMap<>(16, .75f, true);
        private List<Allocation<K, M>> retiring = new ArrayList<>(), previous = new ArrayList<>();
        private final Consumer<M> free;
        private final Consumer<K> invalidate;
        private final int maxCount, maxBytes;
        private int activeBytes, allocatedBytes;

        MeshCache(int maxCount, int maxBytes, Consumer<M> free, Consumer<K> invalidate) {
            this.maxCount = maxCount;
            this.maxBytes = maxBytes;
            this.free = free;
            this.invalidate = invalidate;
        }

        M get(K key) {
            var allocation = active.get(key);
            return allocation == null ? null : allocation.mesh;
        }

        Allocation<K, M> retain(K key, int bytes, Supplier<M> create) {
            var existing = active.get(key);
            if (existing != null) return existing;
            if (bytes > maxBytes) throw new Rejected("mesh exceeds the GPU budget");
            while (active.size() >= maxCount || activeBytes + bytes > maxBytes) {
                var evicted = active.pollFirstEntry();
                var allocation = evicted.getValue();
                activeBytes -= allocation.bytes;
                retiring.add(allocation);
                invalidate.accept(evicted.getKey());
            }
            if (allocatedBytes + bytes > maxBytes) return null;
            var allocation = new Allocation<>(key, create.get(), bytes);
            active.put(key, allocation);
            activeBytes += bytes;
            allocatedBytes += bytes;
            return allocation;
        }

        /** Called only after submission has replaced the preceding instance list. */
        void submitted() {
            for (var allocation : previous) release(allocation);
            previous.clear();
            var spare = previous;
            previous = retiring;
            retiring = spare;
        }

        private void release(Allocation<K, M> allocation) {
            free.accept(allocation.mesh);
            allocatedBytes -= allocation.bytes;
        }

        /** Call after clearing draw references. */
        @Override public void close() {
            active.values().forEach(this::release);
            retiring.forEach(this::release);
            previous.forEach(this::release);
            active.clear();
            retiring.clear();
            previous.clear();
            activeBytes = 0;
        }
    }
}
