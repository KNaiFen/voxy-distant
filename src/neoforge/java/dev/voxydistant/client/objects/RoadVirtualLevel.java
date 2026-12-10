package dev.voxydistant.client.objects;

import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.profiling.InactiveProfiler;
import net.minecraft.world.DifficultyInstance;
import net.minecraft.world.TickRateManager;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.alchemy.PotionBrewing;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.gameevent.GameEvent;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;
import net.neoforged.neoforge.client.model.data.ModelData;
import java.util.List;

/** One offline road column. Reads never look up chunks in the actual client world. */
final class RoadVirtualLevel extends Level {
    private final ClientLevel client;
    private final Holder<Biome> plains;
    private final Long2ObjectOpenHashMap<BlockState> states = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectOpenHashMap<BlockEntity> entities = new Long2ObjectOpenHashMap<>();

    RoadVirtualLevel(ClientLevel client) {
        super(client.getLevelData(), client.dimension(), client.registryAccess(), client.dimensionTypeRegistration(),
                () -> InactiveProfiler.INSTANCE, true, client.isDebug(), 0, 0);
        this.client = client;
        plains = registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS);
        states.defaultReturnValue(Blocks.AIR.defaultBlockState());
    }
    void put(BlockPos pos, BlockState state, BlockEntity entity, BlockState below) {
        states.put(pos.asLong(), state);
        entities.put(pos.asLong(), entity);
        if (below != null) states.putIfAbsent(pos.below().asLong(), below);
    }
    @Override public BlockState getBlockState(BlockPos pos) { return states.get(pos.asLong()); }
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return entities.get(pos.asLong()); }
    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public ModelData getModelData(BlockPos pos) {
        var entity = getBlockEntity(pos);
        return entity == null ? ModelData.EMPTY : SubLevelMeshes.safeBeModelData(entity);
    }
    @Override public boolean hasChunk(int x, int z) { return false; }
    @Override public float getShade(Direction direction, boolean shade) { return client.getShade(direction, shade); }
    @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        return client.hasChunkAt(pos) ? client.getBlockTint(pos, resolver) : resolver.getColor(plains.value(), pos.getX(), pos.getZ());
    }
    @Override public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) { return plains; }
    @Override public MinecraftServer getServer() { return null; }
    @Override public ChunkSource getChunkSource() { throw new UnsupportedOperationException("Offline road column"); }
    @Override public long nextSubTickCount() { return 0; }
    @Override public LevelTickAccess<Block> getBlockTicks() { return BlackholeTickAccess.emptyLevelList(); }
    @Override public LevelTickAccess<Fluid> getFluidTicks() { return BlackholeTickAccess.emptyLevelList(); }
    @Override public List<? extends Player> players() { return List.of(); }
    @Override public Entity getEntity(int id) { return null; }
    @Override protected LevelEntityGetter<Entity> getEntities() { throw new UnsupportedOperationException("Offline road column"); }
    @Override public Scoreboard getScoreboard() { return client.getScoreboard(); }
    @Override public RecipeManager getRecipeManager() { return client.getRecipeManager(); }
    @Override public FeatureFlagSet enabledFeatures() { return client.enabledFeatures(); }
    @Override public String gatherChunkSourceStats() { return "Vettura roads"; }
    @Override public DifficultyInstance getCurrentDifficultyAt(BlockPos pos) { return client.getCurrentDifficultyAt(pos); }
    @Override public void sendBlockUpdated(BlockPos pos, BlockState old, BlockState state, int flags) {}
    @Override public void destroyBlockProgress(int entity, BlockPos pos, int stage) {}
    @Override public void playSeededSound(Player player, double x, double y, double z, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed) {}
    @Override public void playSeededSound(Player player, Entity entity, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed) {}
    @Override public void addParticle(ParticleOptions particle, double x, double y, double z, double vx, double vy, double vz) {}
    @Override public void levelEvent(Player player, int event, BlockPos pos, int data) {}
    @Override public TickRateManager tickRateManager() { return client.tickRateManager(); }
    @Override public PotionBrewing potionBrewing() { return client.potionBrewing(); }
    @Override public MapItemSavedData getMapData(MapId id) { return null; }
    @Override public void setMapData(MapId id, MapItemSavedData data) {}
    @Override public MapId getFreeMapId() { throw new UnsupportedOperationException("Offline road column"); }
    @Override public void setDayTimeFraction(float fraction) {}
    @Override public float getDayTimeFraction() { return client.getDayTimeFraction(); }
    @Override public float getDayTimePerTick() { return client.getDayTimePerTick(); }
    @Override public void setDayTimePerTick(float step) {}
    @Override public void gameEvent(Holder<GameEvent> event, Vec3 pos, GameEvent.Context context) {}
}
