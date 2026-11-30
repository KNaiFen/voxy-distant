package dev.voxydistant.railways;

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
        register("singleaxle_bogey", "singleaxle", "small", 4, SingleaxleBogeyDisplay::new);
        register("singleaxle_bogey", "leafspring", "small", 4, LeafspringBogeyDisplay::new);
        register("singleaxle_bogey", "coilspring", "small", 4, CoilspringBogeyDisplay::new);
        register("large_platform_doubleaxle_bogey", "freight", "small", 4, FreightBogeyDisplay::new);
        register("large_platform_doubleaxle_bogey", "archbar", "small", 4, ArchbarBogeyDisplay::new);
        register("doubleaxle_bogey", "passenger", "small", 4, PassengerBogeyDisplay::new);
        register("doubleaxle_bogey", "modern", "small", 4, ModernBogeyDisplay::new);
        register("doubleaxle_bogey", "blomberg", "small", 4, BlombergBogeyDisplay::new);
        register("large_platform_doubleaxle_bogey", "y25", "small", 4, Y25BogeyDisplay::new);
        register("tripleaxle_bogey", "heavyweight", "small", 4, HeavyweightBogeyDisplay::new);
        register("tripleaxle_bogey", "radial", "small", 4, RadialBogeyDisplay::new);
        register("wide_doubleaxle_bogey", "wide_default", "small", 4, WideDefaultBogeyDisplay::new);
        register("wide_scotch_bogey", "wide_default", "large", 4, WideScotchYokeBogeyDisplay::new);
        register("wide_comically_large_bogey", "wide_comically_large", "large", 5, WideComicallyLargeScotchYokeBogeyDisplay::new);
        register("narrow_small_bogey", "narrow_default", "small", 4, NarrowSmallBogeyDisplay::new);
        register("narrow_scotch_bogey", "narrow_default", "large", 4, NarrowScotchYokeBogeyDisplay::new);
        register("narrow_double_scotch_bogey", "narrow_double_scotch", "large", 5, NarrowDoubleScotchYokeBogeyDisplay::new);
        register("handcar", "handcar", "small", 4, HandcarBogeyDisplay::new);
        register("medium_bogey", "medium_standard", "small", 7, MediumStandardDisplay::new);
        register("medium_bogey", "medium_single_wheel", "small", 7, MediumSingleWheelDisplay::new);
        register("medium_triple_wheel", "medium_triple_wheel", "small", 7, MediumTripleWheelDisplay::new);
        register("medium_quadruple_wheel", "medium_quadruple_wheel", "small", 7, MediumQuadrupleWheelDisplay::new);
        register("medium_quintuple_wheel", "medium_quintuple_wheel", "small", 7, MediumQuintupleWheelDisplay::new);
        register("medium_2_0_2_trailing", "medium_2_0_2_trailing", "small", 7, Medium202TrailingDisplay::new);
        register("medium_4_0_4_trailing", "medium_4_0_4_trailing", "small", 7, Medium404TrailingDisplay::new);
        register("medium_triple_wheel", "medium_6_0_6_trailing", "small", 7, Medium606TrailingDisplay::new);
        register("medium_triple_wheel", "medium_6_0_6_tender", "small", 7, Medium606TenderDisplay::new);
        register("medium_quadruple_wheel", "medium_8_0_8_tender", "small", 7, Medium808TenderDisplay::new);
        register("medium_quintuple_wheel", "medium_10_0_10_tender", "small", 7, Medium10010TenderDisplay::new);
        register("large_create_styled_0_4_0", "large_create_style_0_4_0", "large", 8, LargeCreateStyled040Display::new);
        register("large_create_styled_0_6_0", "large_create_style_0_6_0", "large", 8, LargeCreateStyled060Display::new);
        register("large_create_styled_0_8_0", "large_create_style_0_8_0", "large", 8, LargeCreateStyled080Display::new);
        register("large_create_styled_0_10_0", "large_create_style_0_10_0", "large", 8, LargeCreateStyled0100Display::new);
        register("large_create_styled_0_12_0", "large_create_style_0_12_0", "large", 8, LargeCreateStyled0120Display::new);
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
        }) BogeyModels.registerStateOnlyTop(BuiltInRegistries.BLOCK.get(ResourceLocation.fromNamespaceAndPath("railways", block)));
    }
    private static void register(String block, String style, String size, float radius,
                                 Function<ElementProvider<?>, BogeyDisplay> factory) {
        BogeyModels.register("railways:" + block, "railways:" + style, "create:" + size,
                () -> new RailwaysBogeyModel(factory, radius));
    }
}
