package ch.endte.syncmatica.material.client;

import java.util.Set;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.BlockItem;
import net.minecraft.item.ItemStack;
import net.minecraft.registry.Registries;

/** Overlapping filters: a named enchanted tool is found in all three categories. */
enum MaterialFilter {
    ALL("全部分类"), BLOCK("方块"), REDSTONE("红石机械"), CONTAINER("容器"),
    NAMED("命名物品"), ENCHANTED("附魔物品"), EQUIPMENT("工具装备"), ITEMS("非方块");

    final String label;
    MaterialFilter(String label) { this.label=label; }

    private static final Set<String> MECHANISMS = Set.of("piston","sticky_piston","slime_block","honey_block",
        "observer","repeater","comparator","dispenser","dropper","hopper","crafter","target","lever",
        "daylight_detector","lightning_rod","note_block","tripwire_hook","tripwire","tnt","trapped_chest",
        "sculk_sensor","calibrated_sculk_sensor","string","decorated_pot","lectern");
    private static final Set<String> STORAGE = Set.of("chest","trapped_chest","barrel","hopper","dropper","dispenser",
        "furnace","smoker","blast_furnace","crafter","brewing_stand","chiseled_bookshelf","decorated_pot",
        "chest_minecart","hopper_minecart","bundle","ender_chest","lectern","jukebox");

    boolean test(ItemStack stack) {
        var id = Registries.ITEM.getId(stack.getItem()).getPath();
        return switch(this) {
            case ALL -> true;
            case NAMED -> stack.contains(DataComponentTypes.CUSTOM_NAME);
            case ENCHANTED -> stack.hasEnchantments() || !stack.getOrDefault(DataComponentTypes.STORED_ENCHANTMENTS,
                net.minecraft.component.type.ItemEnchantmentsComponent.DEFAULT).isEmpty();
            case BLOCK -> stack.getItem() instanceof BlockItem;
            case ITEMS -> !(stack.getItem() instanceof BlockItem);
            case EQUIPMENT -> stack.isDamageable() || stack.contains(DataComponentTypes.TOOL);
            case CONTAINER -> STORAGE.contains(id) || id.endsWith("shulker_box") || id.endsWith("_chest_boat")
                || id.endsWith("_chest_raft") || stack.contains(DataComponentTypes.CONTAINER);
            case REDSTONE -> MECHANISMS.contains(id) || id.contains("redstone") || id.endsWith("_button")
                || id.endsWith("_pressure_plate") || id.endsWith("rail") || id.endsWith("_trapdoor")
                || id.endsWith("_door") || id.endsWith("_fence_gate") || id.endsWith("copper_bulb")
                || stack.getItem() instanceof BlockItem b && b.getBlock().getDefaultState().emitsRedstonePower();
        };
    }
}
