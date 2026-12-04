package dev.voxydistant.client.objects;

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
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.flag.FeatureFlagSet;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.ColorResolver;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.biome.Biomes;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ChunkSource;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.chunk.EmptyLevelChunk;
import net.minecraft.world.level.entity.EntityLookup;
import net.minecraft.world.level.entity.EntitySectionStorage;
import net.minecraft.world.level.entity.LevelEntityGetter;
import net.minecraft.world.level.entity.LevelEntityGetterAdapter;
import net.minecraft.world.level.entity.Visibility;
import net.minecraft.world.level.lighting.LevelLightEngine;
import net.minecraft.world.level.material.Fluid;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;
import net.minecraft.world.scores.Scoreboard;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;

import java.lang.ref.WeakReference;
import java.util.List;
import java.util.function.BooleanSupplier;

// Intentionally a vanilla Level: Flywheel falls back to the BlockEntityRenderer's buffers.
final class VirtualShapeLevel extends Level {
    private static VirtualShapeLevel cached;
    private final WeakReference<ClientLevel> client;
    private final Holder<Biome> plains;
    private final LevelEntityGetter<Entity> entities = new LevelEntityGetterAdapter<>(new EntityLookup<>(),
            new EntitySectionStorage<>(Entity.class, key -> Visibility.HIDDEN));
    private final Scoreboard scoreboard = new Scoreboard();
    private final ChunkSource chunks = new ChunkSource() {
        private final LevelLightEngine engine = new LevelLightEngine(this, false, false) {
            @Override public int getRawBrightness(BlockPos pos, int darkness) {
                return Math.max(getBrightness(LightLayer.BLOCK, pos), getBrightness(LightLayer.SKY, pos) - darkness);
            }
        };
        @Override public ChunkAccess getChunk(int x, int z, ChunkStatus status, boolean load) {
            return load ? new EmptyLevelChunk(VirtualShapeLevel.this, new ChunkPos(x, z), plains) : null;
        }
        @Override public void tick(BooleanSupplier time, boolean tickChunks) {}
        @Override public String gatherStats() { return "Sable shape"; }
        @Override public int getLoadedChunksCount() { return 0; }
        @Override public LevelLightEngine getLightEngine() { return engine; }
        @Override public VirtualShapeLevel getLevel() { return VirtualShapeLevel.this; }
    };
    private SubLevelMeshes.ShapeView view;
    private SubLevelLighting lighting;

    private VirtualShapeLevel(ClientLevel level) {
        super(level.getLevelData(), level.dimension(), level.registryAccess(), level.dimensionTypeRegistration(),
                () -> InactiveProfiler.INSTANCE, true, level.isDebug(), 0, 0);
        client = new WeakReference<>(level);
        plains = registryAccess().registryOrThrow(Registries.BIOME).getHolderOrThrow(Biomes.PLAINS);
    }

