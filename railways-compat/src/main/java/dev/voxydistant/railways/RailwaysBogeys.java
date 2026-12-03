package dev.voxydistant.railways;

import com.mojang.logging.LogUtils;
import dev.voxydistant.api.client.BogeyModels;
import com.railwayteam.railways.content.custom_bogeys.renderer.unified.ElementProvider;
import com.railwayteam.railways.content.custom_bogeys.renderer.unified.BogeyDisplay;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import java.util.function.Function;
import com.railwayteam.railways.content.custom_bogeys.renderer.narrow.NarrowDoubleScotchYokeBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.narrow.NarrowScotchYokeBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.narrow.NarrowSmallBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.HandcarBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.double_axle.ArchbarBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.double_axle.BlombergBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.double_axle.FreightBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.double_axle.ModernBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.double_axle.PassengerBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.double_axle.Y25BogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.large.LargeCreateStyled0100Display;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.large.LargeCreateStyled0120Display;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.large.LargeCreateStyled040Display;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.large.LargeCreateStyled060Display;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.large.LargeCreateStyled080Display;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.Medium10010TenderDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.Medium202TrailingDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.Medium404TrailingDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.Medium606TenderDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.Medium606TrailingDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.Medium808TenderDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.MediumQuadrupleWheelDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.MediumQuintupleWheelDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.MediumSingleWheelDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.MediumStandardDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.medium.MediumTripleWheelDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.single_axle.CoilspringBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.single_axle.LeafspringBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.single_axle.SingleaxleBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.triple_axle.HeavyweightBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.standard.triple_axle.RadialBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.wide.WideComicallyLargeScotchYokeBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.wide.WideDefaultBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.renderer.wide.WideScotchYokeBogeyDisplay;
import com.railwayteam.railways.content.custom_bogeys.special.monobogey.MonoBogeyDisplay;

