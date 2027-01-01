package ch.endte.syncmatica.material.client;

import ch.endte.syncmatica.data.ServerPlacement;
import ch.endte.syncmatica.material.Supplies;
import fi.dy.masa.litematica.data.DataManager;
import fi.dy.masa.litematica.schematic.container.LitematicaBlockStateContainer;
import fi.dy.masa.litematica.schematic.placement.SchematicPlacement;
import fi.dy.masa.litematica.util.PositionUtils;
import fi.dy.masa.malilib.util.LayerMode;
import it.unimi.dsi.fastutil.longs.*;
import java.util.*;
import net.minecraft.block.BlockState;
import net.minecraft.block.enums.SlabType;
import net.minecraft.client.MinecraftClient;
import net.minecraft.client.world.ClientWorld;
import net.minecraft.component.DataComponentTypes;
import net.minecraft.item.ItemStack;
import net.minecraft.nbt.NbtCompound;
import net.minecraft.state.property.Properties;
import net.minecraft.text.Text;
import net.minecraft.util.Nameable;
import net.minecraft.util.math.*;
import net.minecraft.world.World;
import net.minecraft.world.chunk.WorldChunk;

/** Per-client observations. No server queries, tickets or repeated scans of unchanged chunks. */
public final class BuildProgress {
    record Range(Direction.Axis axis,int min,int max) {
        static Range current() {
            var r = DataManager.getRenderLayerRange();
            return r.getLayerMode()==LayerMode.ALL ? null : new Range(r.getAxis(),r.getLayerMin(),r.getLayerMax());
        }
        String label() { return axis.asString().toUpperCase(Locale.ROOT)+" "+min+(min==max ? "" : "…"+max); }
    }
    private record Region(String name, LayerGeometry geometry, LitematicaBlockStateContainer blocks,
                          Map<BlockPos,NbtCompound> entities) {
        @Override public int hashCode() { return Objects.hash(name, geometry, System.identityHashCode(blocks)); }
    }
    private record View(UUID placement, UUID hash, Range range, List<Region> regions) {}
    private record Slice(Region region, LayerGeometry.Bounds bounds) {}
    private static final Map<View,BuildProgress> cache = new LinkedHashMap<>(4,0.75f,true);
    private static ClientWorld world;
    private static final BuildProgress[] EMPTY = new BuildProgress[0];
    private static BuildProgress[] scans = EMPTY;

    static void clear() { cache.clear(); scans=EMPTY; world = null; }

    public static void changed(World source, long key) {
        if (source != world || cache.isEmpty()) return;
        for (var scan : scans) {
            if (!scan.parts.containsKey(key)) continue;
            scan.edits.remove(key);
            scan.dirty.add(key);
        }
    }

    public static void edited(World source, long key, BlockPos pos, BlockState before, BlockState after) {
        if (source!=world || before==null || before==after) return;
        if (before.isOf(after.getBlock()) && !before.contains(Properties.SLAB_TYPE)
            && !before.contains(Properties.DOUBLE_BLOCK_HALF) && !before.contains(Properties.BED_PART)) {
            // Ignore redstone clock pulses, changes of facing, etc.
            boolean differs=false;
            for (int i=0; i<QUANTITIES.size(); ++i) {
                var p=QUANTITIES.get(i);
                if (before.contains(p) && !before.get(p).equals(after.get(p))) { differs=true; break; }
            }
            if (!differs) return;
        }
        for (var scan : scans) scan.note(key,pos,before);
    }

    // A full invalidation always wins over pending edits, including chunk reloads and overlapping regions.
    private void note(long changedKey, BlockPos at, BlockState before) {
        var list=parts.get(changedKey);
        if (list==null) return;
        if (list.size()!=1) {
            if (dirty.contains(changedKey)) return;
            for (int i=0;i<list.size();i++) {
                if (list.get(i).bounds.contains(at)) { dirty.add(changedKey); break; }
            }
            return;
        }
        if (!list.getFirst().bounds.contains(at)) return;
        var changes=edits.get(changedKey);
        if (changes==null) {
            if (dirty.contains(changedKey) || queue.contains(changedKey)) return;
            dirty.add(changedKey);
            if ((slices!=null && key==changedKey) || !built.containsKey(changedKey) || edits.size()>=16) return;
            changes=new PlacementEdits();
            edits.put(changedKey,changes);
        }
        if (!changes.record(at.asLong(),before)) edits.remove(changedKey);
    }

