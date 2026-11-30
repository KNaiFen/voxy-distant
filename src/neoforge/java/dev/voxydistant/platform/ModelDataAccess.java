package dev.voxydistant.platform;

import net.createmod.ponder.render.VirtualRenderHelper;
import net.neoforged.neoforge.client.model.data.ModelData;

public interface ModelDataAccess {
    ModelData EMPTY = ModelData.EMPTY;

    default ModelData data() { return EMPTY; }

    interface Virtual extends ModelDataAccess {
        @Override default ModelData data() { return VirtualRenderHelper.VIRTUAL_DATA; }
    }
}