/** Exact registry of the 37 style/size combinations shipped in Railways 1.7.3. */
final class RailwaysBogeys {
    private RailwaysBogeys() {}
    static void register() {
        register("mono_bogey", "monobogey", "small", 4, provider -> new MonoBogeyDisplay(provider, true));
        register("invisible_bogey", "invisible", "small", 4, provider -> (data, degrees) -> {});
        register("invisible_mono_bogey", "invisible_monobogey", "small", 4, provider -> (data, degrees) -> {});
        register("singleaxle_bogey", "singleaxle", "small", 4, provider -> new SingleaxleBogeyDisplay(provider));
        register("singleaxle_bogey", "leafspring", "small", 4, provider -> new LeafspringBogeyDisplay(provider));
        register("singleaxle_bogey", "coilspring", "small", 4, provider -> new CoilspringBogeyDisplay(provider));
        register("large_platform_doubleaxle_bogey", "freight", "small", 4, provider -> new FreightBogeyDisplay(provider));
        register("large_platform_doubleaxle_bogey", "archbar", "small", 4, provider -> new ArchbarBogeyDisplay(provider));
        register("doubleaxle_bogey", "passenger", "small", 4, provider -> new PassengerBogeyDisplay(provider));
        register("doubleaxle_bogey", "modern", "small", 4, provider -> new ModernBogeyDisplay(provider));
        register("doubleaxle_bogey", "blomberg", "small", 4, provider -> new BlombergBogeyDisplay(provider));
        register("large_platform_doubleaxle_bogey", "y25", "small", 4, provider -> new Y25BogeyDisplay(provider));
        register("tripleaxle_bogey", "heavyweight", "small", 4, provider -> new HeavyweightBogeyDisplay(provider));
        register("tripleaxle_bogey", "radial", "small", 4, provider -> new RadialBogeyDisplay(provider));
        register("wide_doubleaxle_bogey", "wide_default", "small", 4, provider -> new WideDefaultBogeyDisplay(provider));
        register("wide_scotch_bogey", "wide_default", "large", 4, provider -> new WideScotchYokeBogeyDisplay(provider));
        register("wide_comically_large_bogey", "wide_comically_large", "large", 5, provider -> new WideComicallyLargeScotchYokeBogeyDisplay(provider));
        register("narrow_small_bogey", "narrow_default", "small", 4, provider -> new NarrowSmallBogeyDisplay(provider));
        register("narrow_scotch_bogey", "narrow_default", "large", 4, provider -> new NarrowScotchYokeBogeyDisplay(provider));
        register("narrow_double_scotch_bogey", "narrow_double_scotch", "large", 5, provider -> new NarrowDoubleScotchYokeBogeyDisplay(provider));
        register("handcar", "handcar", "small", 4, provider -> new HandcarBogeyDisplay(provider));
        register("medium_bogey", "medium_standard", "small", 7, provider -> new MediumStandardDisplay(provider));
        register("medium_bogey", "medium_single_wheel", "small", 7, provider -> new MediumSingleWheelDisplay(provider));
        register("medium_triple_wheel", "medium_triple_wheel", "small", 7, provider -> new MediumTripleWheelDisplay(provider));
        register("medium_quadruple_wheel", "medium_quadruple_wheel", "small", 7, provider -> new MediumQuadrupleWheelDisplay(provider));
        register("medium_quintuple_wheel", "medium_quintuple_wheel", "small", 7, provider -> new MediumQuintupleWheelDisplay(provider));
        register("medium_2_0_2_trailing", "medium_2_0_2_trailing", "small", 7, provider -> new Medium202TrailingDisplay(provider));
        register("medium_4_0_4_trailing", "medium_4_0_4_trailing", "small", 7, provider -> new Medium404TrailingDisplay(provider));
        register("medium_triple_wheel", "medium_6_0_6_trailing", "small", 7, provider -> new Medium606TrailingDisplay(provider));
        register("medium_triple_wheel", "medium_6_0_6_tender", "small", 7, provider -> new Medium606TenderDisplay(provider));
        register("medium_quadruple_wheel", "medium_8_0_8_tender", "small", 7, provider -> new Medium808TenderDisplay(provider));
        register("medium_quintuple_wheel", "medium_10_0_10_tender", "small", 7, provider -> new Medium10010TenderDisplay(provider));
        register("large_create_styled_0_4_0", "large_create_style_0_4_0", "large", 8, provider -> new LargeCreateStyled040Display(provider));
        register("large_create_styled_0_6_0", "large_create_style_0_6_0", "large", 8, provider -> new LargeCreateStyled060Display(provider));
        register("large_create_styled_0_8_0", "large_create_style_0_8_0", "large", 8, provider -> new LargeCreateStyled080Display(provider));
        register("large_create_styled_0_10_0", "large_create_style_0_10_0", "large", 8, provider -> new LargeCreateStyled0100Display(provider));
        register("large_create_styled_0_12_0", "large_create_style_0_12_0", "large", 8, provider -> new LargeCreateStyled0120Display(provider));
        for (String block : new String[]{
                "doubleaxle_bogey",
                "handcar",
                "invisible_bogey",
                "invisible_mono_bogey",
                "large_create_styled_0_10_0",
                "large_create_styled_0_12_0",
                "large_create_styled_0_4_0",
                "large_create_styled_0_6_0",
                "large_create_styled_0_8_0",
                "large_platform_doubleaxle_bogey",
                "medium_2_0_2_trailing",
                "medium_4_0_4_trailing",
                "medium_bogey",
                "medium_quadruple_wheel",
                "medium_quintuple_wheel",
                "medium_triple_wheel",
                "mono_bogey",
                "narrow_double_scotch_bogey",
                "narrow_scotch_bogey",
                "narrow_small_bogey",
                "singleaxle_bogey",
                "tripleaxle_bogey",
                "wide_comically_large_bogey",
                "wide_doubleaxle_bogey",
                "wide_scotch_bogey"
        }) {
            try { BogeyModels.registerStateOnlyTop(BuiltInRegistries.BLOCK.get(ResourceLocation.tryParse("railways:" + block))); }
            catch (RuntimeException | LinkageError e) { LogUtils.getLogger().warn("Could not register Railways bogey block {}", block, e); }
        }
    }
    private static void register(String block, String style, String size, float radius,
                                 Function<ElementProvider<?>, BogeyDisplay> factory) {
        try {
            BogeyModels.register("railways:" + block, "railways:" + style, "create:" + size,
                    () -> new RailwaysBogeyModel(factory, radius));
        } catch (RuntimeException | LinkageError e) {
            LogUtils.getLogger().warn("Could not register Railways bogey style {} ({})", style, size, e);
        }
    }
}
