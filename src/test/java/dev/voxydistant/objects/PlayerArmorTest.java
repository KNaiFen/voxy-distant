package dev.voxydistant.objects;

import dev.voxydistant.objects.PlayerArmor.Piece;
import net.minecraft.SharedConstants;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
//? if >=1.21.1 {
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.DyedItemColor;
import net.neoforged.fml.loading.LoadingModList;
import java.util.List;
import java.util.Map;
//?} else {
/*import net.minecraft.world.item.DyeableLeatherItem;
*///?}
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PlayerArmorTest {
    @BeforeAll static void bootstrap() throws ReflectiveOperationException {
//? if >=1.21.1 {
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
//?}
        SharedConstants.tryDetectVersion();
        var boot = Bootstrap.class.getDeclaredField("isBootstrapped");
        boot.setAccessible(true);
        if (!boot.getBoolean(null)) {
            boot.setBoolean(null, true);
            BuiltInRegistries.bootStrap();
        }
    }

    @Test void capturesExplicitDyeAndFiltersNonArmorAndWrongSlots() {
        var dyed = new ItemStack(Items.LEATHER_HELMET);
//? if >=1.21.1 {
        dyed.set(DataComponents.DYED_COLOR, new DyedItemColor(0, false));
//?} else {
/*        ((DyeableLeatherItem) dyed.getItem()).setColor(dyed, 0);
*///?}
        var result = PlayerArmor.capture(slot -> switch (slot) {
            case HEAD -> dyed;
            case CHEST -> new ItemStack(Items.STICK);
            case LEGS -> new ItemStack(Items.IRON_BOOTS);
            case FEET -> new ItemStack(Items.LEATHER_BOOTS);
            default -> throw new AssertionError(slot);
        });
        assertEquals(new Piece(ResourceLocation.tryParse("minecraft:leather_helmet"), true, 0), result.head());
        assertEquals(Piece.EMPTY, result.chest());
        assertEquals(Piece.EMPTY, result.legs());
        assertEquals(new Piece(ResourceLocation.tryParse("minecraft:leather_boots"), false, 0xFFFFFF), result.feet());
    }

    @Test void failingEquipmentHooksAffectOnlyTheirOwnSlots() {
        var result = PlayerArmor.capture(slot -> switch (slot) {
            case HEAD -> throw new IllegalStateException("armor lookup failed");
            case CHEST -> new ItemStack(Items.IRON_CHESTPLATE);
            case LEGS -> throw new NoSuchMethodError("armor hook unavailable");
            case FEET -> new ItemStack(Items.DIAMOND_BOOTS);
            default -> throw new AssertionError(slot);
        });
        assertEquals(Piece.EMPTY, result.head());
        assertEquals(new Piece(ResourceLocation.tryParse("minecraft:iron_chestplate"), false, 0), result.chest());
        assertEquals(Piece.EMPTY, result.legs());
        assertEquals(new Piece(ResourceLocation.tryParse("minecraft:diamond_boots"), false, 0), result.feet());
    }
}
