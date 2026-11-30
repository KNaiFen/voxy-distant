package dev.voxydistant.objects;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EquipmentSlot;
//? if >=1.21.1 {
import net.minecraft.world.item.component.DyedItemColor;
//?} else {
/*import net.minecraft.world.item.DyeableLeatherItem;
*///?}
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/** Immutable vanilla armor appearance; excludes trims, glint and custom armor hooks. */
public record PlayerArmor(PlayerArmor.Piece head, PlayerArmor.Piece chest,
                          PlayerArmor.Piece legs, PlayerArmor.Piece feet) {
    public enum Material {
        NONE(0), LEATHER(1), CHAINMAIL(2), IRON(3), GOLD(4), DIAMOND(5), NETHERITE(6);

        public final int id;
        Material(int id) { this.id = id; }
    }

    public enum Slot {
        HEAD(EquipmentSlot.HEAD, Items.LEATHER_HELMET, Items.CHAINMAIL_HELMET, Items.IRON_HELMET,
                Items.GOLDEN_HELMET, Items.DIAMOND_HELMET, Items.NETHERITE_HELMET),
        CHEST(EquipmentSlot.CHEST, Items.LEATHER_CHESTPLATE, Items.CHAINMAIL_CHESTPLATE, Items.IRON_CHESTPLATE,
                Items.GOLDEN_CHESTPLATE, Items.DIAMOND_CHESTPLATE, Items.NETHERITE_CHESTPLATE),
        LEGS(EquipmentSlot.LEGS, Items.LEATHER_LEGGINGS, Items.CHAINMAIL_LEGGINGS, Items.IRON_LEGGINGS,
                Items.GOLDEN_LEGGINGS, Items.DIAMOND_LEGGINGS, Items.NETHERITE_LEGGINGS),
        FEET(EquipmentSlot.FEET, Items.LEATHER_BOOTS, Items.CHAINMAIL_BOOTS, Items.IRON_BOOTS,
                Items.GOLDEN_BOOTS, Items.DIAMOND_BOOTS, Items.NETHERITE_BOOTS);

        private final EquipmentSlot equipmentSlot;
        private final Item[] items;
        Slot(EquipmentSlot equipmentSlot, Item... items) {
            this.equipmentSlot = equipmentSlot;
            this.items = items;
        }
    }

    /** RGB is meaningful only for leather; other materials use white. */
    public record Piece(Material material, int rgb24) {}

    private static final Material[] MATERIALS = Material.values();
    private static final Piece EMPTY_PIECE = new Piece(Material.NONE, 0xFFFFFF);

    public Piece piece(Slot slot) {
        return switch (slot) {
            case HEAD -> this.head;
            case CHEST -> this.chest;
            case LEGS -> this.legs;
            case FEET -> this.feet;
        };
    }

    /** Read on the player's server owner thread; retains no ItemStack or NBT. */
    public static PlayerArmor capture(ServerPlayer player) {
        return new PlayerArmor(capture(player, Slot.HEAD), capture(player, Slot.CHEST),
                capture(player, Slot.LEGS), capture(player, Slot.FEET));
    }

    private static Piece capture(ServerPlayer player, Slot slot) {
        ItemStack stack = player.getItemBySlot(slot.equipmentSlot);
        for (int i = 0; i < slot.items.length; i++) {
            if (stack.is(slot.items[i])) {
                Material material = MATERIALS[i + 1];
                int rgb = material == Material.LEATHER
//? if >=1.21.1 {
                        ? DyedItemColor.getOrDefault(stack, 0xA06540) & 0xFFFFFF : 0xFFFFFF;
//?} else {
/*                        ? ((DyeableLeatherItem) stack.getItem()).getColor(stack) & 0xFFFFFF : 0xFFFFFF;
*///?}
                return new Piece(material, rgb);
            }
        }
        return EMPTY_PIECE;
    }
}
