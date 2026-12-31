package ch.endte.syncmatica.material;

import net.minecraft.component.DataComponentTypes;
import net.minecraft.component.ComponentType;
import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;
import java.util.*;

/** A count-independent material identity. Never transmit a whole container or custom block data. */
public final class Supplies {
    public record Key(ItemStack icon) {
        @Override public int hashCode() { return ItemStack.hashCode(icon); }
        @Override public boolean equals(Object obj) {
            return obj instanceof Key other && ItemStack.areItemsAndComponentsEqual(icon, other.icon);
        }
    }

    private static final List<ComponentType<?>> VARIANTS = List.of(
        DataComponentTypes.CUSTOM_NAME, DataComponentTypes.ITEM_NAME,
        DataComponentTypes.ENCHANTMENTS, DataComponentTypes.STORED_ENCHANTMENTS,
        DataComponentTypes.POTION_CONTENTS, DataComponentTypes.DYED_COLOR,
        DataComponentTypes.TRIM, DataComponentTypes.CUSTOM_MODEL_DATA,
        DataComponentTypes.ENCHANTMENT_GLINT_OVERRIDE
    );

    private static <T> void transfer(ItemStack from, ItemStack to, ComponentType<T> type) {
        to.set(type, from.get(type));
    }

    public static Key key(ItemStack stack) {
        ItemStack icon = new ItemStack(stack.getItem());
        for (var type : VARIANTS) transfer(stack, icon, type);
        return new Key(icon);
    }

    public final Map<Key,Long> counts = new LinkedHashMap<>();
    private int visited;
    public boolean incomplete;

    public void inventory(Inventory inventory) {
        for (int i = 0; i < inventory.size() && !incomplete; i++) add(inventory.getStack(i));
    }

    public void add(ItemStack stack) { add(stack, 1, 0); }
    public void add(ItemStack stack, long copies) { if (copies > 0) add(stack,copies,0); }

    private void add(ItemStack stack, long multiplier, int depth) {
        if (stack.isEmpty() || incomplete) return;
        if (depth > 8 || ++visited > 65536 || multiplier > Integer.MAX_VALUE) {
            incomplete = true;
            return;
        }
        long count = multiplier * stack.getCount();
        counts.merge(key(stack), count, Long::sum);
        var box = stack.get(DataComponentTypes.CONTAINER);
        if (box != null) for (var child : box.iterateNonEmpty()) add(child, count, depth + 1);
        var bundle = stack.get(DataComponentTypes.BUNDLE_CONTENTS);
        if (bundle != null) for (var child : bundle.iterate()) add(child, count, depth + 1);
    }
}