    static BuildProgress open(ServerPlacement server, SchematicPlacement local, Range range, MinecraftClient mc) {
        if (world != mc.world) { clear(); world = mc.world; }
        var regions = new ArrayList<Region>();
        var file = local.getSchematic();
        local.getEnabledRelativeSubRegionPlacements().forEach((name, sub) -> {
            if (range != null && !sub.isRenderingEnabled()) return;
            var blocks = file.getSubRegionContainer(name);
            if (blocks == null) return;
            var anchor = local.getOrigin().add(PositionUtils.getTransformedBlockPos(sub.getPos(),local.getMirror(),local.getRotation()));
            var dx = PositionUtils.getTransformedPlacementPosition(new BlockPos(1,0,0),local,sub);
            var dz = PositionUtils.getTransformedPlacementPosition(new BlockPos(0,0,1),local,sub);
            var geom = LayerGeometry.of(anchor,file.getAreaSize(name),dx,dz);
            regions.add(new Region(name,geom,blocks,file.getBlockEntityMapForRegion(name)));
        });
        var view = new View(server.getId(),server.getHash(),range,regions);
        var result = cache.computeIfAbsent(view,BuildProgress::new);
        while (cache.size()>4) cache.remove(cache.keySet().iterator().next());
        scans=cache.values().toArray(EMPTY);
        return result;
    }

    private final Long2ObjectMap<List<Slice>> parts = new Long2ObjectLinkedOpenHashMap<>();
    private final LongLinkedOpenHashSet queue = new LongLinkedOpenHashSet();
    private final LongLinkedOpenHashSet dirty = new LongLinkedOpenHashSet();
    private final Long2ObjectMap<Requirements> built = new Long2ObjectOpenHashMap<>();
    private final Long2ObjectMap<PlacementEdits> edits = new Long2ObjectOpenHashMap<>(4);
    private boolean recount;
    private final Requirements layerDemand;
    final Range range;
    Requirements needs;
    Supplies placed = new Supplies();
    private boolean initial = true;
    private int index, x, y, z;
    private long key;
    private List<Slice> slices;
    private WorldChunk chunk;
    private Requirements batch;
    private boolean countLayer;
    private final BlockPos.Mutable pos = new BlockPos.Mutable(), localPos = new BlockPos.Mutable();
    private final LongOpenHashSet credited = new LongOpenHashSet();

    private BuildProgress(View view) {
        range = view.range;
        layerDemand = range == null ? null : new Requirements();
        int count = 0;
        for (var region : view.regions) {
            var b = region.geometry.bounds();
            if (range != null) b = b.clip(range.axis,range.min,range.max);
            if (b.empty()) continue;
            for (int cx=b.x0()>>4; cx<=b.x1()>>4; cx++)
                for (int cz=b.z0()>>4; cz<=b.z1()>>4; cz++) {
                    if (++count>16384) throw new IllegalArgumentException("too many region chunks");
                    var cut = b.clip(Direction.Axis.X,cx*16,cx*16+15).clip(Direction.Axis.Z,cz*16,cz*16+15);
                    parts.computeIfAbsent(ChunkPos.toLong(cx,cz), k -> new ArrayList<>()).add(new Slice(region,cut));
                }
        }
        dirty.addAll(parts.keySet());
    }

    boolean pending() { return busy() || !dirty.isEmpty(); }
    boolean busy() { return initial || recount || !queue.isEmpty() || slices!=null; }
    int unseen() { return parts.size()-built.size(); }

    private void startSlice() {
        var b = slices.get(index).bounds;
        x=b.x0(); y=b.y0(); z=b.z0();
    }

