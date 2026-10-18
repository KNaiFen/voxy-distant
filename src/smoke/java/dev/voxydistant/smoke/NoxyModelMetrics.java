package dev.voxydistant.smoke;

import com.google.gson.JsonObject;
import me.cortex.voxy.client.core.IGetVoxyRenderSystem;
import me.cortex.voxy.client.core.model.ModelBakerySubsystem;
import me.cortex.voxy.client.core.rendering.building.RenderGenerationService;
import net.minecraft.world.level.block.Block;
import java.util.Collection;

/** Optional observations for the native model switch comparison; absent from release JARs. */
public final class NoxyModelMetrics {
    public static final boolean ENABLED=Boolean.getBoolean("voxyDistant.modelMetrics");
    private static long uploadCalls,uploadNanos,uploadMax,overBudget;
    private static int burstRequested;
    private static String burstSha256;
    public static void resetWindow() { uploadCalls=uploadNanos=uploadMax=overBudget=0; }
    public static void uploaded(long nanos) {
        uploadCalls++;uploadNanos+=nanos;uploadMax=Math.max(uploadMax,nanos);
        if(nanos>900_000)overBudget++;
    }
    public static void snapshot(JsonObject state) {
        var renderer=IGetVoxyRenderSystem.getNullable();if(renderer==null)return;
        var models=(ModelBakerySubsystem)LodMetrics.field(renderer,"modelService");
        var meshes=(RenderGenerationService)LodMetrics.field(renderer,"renderGen");
        var parked=(Collection<?>)LodMetrics.field(meshes,"parkedTasks");
        state.addProperty("model_pending",models.getProcessingCount());
        state.addProperty("model_baked",models.factory.getBakedCount());
        state.addProperty("model_upload_queue",((Collection<?>)LodMetrics.field(models.factory,"uploadResults")).size());
        synchronized(parked){state.addProperty("model_parked",parked.size());}
        state.addProperty("model_failures",RenderGenerationService.MESH_FAILED_COUNTER.get());
        state.addProperty("model_upload_calls",uploadCalls);
        state.addProperty("model_upload_ns",uploadNanos);
        state.addProperty("model_upload_max_ns",uploadMax);
        state.addProperty("model_upload_over_budget",overBudget);
        state.addProperty("model_burst_requested",burstRequested);
        state.addProperty("model_burst_sha256",burstSha256);
        var config=me.cortex.voxy.common.config.NoxyRenderConfig.CONFIG;
        state.addProperty("model_wait_enabled",config.waitForModels);
        state.addProperty("model_budget_enabled",config.budgetModelUploads);
        state.addProperty("gpu_timing",me.cortex.voxy.client.core.util.GPUTiming.INSTANCE.getDebug());
    }
    public static void burst() {
        var renderer=IGetVoxyRenderSystem.getNullable();
        var models=(ModelBakerySubsystem)LodMetrics.field(renderer,"modelService");
        var mapper=renderer.getEngine().getMapper();
        try {
            var digest=java.security.MessageDigest.getInstance("SHA-256");burstRequested=0;
            for(var state:Block.BLOCK_STATE_REGISTRY){
                digest.update((net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(state.getBlock())+" "+state+"\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
                models.requestBlockBake(mapper.getIdForBlockState(state));burstRequested++;
            }
            burstSha256=java.util.HexFormat.of().formatHex(digest.digest());
        } catch(java.security.NoSuchAlgorithmException e) {throw new IllegalStateException(e);}
    }
    public static void biomes() {
        var mapper=IGetVoxyRenderSystem.getNullable().getEngine().getMapper();
        var registry=net.minecraft.client.Minecraft.getInstance().level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.BIOME);
        registry.holders().forEach(mapper::getIdForBiome);
    }
    public static void resources(JsonObject result) {
        var renderer=IGetVoxyRenderSystem.getNullable();
        var tracker=(me.cortex.voxy.common.world.ActiveSectionTracker)LodMetrics.field(renderer.getEngine(),"sectionTracker");
        var lruLock=(java.util.concurrent.locks.StampedLock)LodMetrics.field(tracker,"lruLock");
        var lru=(it.unimi.dsi.fastutil.longs.Long2ObjectLinkedOpenHashMap<me.cortex.voxy.common.world.WorldSection>)LodMetrics.field(tracker,"lruSecondaryCache");
        int[] totals=new int[5],uniform=new int[5],captured=new int[5];
        var inputs=new java.util.ArrayList<long[]>();
        long stamp=lruLock.readLock();
        try {
            for(var section:lru.values()){
                totals[section.lvl]++;
                long[] data=section._unsafeGetRawDataArray();boolean same=true;
                for(long value:data)if(value!=data[0]){same=false;break;}
                if(same)uniform[section.lvl]++;
                if(captured[section.lvl]<4){inputs.add(data.clone());captured[section.lvl]++;}
            }
        } finally {lruLock.unlockRead(stamp);}
        result.add("secondary_sections",new com.google.gson.Gson().toJsonTree(totals));
        result.add("secondary_uniform",new com.google.gson.Gson().toJsonTree(uniform));
        result.addProperty("active_sections",tracker.getLoadedCacheCount());
        result.addProperty("secondary_dense_payload_bytes",java.util.Arrays.stream(totals).asLongStream().sum()*32768*Long.BYTES);
        result.addProperty("secondary_uniform_payload_upper_bound",java.util.Arrays.stream(uniform).asLongStream().sum()*32768*Long.BYTES);
        java.util.concurrent.ConcurrentLinkedDeque<?> pool;
        try {
            var field=me.cortex.voxy.common.world.WorldSection.class.getDeclaredField("ARRAY_REUSE_CACHE");field.setAccessible(true);
            pool=(java.util.concurrent.ConcurrentLinkedDeque<?>)field.get(null);
        } catch(ReflectiveOperationException e) {throw new IllegalStateException(e);}
        int poolArrays=pool.size();
        result.addProperty("section_pool_arrays",poolArrays);
        result.addProperty("section_pool_payload_bytes",(long)poolArrays*32768*Long.BYTES);
        // Active sections can be written concurrently. Do not classify their live arrays under an LRU-only lock.
        result.addProperty("active_uniform_sampled",false);
        result.addProperty("heap_used",java.lang.management.ManagementFactory.getMemoryMXBean().getHeapMemoryUsage().getUsed());
        result.addProperty("heap_max",Runtime.getRuntime().maxMemory());
        try(var output=new java.io.DataOutputStream(java.nio.file.Files.newOutputStream(LodBenchmark.OUTPUT.resolve("mesh-inputs.bin")))){
            output.writeInt(inputs.size());for(var input:inputs)for(long value:input)output.writeLong(value);
            var models=((ModelBakerySubsystem)LodMetrics.field(renderer,"modelService")).factory;
            int[] ids=models._unsafeRawAccess();output.writeInt(ids.length);for(int id:ids)output.writeInt(id);
            long[] metadata=(long[])LodMetrics.field(models,"metadataCache");output.writeInt(metadata.length);for(long value:metadata)output.writeLong(value);
        }catch(java.io.IOException e){throw new java.io.UncheckedIOException(e);}
        var capabilities=me.cortex.voxy.client.core.gl.Capabilities.INSTANCE;
        if(capabilities.canQueryGpuMemory)result.addProperty("gpu_free_bytes",capabilities.getFreeDedicatedGpuMemory());
    }
}
