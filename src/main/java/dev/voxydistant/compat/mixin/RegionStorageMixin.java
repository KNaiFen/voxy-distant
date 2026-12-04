package dev.voxydistant.compat.mixin;

import dev.voxydistant.server.RegionNbtImporter;
import net.minecraft.nbt.NbtAccounter;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StreamTagVisitor;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import net.minecraft.world.level.chunk.storage.RegionFileStorage;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

import java.io.DataInput;
import java.io.DataInputStream;
import java.io.IOException;

@Mixin(RegionFileStorage.class)
abstract class RegionStorageMixin {
    @Redirect(method="scanChunk",at=@At(value="INVOKE",target="Lnet/minecraft/world/level/chunk/storage/RegionFile;getChunkDataInputStream(Lnet/minecraft/world/level/ChunkPos;)Ljava/io/DataInputStream;"))
    private DataInputStream distant$exists(RegionFile file,ChunkPos position,ChunkPos ignored,StreamTagVisitor visitor) throws IOException {
        if(visitor instanceof RegionNbtImporter.Scan scan&&scan.existenceOnly()){
            scan.present(file.doesChunkExist(position));return null;
        }
        return file.getChunkDataInputStream(position);
    }

//? if >=1.21.1 {
    @Redirect(method="scanChunk",at=@At(value="INVOKE",target="Lnet/minecraft/nbt/NbtIo;parse(Ljava/io/DataInput;Lnet/minecraft/nbt/StreamTagVisitor;Lnet/minecraft/nbt/NbtAccounter;)V"))
    private void distant$read(DataInput input,StreamTagVisitor visitor,NbtAccounter accounter) throws IOException {
        if(visitor instanceof RegionNbtImporter.Scan scan)scan.readDisk(input);
        else NbtIo.parse(input,visitor,accounter);
    }
//?} else {
/*    @Redirect(method="scanChunk",at=@At(value="INVOKE",target="Lnet/minecraft/nbt/NbtIo;parse(Ljava/io/DataInput;Lnet/minecraft/nbt/StreamTagVisitor;)V"))
    private void distant$read(DataInput input,StreamTagVisitor visitor) throws IOException {
        if(visitor instanceof RegionNbtImporter.Scan scan)scan.readDisk(input);
        else NbtIo.parse(input,visitor);
    }
*///?}
}