    // At most 16k positions or roughly one millisecond per tick while the list is open.
    boolean advance(MinecraftClient mc) {
        if (!pending()) return false;
        if (queue.isEmpty() && slices==null) { queue.addAll(dirty); dirty.clear(); }
        long until = System.nanoTime()+1_000_000L;
        for (int i=0; i<16384; i++) {
            if ((i&255)==0 && System.nanoTime()>=until) return false;
            if (slices==null) {
                if (queue.isEmpty()) break;
                key = queue.removeFirstLong();
                chunk = world.getChunkManager().getWorldChunk(ChunkPos.getPackedX(key),ChunkPos.getPackedZ(key));
                var changes=edits.remove(key);
                countLayer = layerDemand!=null && !layerDemand.done && !counted.contains(key);
                if (chunk==null && !countLayer) continue;
                if (changes!=null && chunk!=null && !countLayer) {
                    var region=parts.get(key).getFirst().region;
                    var result=changes.apply(built.get(key).blocks, at -> {
                        region.geometry.local(at.getX(),at.getY(),at.getZ(),localPos);
                        return region.blocks.get(localPos.getX(),localPos.getY(),localPos.getZ());
                    },chunk::getBlockState,pos);
                    if (result!=PlacementEdits.Result.RESCAN) {
                        if (result==PlacementEdits.Result.CHANGED) recount=true;
                        chunk=null;
                        i+=changes.size();
                        if (!queue.isEmpty() && System.nanoTime()>=until) return false;
                        continue;
                    }
                }
                slices = parts.get(key);
                index=0;
                batch = new Requirements();
                credited.clear();
                startSlice();
            }
            var slice = slices.get(index);
            var b = slice.bounds;
            var region = slice.region;
            region.geometry.local(x,y,z,localPos);
            var state = region.blocks.get(localPos.getX(),localPos.getY(),localPos.getZ());
            if (!state.isAir()) visit(region,state,mc);
            if (++x>b.x1()) {
                x=b.x0();
                if (++z>b.z1()) {
                    z=b.z0();
                    if (++y>b.y1()) {
                        if (++index<slices.size()) startSlice();
                        else {
                            if (countLayer) counted.add(key);
                            if (chunk!=null) {
                                var old=built.put(key,batch);
                                if (old==null || !old.blocks.equals(batch.blocks)
                                    || !old.demand.counts.equals(batch.demand.counts)) recount=true;
                            }
                            slices=null; chunk=null; batch=null;
                        }
                    }
                }
            }
        }
        if (slices!=null || !queue.isEmpty()) return false;
        if (layerDemand!=null && !layerDemand.done) {
            layerDemand.finish(mc);
            needs=layerDemand;
            counted.clear();
        }
        if (!initial && !recount) return false;
        recount=false;
        var combined = new Requirements();
        for (var part : built.values()) combined.merge(part);
        combined.finish(mc);
        placed = combined.demand;
        initial = false;
        return true;
    }
    private final LongSet counted = new LongOpenHashSet();

    private void visit(Region region, BlockState expected, MinecraftClient mc) {
        var nbt = expected.hasBlockEntity() && region.entities!=null ? region.entities.get(localPos) : null;
        ItemStack named = null;
        if (nbt!=null) {
            if (countLayer) layerDemand.contents(nbt,mc);
            if (nbt.contains("CustomName")) {
                try {
                    var label = Text.Serialization.fromJson(nbt.getString("CustomName"),world.getRegistryManager());
                    var stack = new ItemStack(expected.getBlock());
                    if (label!=null && !stack.isEmpty()) {
                        stack.set(DataComponentTypes.CUSTOM_NAME,label);
                        named=stack;
                    }
                } catch (RuntimeException ex) { if (countLayer) layerDemand.unreadable++; }
            }
        }
        if (countLayer) {
            if (named!=null) layerDemand.demand.add(named);
            else layerDemand.blocks.addTo(expected,1);
        }
        if (chunk==null || world.isOutOfHeightLimit(y)) return;
        pos.set(x,y,z);
        var actual = chunk.getBlockState(pos);
        if (!actual.isOf(expected.getBlock())) return;
        if (slices.size()>1 && !credited.add(pos.asLong())) return;
        if (named!=null) {
            if (chunk.getBlockEntity(pos) instanceof Nameable name && named.getName().equals(name.getCustomName()))
                batch.demand.add(named);
            return;
        }
        var credit = credit(expected,actual);
        if (credit!=null) batch.blocks.addTo(credit,1);
    }

    // Facing, power and connection states do not change the material consumed.
    static BlockState credit(BlockState expected, BlockState actual) {
        if (!actual.isOf(expected.getBlock())) return null;
        if (actual==expected) return expected;
        if (expected.contains(Properties.DOUBLE_BLOCK_HALF) &&
            expected.get(Properties.DOUBLE_BLOCK_HALF)!=actual.get(Properties.DOUBLE_BLOCK_HALF)) return null;
        if (expected.contains(Properties.BED_PART) && expected.get(Properties.BED_PART)!=actual.get(Properties.BED_PART)) return null;
        if (expected.contains(Properties.SLAB_TYPE) && expected.get(Properties.SLAB_TYPE)==SlabType.DOUBLE) return actual;
        for (var prop : QUANTITIES) {
            if (expected.contains(prop) && actual.get(prop)<expected.get(prop)) return actual;
        }
        return expected;
    }
    private static final List<net.minecraft.state.property.IntProperty> QUANTITIES = List.of(
        Properties.LAYERS,Properties.CANDLES,Properties.PICKLES,Properties.EGGS,Properties.FLOWER_AMOUNT);
}