    static VirtualShapeLevel of(ClientLevel level) {
        if (cached == null || cached.client.get() != level) cached = new VirtualShapeLevel(level);
        return cached;
    }
    static void clearCache() { cached = null; }
    void attach(SubLevelMeshes.ShapeView view, SubLevelLighting lighting) { this.view = view; this.lighting = lighting; }
    void detach() { view = null; lighting = null; }
    @Override public BlockState getBlockState(BlockPos pos) { return view == null ? net.minecraft.world.level.block.Blocks.AIR.defaultBlockState() : view.getBlockState(pos); }
    @Override public FluidState getFluidState(BlockPos pos) { return getBlockState(pos).getFluidState(); }
    @Override public BlockEntity getBlockEntity(BlockPos pos) { return view == null ? null : view.getBlockEntity(pos); }
    @Override public int getBrightness(LightLayer layer, BlockPos pos) { return view == null || lighting == null ? 0 : lighting.brightness(layer, view.parentPos(pos)); }
    @Override public int getMinBuildHeight() { return -2048; }
    @Override public int getHeight() { return 4096; }
    @Override public float getShade(Direction side, boolean shade) {
        if (!shade) return 1;
        return switch (side) { case DOWN -> .5f; case UP -> 1; case NORTH, SOUTH -> .8f; case WEST, EAST -> .6f; };
    }
    @Override public int getBlockTint(BlockPos pos, ColorResolver resolver) {
        ClientLevel level = client.get();
        var parent = view == null ? pos : view.parentPos(pos);
        return level == null ? resolver.getColor(plains.value(), parent.getX(), parent.getZ()) : level.getBlockTint(parent, resolver);
    }
    @Override public Holder<Biome> getUncachedNoiseBiome(int x, int y, int z) { return plains; }
    @Override public MinecraftServer getServer() { return null; }
    @Override public ChunkSource getChunkSource() { return chunks; }
    @Override public boolean hasChunk(int x, int z) { return true; }
    @Override public boolean isLoaded(BlockPos pos) { return true; }
    @Override public long nextSubTickCount() { return 0; }
    @Override public LevelTickAccess<Block> getBlockTicks() { return BlackholeTickAccess.emptyLevelList(); }
    @Override public LevelTickAccess<Fluid> getFluidTicks() { return BlackholeTickAccess.emptyLevelList(); }
    @Override public List<? extends Player> players() { return List.of(); }
    @Override public Entity getEntity(int id) { return null; }
    @Override protected LevelEntityGetter<Entity> getEntities() { return entities; }
    @Override public Scoreboard getScoreboard() { return scoreboard; }
    @Override public RecipeManager getRecipeManager() { return client.get().getRecipeManager(); }
    @Override public FeatureFlagSet enabledFeatures() { return client.get().enabledFeatures(); }
    @Override public String gatherChunkSourceStats() { return chunks.gatherStats(); }
    @Override public DifficultyInstance getCurrentDifficultyAt(BlockPos pos) { return new DifficultyInstance(getDifficulty(), 0, 0, 0); }
    @Override public boolean setBlock(BlockPos pos, BlockState state, int flags, int recursion) { return false; }
    @Override public void setBlockEntity(BlockEntity be) {}
    @Override public void removeBlockEntity(BlockPos pos) {}
    @Override public void blockEntityChanged(BlockPos pos) {}
    @Override public void sendBlockUpdated(BlockPos pos, BlockState old, BlockState state, int flags) {}
    @Override public void destroyBlockProgress(int entity, BlockPos pos, int stage) {}
    @Override public void playSeededSound(Player player, double x, double y, double z, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed) {}
    @Override public void playSeededSound(Player player, Entity entity, Holder<SoundEvent> sound, SoundSource source, float volume, float pitch, long seed) {}
    @Override public void addParticle(ParticleOptions particle, double x, double y, double z, double vx, double vy, double vz) {}
    @Override public void levelEvent(Player player, int event, BlockPos pos, int data) {}
    //? if >=1.21.1 {
    private final net.neoforged.neoforge.common.world.AuxiliaryLightManager auxLight = new net.neoforged.neoforge.common.world.AuxiliaryLightManager() {
        @Override public int getLightAt(BlockPos pos) { return view == null ? 0 : view.getEmission(pos); }
        @Override public void setLightAt(BlockPos pos, int light) {}
    };
    @Override public net.neoforged.neoforge.common.world.AuxiliaryLightManager getAuxLightManager(ChunkPos pos) { return auxLight; }
    @Override public net.neoforged.neoforge.client.model.data.ModelData getModelData(BlockPos pos) {
        var entity = getBlockEntity(pos);
        return entity == null ? dev.voxydistant.platform.ModelDataAccess.EMPTY : SubLevelMeshes.safeBeModelData(entity);
    }
    @Override public net.minecraft.world.TickRateManager tickRateManager() { return client.get().tickRateManager(); }
    @Override public net.minecraft.world.item.alchemy.PotionBrewing potionBrewing() { return client.get().potionBrewing(); }
    @Override public MapItemSavedData getMapData(net.minecraft.world.level.saveddata.maps.MapId id) { return null; }
    @Override public void setMapData(net.minecraft.world.level.saveddata.maps.MapId id, MapItemSavedData data) {}
    @Override public net.minecraft.world.level.saveddata.maps.MapId getFreeMapId() { throw new UnsupportedOperationException(); }
    @Override public void setDayTimeFraction(float fraction) {}
    @Override public float getDayTimeFraction() { return client.get().getDayTimeFraction(); }
    @Override public float getDayTimePerTick() { return client.get().getDayTimePerTick(); }
    @Override public void setDayTimePerTick(float step) {}
    @Override public void gameEvent(Holder<net.minecraft.world.level.gameevent.GameEvent> event, net.minecraft.world.phys.Vec3 pos,
                                    net.minecraft.world.level.gameevent.GameEvent.Context context) {}
    //?} else {
    /*@Override public MapItemSavedData getMapData(String id) { return null; }
    @Override public void setMapData(String id, MapItemSavedData data) {}
    @Override public int getFreeMapId() { throw new UnsupportedOperationException(); }
    @Override public void gameEvent(net.minecraft.world.level.gameevent.GameEvent event, net.minecraft.world.phys.Vec3 pos,
                                    net.minecraft.world.level.gameevent.GameEvent.Context context) {}
    *///?}
}
