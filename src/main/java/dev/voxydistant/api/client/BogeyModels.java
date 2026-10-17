package dev.voxydistant.api.client;

import dev.voxydistant.compat.create.CreateBogeyModels;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.level.block.Block;
import net.minecraftforge.fml.ModList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/** Optional client patches register during FMLClientSetupEvent.enqueueWork, before worlds/workers start. */
public final class BogeyModels {
    public record Key(String type, String style, String size) {}
    public record Entry(Key key, Supplier<BogeyModel> factory) {}
    private static final Map<Key, Entry> MODELS = new HashMap<>();
    private static final Set<String> TOPS = new HashSet<>(Set.of("create:small_bogey", "create:large_bogey"));
    static {
        if (ModList.get().isLoaded("create")) {
            register("create:small_bogey", "create:standard", "create:small", () -> new CreateBogeyModels(false));
            register("create:large_bogey", "create:standard", "create:large", () -> new CreateBogeyModels(true));
        }
    }
    private BogeyModels() {}
    public static void register(String type, String style, String size, Supplier<BogeyModel> factory) {
        var key = new Key(type, style, size);
        if (MODELS.putIfAbsent(key, new Entry(key, java.util.Objects.requireNonNull(factory))) != null)
            throw new IllegalArgumentException("Duplicate LOD bogey: " + key);
    }
    /** Only declare a block whose static model uses BlockState alone, even when it has style NBT. */
    public static void registerStateOnlyTop(Block block) { TOPS.add(BuiltInRegistries.BLOCK.getKey(block).toString()); }
    public static boolean stateOnlyTop(Block block) { return TOPS.contains(BuiltInRegistries.BLOCK.getKey(block).toString()); }
    public static Entry find(String type, String style, String size) { return MODELS.get(new Key(type, style, size)); }
}
