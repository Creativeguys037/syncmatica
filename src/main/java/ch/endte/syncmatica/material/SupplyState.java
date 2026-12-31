package ch.endte.syncmatica.material;

import java.util.*;
import net.minecraft.nbt.*;
import net.minecraft.item.ItemStack;
import net.minecraft.inventory.Inventory;
import net.minecraft.registry.RegistryWrapper;
import net.minecraft.server.MinecraftServer;
import net.minecraft.util.Identifier;
import net.minecraft.util.math.BlockPos;
import net.minecraft.world.PersistentState;

/** Persist material totals, never slot layout or player inventory. Missing differs from known empty. */
final class SupplyState extends PersistentState {
    record Point(UUID placement, Identifier dimension, BlockPos pos) {}
    record Owner(UUID uuid, String name, Identifier block) {}
    final Map<Point, Owner> marks = new LinkedHashMap<>();
    final Map<Point, Supplies> snapshots = new HashMap<>();

    void capture(Point point, Inventory inventory) {
        var now = new Supplies();
        now.inventory(inventory);
        var before = snapshots.get(point);
        if (before == null || now.incomplete != before.incomplete || !now.counts.equals(before.counts)) {
            snapshots.put(point, now);
            markDirty();
        }
    }

    Supplies total(UUID placement) {
        var result = new Supplies();
        for (var point : marks.keySet()) {
            if (!point.placement().equals(placement)) continue;
            var snapshot = snapshots.get(point);
            if (snapshot == null) continue;
            result.incomplete |= snapshot.incomplete;
            snapshot.counts.forEach((key, n) -> result.counts.merge(key, n, Long::sum));
        }
        return result;
    }
    private static final Type<SupplyState> TYPE = new Type<>(SupplyState::new, SupplyState::read, null);

    static SupplyState get(MinecraftServer server) {
        return server.getOverworld().getPersistentStateManager().getOrCreate(TYPE, "syncmatica_supplies");
    }

    static SupplyState read(NbtCompound root, RegistryWrapper.WrapperLookup registries) {
        var state = new SupplyState();
        var list = root.getList("Containers", NbtElement.COMPOUND_TYPE);
        for (int i=0; i<list.size() && state.marks.size()<512; i++) {
            var tag = list.getCompound(i);
            if (!tag.containsUuid("Placement") || !tag.containsUuid("Owner")) continue;
            var dim = Identifier.tryParse(tag.getString("Dimension"));
            var block = Identifier.tryParse(tag.getString("Block"));
            if (dim == null || block == null) continue;
            var point = new Point(tag.getUuid("Placement"), dim, BlockPos.fromLong(tag.getLong("Pos")));
            state.marks.put(point, new Owner(tag.getUuid("Owner"), tag.getString("Name"), block));
            if (!tag.contains("Totals", NbtElement.LIST_TYPE)) continue;
            var total = new Supplies();
            total.incomplete = tag.getBoolean("Partial");
            var rows = tag.getList("Totals", NbtElement.COMPOUND_TYPE);
            for (int j = 0; j < rows.size(); j++) {
                var row = rows.getCompound(j);
                try {
                    var stack = ItemStack.fromNbt(registries, row.getCompound("Icon"));
                    long n = row.getLong("Count");
                    if (stack.isPresent() && n > 0) total.counts.put(Supplies.key(stack.get()), n);
                    else total.incomplete = true;
                } catch (RuntimeException ex) { total.incomplete = true; }
            }
            state.snapshots.put(point, total);
        }
        return state;
    }

    @Override public NbtCompound writeNbt(NbtCompound root, RegistryWrapper.WrapperLookup registries) {
        var list = new NbtList();
        marks.forEach((point, owner) -> {
            var tag = new NbtCompound();
            tag.putUuid("Placement", point.placement);
            tag.putString("Dimension", point.dimension.toString());
            tag.putLong("Pos", point.pos.asLong());
            tag.putUuid("Owner", owner.uuid);
            tag.putString("Name", owner.name);
            tag.putString("Block", owner.block.toString());
            var snapshot = snapshots.get(point);
            if (snapshot != null) {
                var rows = new NbtList();
                tag.putBoolean("Partial", snapshot.incomplete);
                snapshot.counts.forEach((key, count) -> {
                    var row = new NbtCompound();
                    try {
                        row.put("Icon", key.icon().encode(registries));
                        row.putLong("Count", count);
                        rows.add(row);
                    } catch (RuntimeException ex) { tag.putBoolean("Partial", true); }
                });
                tag.put("Totals", rows);
            }
            list.add(tag);
        });
        root.put("Containers", list);
        return root;
    }
}
