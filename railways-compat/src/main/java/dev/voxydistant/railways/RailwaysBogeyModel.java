package dev.voxydistant.railways;

import com.railwayteam.railways.content.custom_bogeys.renderer.unified.BogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.unified.ElementProvider;
import com.railwayteam.railways.content.custom_bogeys.renderer.unified.ScrollHandle;
import com.railwayteam.railways.registry.CRBlockPartials;
import dev.engine_room.flywheel.lib.model.baked.PartialModel;
import dev.engine_room.flywheel.lib.transform.Affine;
import dev.voxydistant.api.client.BogeyModel;
import net.createmod.catnip.data.Pair;
import net.createmod.catnip.render.SpriteShiftEntry;
import net.createmod.ponder.render.VirtualRenderHelper;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.nbt.CompoundTag;
import net.minecraftforge.client.model.data.ModelData;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Quaternionfc;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Function;

/** Captures upstream's fixed parts once; only its pure matrix/scroll update runs for each draw. */
final class RailwaysBogeyModel implements BogeyModel, ElementProvider<RailwaysBogeyModel.Element> {
    private final List<Element> elements = new ArrayList<>();
    private final CompoundTag data = new CompoundTag();
    private final BogeyDisplay display;
    private final float radius;
    private boolean frozen;

    RailwaysBogeyModel(Function<ElementProvider<?>, BogeyDisplay> factory, float radius) {
        this.radius = radius;
        this.display = factory.apply(this);
        freeze();
        // Mono is constructed inContraption=true. Handcar remains its upstream third-person view:
        // its EntityAware callback only selects a first-person handle for the local mounted player.
    }

    @Override public int parts() { return this.elements.size(); }
    @Override public BakedModel model(int part) { return this.elements.get(part).model.get(); }
    @Override public ModelData data() { return VirtualRenderHelper.VIRTUAL_DATA; }
    @Override public float radius() { return this.radius; }
    @Override public float u(int part, float u) {
        var shift = this.elements.get(part).shift;
        return shift == null ? u : u - shift.getOriginal().getU0() + shift.getTarget().getU0();
    }
    @Override public float v(int part, float v) {
        var shift = this.elements.get(part).shift;
        return shift == null ? v : v - shift.getOriginal().getV0() + shift.getTarget().getV0();
    }

    @Override public Pose pose(double radians) {
        boolean scrolling = false;
        for (var element : this.elements) {
            element.transform.identity(); element.scroll = 0;
            scrolling |= element.shift != null;
        }
        this.display.update(this.data, (float) Math.toDegrees(radians));
        var transforms = new Matrix4fc[this.elements.size()];
        float[] offsets = scrolling ? new float[this.elements.size() * 2] : null;
        for (int i = 0; i < this.elements.size(); i++) {
            var element = this.elements.get(i);
            transforms[i] = new Matrix4f(element.transform);
            if (element.shift != null) {
                var target = element.shift.getTarget();
                offsets[i * 2 + 1] = (element.scroll - (float)Math.floor(element.scroll))
                        * (target.getV1() - target.getV0()) * .5f;
            }
        }
        return new Pose(transforms, offsets);
    }

    @Override public Element create(PartialModel model) {
        if (this.frozen) throw new IllegalStateException("Railways bogey parts are frozen");
        var element = new Element(model, null);
        // Distant Handcars always use the third-person handle; the other handle is scaled to zero.
        if (model != CRBlockPartials.HANDCAR_HANDLE_FIRST_PERSON) this.elements.add(element);
        return element;
    }
    @Override public Element[] create(PartialModel model, int count) {
        var parts = new Element[count];
        for (int i = 0; i < count; i++) parts[i] = create(model);
        return parts;
    }
    @Override public Pair<Affine<Element>, ScrollHandle> createScrolling(PartialModel model, SpriteShiftEntry shift) {
        if (this.frozen) throw new IllegalStateException("Railways bogey parts are frozen");
        var element = new Element(model, shift);
        this.elements.add(element);
        return Pair.of(element, value -> element.scroll = value);
    }
    @Override public void freeze() { this.frozen = true; }

    static final class Element implements Affine<Element> {
        final PartialModel model;
        final SpriteShiftEntry shift;
        final Matrix4f transform = new Matrix4f();
        float scroll;
        Element(PartialModel model, SpriteShiftEntry shift) { this.model = model; this.shift = shift; }
        @Override public Element translate(float x, float y, float z) { this.transform.translate(x, y, z); return this; }
        @Override public Element rotate(Quaternionfc rotation) { this.transform.rotate(rotation); return this; }
        @Override public Element scale(float x, float y, float z) { this.transform.scale(x, y, z); return this; }
    }
}
