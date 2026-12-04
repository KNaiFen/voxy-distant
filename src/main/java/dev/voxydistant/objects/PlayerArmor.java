package dev.voxydistant.objects;

import com.mojang.logging.LogUtils;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.item.ArmorItem;
import net.minecraft.world.item.ItemStack;
//? if >=1.21.1 {
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.component.DyedItemColor;
//?} else {
/*import net.minecraft.world.item.DyeableLeatherItem;
*///?}

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;

/** Immutable armor appearance; retains no ItemStack or NBT. */
public record PlayerArmor(PlayerArmor.Piece head, PlayerArmor.Piece chest,
                          PlayerArmor.Piece legs, PlayerArmor.Piece feet) {
    static final int MAX_ID_BYTES = 128;
    private static final org.slf4j.Logger LOG = LogUtils.getLogger();
    private static final long[] lastWarning = new long[4];

    public enum Slot {
        HEAD(EquipmentSlot.HEAD), CHEST(EquipmentSlot.CHEST), LEGS(EquipmentSlot.LEGS), FEET(EquipmentSlot.FEET);

        public final EquipmentSlot equipmentSlot;
        Slot(EquipmentSlot equipmentSlot) { this.equipmentSlot = equipmentSlot; }
    }

    public record Piece(ResourceLocation itemId, boolean dyed, int rgb24) {
        public static final Piece EMPTY = new Piece(null, false, 0xFFFFFF);

        public Piece {
            dyed &= itemId != null;
            rgb24 = dyed ? rgb24 & 0xFFFFFF : 0xFFFFFF;
        }
    }

    public Piece piece(Slot slot) {
        return switch (slot) {
            case HEAD -> this.head;
            case CHEST -> this.chest;
            case LEGS -> this.legs;
            case FEET -> this.feet;
        };
    }

    /** Read on the player's server owner thread. */
    public static PlayerArmor capture(ServerPlayer player) {
        return capture(player::getItemBySlot);
    }

    static PlayerArmor capture(Function<EquipmentSlot, ItemStack> equipment) {
        return new PlayerArmor(capture(equipment, Slot.HEAD), capture(equipment, Slot.CHEST),
                capture(equipment, Slot.LEGS), capture(equipment, Slot.FEET));
    }

    private static Piece capture(Function<EquipmentSlot, ItemStack> equipment, Slot slot) {
        try {
            ItemStack stack = equipment.apply(slot.equipmentSlot);
            if (!(stack.getItem() instanceof ArmorItem armor) || armor.getEquipmentSlot() != slot.equipmentSlot)
                return Piece.EMPTY;
            ResourceLocation id = BuiltInRegistries.ITEM.getKey(armor);
            if (id == null || id.getPath().isEmpty() || id.toString().getBytes(StandardCharsets.UTF_8).length > MAX_ID_BYTES)
                return Piece.EMPTY;
//? if >=1.21.1 {
            if (stack.has(DataComponents.DYED_COLOR)) return new Piece(id, true, DyedItemColor.getOrDefault(stack, 0xFFFFFF));
//?} else {
/*            if (armor instanceof DyeableLeatherItem dyeable && dyeable.hasCustomColor(stack))
                return new Piece(id, true, dyeable.getColor(stack));
*///?}
            return new Piece(id, false, 0xFFFFFF);
        } catch (RuntimeException | LinkageError e) {
            long now = System.nanoTime();
            int i = slot.ordinal();
            if (lastWarning[i] == 0 || now - lastWarning[i] >= TimeUnit.MINUTES.toNanos(1)) {
                lastWarning[i] = now;
                LOG.warn("Could not capture distant player armor in slot {}", slot, e);
            }
            return Piece.EMPTY;
        }
    }
}
