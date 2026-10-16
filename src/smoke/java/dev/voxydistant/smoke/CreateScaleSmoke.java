package dev.voxydistant.smoke;

import com.simibubi.create.AllBlocks;
import com.simibubi.create.Create;
import com.simibubi.create.content.contraptions.actors.trainControls.ControlsBlock;
import com.simibubi.create.content.contraptions.glue.SuperGlueEntity;
import com.simibubi.create.content.trains.bogey.AbstractBogeyBlock;
import com.simibubi.create.content.trains.station.StationBlock;
import com.simibubi.create.content.trains.station.StationBlockEntity;
import com.simibubi.create.content.trains.track.TrackBlock;
import com.simibubi.create.content.trains.track.TrackShape;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtUtils;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import java.util.UUID;

/** Ten real station-assembled trains, two disconnected glued carriages each. */
public final class CreateScaleSmoke {
    private int ticks,index,next;
    private final StationBlockEntity[] stations=new StationBlockEntity[10];
    public CreateScaleSmoke(){
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent event)->{
            var level=event.getServer().overworld();
            for(var train:Create.RAILWAYS.trains.values())for(var carriage:train.carriages)carriage.forEachPresentEntity(entity->entity.discard());Create.RAILWAYS.trains.clear();
            for(int x=-2;x<=4;x++)for(int z=-1;z<=5;z++)level.setChunkForced(x,z,true);
            for(int i=0;i<10;i++){
                int z=i*8;var position=new BlockPos(0,1,z+3);level.removeBlock(position,false);
                for(int x=-16;x<=64;x++)level.removeBlock(new BlockPos(x,0,z),false);
                for(int x=-16;x<=64;x++){level.setBlock(new BlockPos(x,-1,z),Blocks.STONE.defaultBlockState(),3);level.setBlock(new BlockPos(x,0,z),AllBlocks.TRACK.getDefaultState().setValue(TrackBlock.SHAPE,TrackShape.XO),3);}
                level.setBlock(position,AllBlocks.TRACK_STATION.getDefaultState(),3);var station=(StationBlockEntity)level.getBlockEntity(position);stations[i]=station;
                var tag=new CompoundTag();tag.put("TargetTrack",NbtUtils.writeBlockPos(new BlockPos(-1,0,z).subtract(position)));tag.putBoolean("TargetDirection",true);tag.putBoolean("Ortho",true);station.edgePoint.read(tag,false);
                var bogey=(i%2==0?AllBlocks.SMALL_BOGEY:AllBlocks.LARGE_BOGEY).getDefaultState().setValue(AbstractBogeyBlock.AXIS,Direction.Axis.X);
                for(int offset:new int[]{0,14}){level.setBlock(new BlockPos(offset,1,z),bogey,3);level.setBlock(new BlockPos(offset+8,1,z),bogey,3);for(int x=offset;x<=offset+8;x++)level.setBlock(new BlockPos(x,2,z),Blocks.STONE.defaultBlockState(),3);level.addFreshEntity(new SuperGlueEntity(level,new AABB(offset,1,z,offset+9,4,z+1)));}
                level.setBlock(new BlockPos(1,3,z),AllBlocks.TRAIN_CONTROLS.getDefaultState().setValue(ControlsBlock.FACING,Direction.EAST),3);
            }
        });
        MinecraftForge.EVENT_BUS.addListener((TickEvent.ServerTickEvent event)->{
            if(event.phase!=TickEvent.Phase.END||index==10)return;if(++ticks<next||ticks<80)return;
            var station=stations[index];if(station.getStation()==null||station.edgePoint.determineGraphLocation()==null){if(ticks>400)throw new AssertionError("Scale station graph missing "+index);return;}
            if(!station.tryEnterAssemblyMode())throw new AssertionError("Scale station assembly rejected "+index);
            var level=event.getServer().overworld();level.setBlock(new BlockPos(1,3,index*8),AllBlocks.TRAIN_CONTROLS.getDefaultState().setValue(ControlsBlock.FACING,station.getAssemblyDirection()),3);level.setBlock(station.getBlockPos(),station.getBlockState().setValue(StationBlock.ASSEMBLING,true),3);station.refreshAssemblyInfo();station.assemble(UUID.randomUUID());index++;next=ticks+10;
            if(Create.RAILWAYS.trains.size()!=index)throw new AssertionError("Scale assembly count "+Create.RAILWAYS.trains.size());
            if(index==10){int carriages=Create.RAILWAYS.trains.values().stream().mapToInt(train->train.carriages.size()).sum();if(carriages!=20)throw new AssertionError("Scale carriage count "+carriages);System.out.println("CREATE_SCALE_READY trains=10 carriages=20 bogeys=40");}
        });
    }
}
