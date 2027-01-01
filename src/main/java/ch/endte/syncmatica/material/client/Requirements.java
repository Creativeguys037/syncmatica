package ch.endte.syncmatica.material.client;

import ch.endte.syncmatica.data.ServerPlacement;
import ch.endte.syncmatica.litematica.LitematicManager;
import ch.endte.syncmatica.material.Supplies;
import fi.dy.masa.litematica.data.SchematicHolder;
import fi.dy.masa.litematica.materials.MaterialListUtils;
import fi.dy.masa.litematica.schematic.LitematicaSchematic;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.block.BlockState;
import net.minecraft.client.MinecraftClient;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.*;
import net.minecraft.text.Text;
import java.util.*;

/** Count block states in slices, then use the installed Litematica material conversion rules. */
final class Requirements {
    final Supplies demand = new Supplies();
    final Object2IntOpenHashMap<BlockState> blocks = new Object2IntOpenHashMap<>();
    final LitematicaSchematic schematic;
    final Deque<String> regions;
    private int x,y,z;
    boolean done;
    int unreadable;

    Requirements() {
        schematic = null;
        regions = new ArrayDeque<>();
    }

    void merge(Requirements part) {
        part.blocks.object2IntEntrySet().forEach(e -> blocks.addTo(e.getKey(),e.getIntValue()));
        part.demand.counts.forEach((key,n) -> demand.counts.merge(key,n,Long::sum));
        demand.incomplete |= part.demand.incomplete;
        unreadable += part.unreadable;
    }

    // Only the palette counts are converted on the client, preserving Litematica's build-item rules.
    Requirements(ServerPlacement placement, NbtCompound index, MinecraftClient mc) {
        schematic = null;
        regions = new ArrayDeque<>();
        var local = LitematicManager.getInstance().schematicFromSyncmatic(placement);
        var enabled = local == null ? index.getKeys() : local.getEnabledRelativeSubRegionPlacements().keySet();
        for (String name : enabled) {
            if (!index.contains(name)) throw new IllegalArgumentException("Missing region " + name);
            var summary = index.getCompound(name);
            int[] counts = summary.getIntArray("Counts");
            var palette = summary.getList("Palette", NbtElement.COMPOUND_TYPE);
            if (counts.length != palette.size()) throw new IllegalArgumentException("Invalid palette");
            for (var row : summary.getList("Named", NbtElement.COMPOUND_TYPE)) {
                var tag = (NbtCompound)row;
                int slot = tag.getInt("Slot");
                try {
                    var state = state(palette, slot);
                    var named = new ItemStack(state.getBlock());
                    var label = Text.Serialization.fromJson(tag.getString("Name"),mc.world.getRegistryManager());
                    if (!named.isEmpty() && label != null && counts[slot]>0) {
                        named.set(DataComponentTypes.CUSTOM_NAME,label);
                        demand.add(named);
                        counts[slot]--;
                    }
                } catch (RuntimeException ex) { unreadable++; }
            }
            for (int i=0; i<counts.length; i++) {
                if (counts[i] > 0) blocks.addTo(state(palette,i),counts[i]);
            }
            for (var row : summary.getList("Items",NbtElement.COMPOUND_TYPE)) {
                var tag = (NbtCompound)row;
                try {
                    var stack = ItemStack.fromNbt(mc.world.getRegistryManager(),tag.getCompound("Item"));
                    if (stack.isPresent()) demand.add(stack.get(),tag.getLong("Total"));
                    else unreadable++;
                } catch (RuntimeException ex) { unreadable++; }
            }
        }
        finish(mc);
    }

    private static BlockState state(NbtList palette, int i) {
        return NbtHelper.toBlockState(net.minecraft.registry.Registries.BLOCK.getReadOnlyWrapper(),palette.getCompound(i));
    }

    Requirements(ServerPlacement placement) {
        var manager = LitematicManager.getInstance();
        var local = manager.schematicFromSyncmatic(placement);
        if (local != null) {
            schematic = local.getSchematic();
            regions = new ArrayDeque<>(local.getEnabledRelativeSubRegionPlacements().keySet());
        } else {
            var files = manager.getActiveContext().getFileStorage();
            if (!files.getLocalState(placement).isLocalFileReady()) throw new IllegalStateException("请先在共享投影列表下载此投影");
            schematic = SchematicHolder.getInstance().getOrLoad(files.getLocalLitematic(placement).toFile());
            if (schematic == null) throw new IllegalStateException("无法读取投影文件");
            regions = new ArrayDeque<>(schematic.getAreas().keySet());
        }
    }

    void advance(MinecraftClient mc) {
        int budget = 180000;
        while (!regions.isEmpty() && budget > 0) {
            var name = regions.peek();
            var container = schematic.getSubRegionContainer(name);
            if (container == null) {
                regions.remove();
                continue;
            }
            var size = container.getSize();
            while (y < size.getY() && budget-- > 0) {
                blocks.addTo(container.get(x,y,z),1);
                if (++x == size.getX()) {
                    x = 0;
                    if (++z == size.getZ()) { z = 0; y++; }
                }
            }
            if (y < size.getY()) return;
            x = y = z = 0;
            var entities = schematic.getBlockEntityMapForRegion(regions.remove());
            if (entities == null) continue;
            entities.forEach((pos, nbt) -> {
                contents(nbt, mc);
                if (nbt.contains("CustomName", NbtElement.STRING_TYPE)) {
                    try {
                        var state = container.get(pos.getX(), pos.getY(), pos.getZ());
                        var named = new ItemStack(state.getBlock());
                        var label = Text.Serialization.fromJson(nbt.getString("CustomName"), mc.world.getRegistryManager());
                        if (!named.isEmpty() && label != null && blocks.getInt(state) > 0) {
                            named.set(DataComponentTypes.CUSTOM_NAME, label);
                            blocks.addTo(state,-1);
                            demand.add(named);
                        }
                    } catch (RuntimeException ex) { unreadable++; }
                }
            });
        }
        if (!regions.isEmpty()) return;
        finish(mc);
    }

    void finish(MinecraftClient mc) {
        blocks.object2IntEntrySet().removeIf(entry -> entry.getIntValue() == 0);
        for (var row : MaterialListUtils.getMaterialList(blocks, blocks, new Object2IntOpenHashMap<>(), mc.player)) {
            if (!row.getStack().isEmpty()) demand.counts.merge(Supplies.key(row.getStack()), (long)row.getCountTotal(), Long::sum);
        }
        blocks.clear();
        done = true;
    }

    void contents(NbtCompound nbt, MinecraftClient mc) {
        for (var item : nbt.getList("Items", NbtElement.COMPOUND_TYPE)) decode(item, mc);
        for (String key : List.of("Item", "RecordItem", "Book", "book", "item")) {
            if (nbt.contains(key, NbtElement.COMPOUND_TYPE)) decode(nbt.getCompound(key), mc);
        }
    }

    private void decode(NbtElement tag, MinecraftClient mc) {
        if (tag instanceof NbtCompound data && data.isEmpty()) return;
        try {
            var stack = ItemStack.fromNbt(mc.world.getRegistryManager(), tag);
            if (stack.isEmpty()) unreadable++;
            else demand.add(stack.get());
        } catch (RuntimeException ex) { unreadable++; }
    }
}
