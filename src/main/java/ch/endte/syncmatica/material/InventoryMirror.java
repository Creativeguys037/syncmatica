package ch.endte.syncmatica.material;

import net.minecraft.inventory.Inventory;
import net.minecraft.item.ItemStack;

/** Compare stack values, including counts and components. A reference alone misses in-place edits. */
public final class InventoryMirror {
    private ItemStack[] last;

    public boolean changed(Inventory inventory) {
        int size = inventory.size();
        boolean reset = last == null || size != last.length;
        if (reset) last = new ItemStack[size];
        boolean changed = reset;
        for (int i = 0; i < size; i++) {
            ItemStack stack = inventory.getStack(i);
            if (reset || !ItemStack.areEqual(last[i],stack)) {
                last[i] = stack.copy();
                changed = true;
            }
        }
        return changed;
    }
}
