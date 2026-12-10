package com.graham.startbuild;

import net.minecraft.core.BlockPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.LilyPadBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

import java.lang.reflect.Method;
import java.util.Map;

/**
 * A dense, read-once copy of a Litematica schematic: one BlockState per cell.
 *
 * Read through Litematica (so every format/version Litematica understands works) but WITHOUT creating
 * a placement - a placement renders Litematica's ghost overlay, which would end up on camera.
 *
 * Index order is (y * sizeZ + z) * sizeX + x, the same as the .litematic bit stream and the Node tools.
 */
final class SchematicModel {

    final int sizeX;
    final int sizeY;
    final int sizeZ;
    final BlockState[] states;
    int solidCount;
    /**
     * The layer whose top is level with the ground around the build (see {@link #fitToGround}): the build
     * goes in at origin y = ground - groundLayer. -1 = its bottom layer stands on the ground.
     */
    int groundLayer = -1;

    private SchematicModel(int sx, int sy, int sz) {
        this.sizeX = sx;
        this.sizeY = sy;
        this.sizeZ = sz;
        this.states = new BlockState[sx * sy * sz];
    }

    /** An empty model to fill in by hand (terraforming targets); null cells mean "leave as it is". */
    static SchematicModel blank(int sx, int sy, int sz) {
        return new SchematicModel(sx, sy, sz);
    }

    int index(int x, int y, int z) {
        return (y * sizeZ + z) * sizeX + x;
    }

    boolean inside(int x, int y, int z) {
        return x >= 0 && y >= 0 && z >= 0 && x < sizeX && y < sizeY && z < sizeZ;
    }

    /** @return the wanted state (never null; air outside the schematic). */
    BlockState at(int x, int y, int z) {
        if (!inside(x, y, z)) {
            return Blocks.AIR.defaultBlockState();
        }
        BlockState s = states[index(x, y, z)];
        return (s == null) ? Blocks.AIR.defaultBlockState() : s;
    }

    /**
     * Reads every cell of a LitematicaSchematic.
     *
     * Litematica stores each region with an origin and a size that may be NEGATIVE on any axis (the size
     * is "from the origin corner towards the other corner"), so each region's minimum corner is computed
     * rather than assumed to be its origin.
     */
    static SchematicModel read(Object schematic) {
        if (schematic == null) {
            return null;
        }
        try {
            Vec3i total = LitematicaBridge.sizeOf(schematic);
            if (total == null) {
                return null;
            }
            int sx = Math.abs(total.getX());
            int sy = Math.abs(total.getY());
            int sz = Math.abs(total.getZ());
            if (sx <= 0 || sy <= 0 || sz <= 0 || (long) sx * sy * sz > 64L * 1024 * 1024) {
                return null;
            }
            SchematicModel model = new SchematicModel(sx, sy, sz);
            Class<?> cls = schematic.getClass();
            Object areasObj = Reflect.method(cls, "getAreaPositions").invoke(schematic);
            if (!(areasObj instanceof Map<?, ?> areas) || areas.isEmpty()) {
                return null;
            }
            Method getSize = Reflect.method(cls, "getAreaSize", String.class);
            Method getContainer = Reflect.method(cls, "getSubRegionContainer", String.class);

            // The enclosing box's minimum corner, relative to which cells are indexed.
            int minX = Integer.MAX_VALUE, minY = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE;
            for (Map.Entry<?, ?> e : areas.entrySet()) {
                if (!(e.getKey() instanceof String name) || !(e.getValue() instanceof BlockPos pos)) continue;
                Object so = getSize.invoke(schematic, name);
                if (!(so instanceof BlockPos size)) continue;
                minX = Math.min(minX, regionMin(pos.getX(), size.getX()));
                minY = Math.min(minY, regionMin(pos.getY(), size.getY()));
                minZ = Math.min(minZ, regionMin(pos.getZ(), size.getZ()));
            }

            for (Map.Entry<?, ?> e : areas.entrySet()) {
                if (!(e.getKey() instanceof String name) || !(e.getValue() instanceof BlockPos pos)) continue;
                Object so = getSize.invoke(schematic, name);
                if (!(so instanceof BlockPos size)) continue;
                Object container = getContainer.invoke(schematic, name);
                if (container == null) continue;
                Method get = Reflect.method(container.getClass(), "get", int.class, int.class, int.class);
                int ax = Math.abs(size.getX()), ay = Math.abs(size.getY()), az = Math.abs(size.getZ());
                int ox = regionMin(pos.getX(), size.getX()) - minX;
                int oy = regionMin(pos.getY(), size.getY()) - minY;
                int oz = regionMin(pos.getZ(), size.getZ()) - minZ;
                for (int ly = 0; ly < ay; ly++) {
                    for (int lz = 0; lz < az; lz++) {
                        for (int lx = 0; lx < ax; lx++) {
                            Object st = get.invoke(container, lx, ly, lz);
                            if (!(st instanceof BlockState bs) || bs.isAir()) continue;
                            int x = ox + lx, y = oy + ly, z = oz + lz;
                            if (!model.inside(x, y, z)) continue;
                            model.states[model.index(x, y, z)] = bs;
                            model.solidCount++;
                        }
                    }
                }
            }
            SchematicModel fitted = model.withoutEmptyBottom();
            fitted.fitToGround();
            return fitted;
        } catch (Throwable t) {
            StartBuildMod.LOGGER.warn("[StartBuild] schematic read failed: {}", Reflect.describe(t));
            return null;
        }
    }

    /**
     * Drops empty layers at the bottom of the box. Some downloaded schematics carry air below the build: the
     * site finder takes the footprint from the bottom two layers, found none, and every search came back with
     * "0 site(s)" (Jigglypuff, Sugar_Skull_60, sylveon were skipped) - and the build would have floated.
     */
    private SchematicModel withoutEmptyBottom() {
        int empty = 0;
        outer:
        for (; empty < sizeY - 1; empty++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    if (states[index(x, empty, z)] != null) break outer;
                }
            }
        }
        if (empty == 0) return this;
        SchematicModel t = new SchematicModel(sizeX, sizeY - empty, sizeZ);
        System.arraycopy(states, empty * sizeZ * sizeX, t.states, 0, t.states.length);
        t.solidCount = solidCount;
        StartBuildMod.LOGGER.info("[StartBuild] schematic: {} empty layer(s) below the build dropped", empty);
        return t;
    }

    /**
     * Sets the build into the land instead of on top of it (owner, 2026-11-09: builds were going up one or two
     * blocks above the ground; they must start flush with it). Most downloaded houses stand on a display base:
     * a full layer of concrete under everything, often with a stone plinth or a slab of the creator's own
     * grass on top. So:
     *  - the concrete of a bottom layer that is mostly concrete and covers most of the box is left out (it is
     *    a showcase floor, not part of the build - statues made OF concrete never cover the box like that);
     *  - {@link #groundLayer} is then picked by {@link #groundLayer(int, int[], int[], int)}.
     * The origin keeps meaning the schematic's corner, so the verify tools still line up.
     */
    private void fitToGround() {
        int area = sizeX * sizeZ, solid0 = 0, concrete0 = 0;
        for (int i = 0; i < area; i++) {
            BlockState s = states[i];
            if (s == null) continue;
            solid0++;
            if (concrete(s)) concrete0++;
        }
        if (sizeY > 1 && solid0 * 10 >= area * 6 && concrete0 * 10 >= solid0 * 3) {
            for (int i = 0; i < area; i++) if (states[i] != null && concrete(states[i])) states[i] = null;
            solidCount -= concrete0;
            StartBuildMod.LOGGER.info("[StartBuild] schematic: display base left out ({} concrete blocks in the bottom layer)", concrete0);
        }
        int layers = Math.min(sizeY, 12);
        int[] solid = new int[layers], earth = new int[layers];
        int door = -1;
        for (int y = 0; y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    BlockState s = states[index(x, y, z)];
                    if (s == null) continue;
                    if (y < layers) {
                        solid[y]++;
                        if (landscape(s)) earth[y]++;
                    }
                    if (door < 0 && s.getBlock() instanceof DoorBlock
                            && s.getValue(DoorBlock.HALF) == DoubleBlockHalf.LOWER) door = y;
                }
            }
            if (door >= 0 && y >= layers) break;
        }
        groundLayer = groundLayer(area, solid, earth, door);
        if (groundLayer >= 0) StartBuildMod.LOGGER.info("[StartBuild] schematic: layer {} goes level with the ground (door at {})", groundLayer, door);
        dropSunkenPlants();
    }

    /**
     * Where the creator's own land slopes down below the ground layer, the site is levelled over it - so a flower
     * or grass tuft down there would be planted in a one-block pit (OvergrownTavern: dozens of holes in the lawn).
     */
    private void dropSunkenPlants() {
        int dropped = 0;
        for (int y = 0; y <= groundLayer && y < sizeY; y++) {
            for (int z = 0; z < sizeZ; z++) {
                for (int x = 0; x < sizeX; x++) {
                    BlockState s = states[index(x, y, z)];
                    if (s == null || !landPlant(s)) continue;
                    states[index(x, y, z)] = null;
                    dropped++;
                    if (s.getBlock() instanceof DoublePlantBlock && y + 1 < sizeY) {
                        BlockState above = states[index(x, y + 1, z)];
                        if (above != null && above.is(s.getBlock())) {
                            states[index(x, y + 1, z)] = null;
                            dropped++;
                        }
                    }
                }
            }
        }
        solidCount -= dropped;
        if (dropped > 0) StartBuildMod.LOGGER.info("[StartBuild] schematic: {} plant(s) below the ground level left out", dropped);
    }

    /**
     * On a snowy site the build's own land (the creator's grass / dirt around the house) gets a snow layer, placed
     * by the character like any other block - Snowdrop_House stood on a bare green disc in a snowfield. Only open
     * ground near the ground layer with nothing of the build above it (not under eaves, not a roof garden).
     * @return how many snow layers were added
     */
    int snowOverOwnGround() {
        int added = 0, maxY = Math.min(sizeY - 2, Math.max(groundLayer, 0) + 2);
        for (int z = 0; z < sizeZ; z++) {
            for (int x = 0; x < sizeX; x++) {
                for (int y = maxY; y >= 0; y--) {
                    BlockState s = states[index(x, y, z)];
                    if (s == null) continue;
                    if (snowable(s) && openAbove(x, y, z)) {
                        states[index(x, y + 1, z)] = Blocks.SNOW.defaultBlockState();
                        added++;
                    }
                    break;                                  // only the column's top block below maxY
                }
            }
        }
        solidCount += added;
        return added;
    }

    private boolean openAbove(int x, int y, int z) {
        for (int yy = y + 1; yy < sizeY; yy++) if (states[index(x, yy, z)] != null) return false;
        return true;
    }

    private static boolean snowable(BlockState s) {
        return s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.PODZOL)
                || s.is(Blocks.ROOTED_DIRT) || s.is(Blocks.MYCELIUM);
    }

    private static boolean landPlant(BlockState s) {
        return s.getBlock() instanceof VegetationBlock && !(s.getBlock() instanceof LilyPadBlock) && s.getFluidState().isEmpty();
    }

    /**
     * Which layer's top goes level with the ground - pure arithmetic, unit-tested. In order:
     *  1. the build brings its own ground (layers from the bottom that are mostly grass / dirt / its pond,
     *     covering a good part of the box): the top of that is the ground; or its land is a wide slab further
     *     up with a cellar under it: the top of that slab;
     *  2. a door with a plinth or foundation under its floor (every layer below the floor covers half the
     *     box): the floor goes level with the ground and the plinth into it (at most 5 layers down);
     *  3. a door on the lowest layer: that floor is level with the ground (not a step up onto it);
     *  4. else the lowest layer stands on the ground (statues, a fallen log house, ships): -1 below it.
     *
     * @param solid blocks per layer (after the display base is left out), from the bottom
     * @param earth of those, grass / dirt / sand / water - the creator's landscaping
     * @param door  layer of the lowest door's lower half, or -1
     */
    static int groundLayer(int area, int[] solid, int[] earth, int door) {
        int first = 0;
        while (first < solid.length && solid[first] == 0) first++;
        if (first >= solid.length) return -1;
        int terrainTop = -1;
        for (int y = first; y < solid.length; y++) {
            if (solid[y] * 10 >= area * 3 && earth[y] * 10 >= solid[y] * 4) terrainTop = y;
            else break;
        }
        if (terrainTop >= 0) return terrainTop;
        // 1b. the build's own land sits on a full slab with a cellar / mine below it (Flower_Cottage_Dio_Shera:
        //     six layers of cellar, a stone slab, then grass over the whole box). Taking the cellar floor as the
        //     ground left the whole slab standing out of the land as a platform with cliff edges. The land is the
        //     highest wide, mostly-earth layer resting on another wide layer (a snowy roof rests on an attic).
        for (int y = solid.length - 1; y > first; y--) {
            if (solid[y] * 10 >= area * 6 && earth[y] * 10 >= solid[y] * 4 && solid[y - 1] * 10 >= area * 6) return y;
        }
        int floor = door - 1;
        if (floor >= first && floor - first <= 4) {
            boolean plinth = true;
            for (int y = first; y < floor; y++) plinth &= solid[y] * 2 >= area;
            if (plinth) return floor;
        }
        return first - 1;
    }

    private static boolean concrete(BlockState s) {
        return s.getBlock().toString().endsWith("_concrete}");
    }

    private static boolean landscape(BlockState s) {
        return s.is(Blocks.GRASS_BLOCK) || s.is(Blocks.DIRT) || s.is(Blocks.COARSE_DIRT) || s.is(Blocks.ROOTED_DIRT)
                || s.is(Blocks.PODZOL) || s.is(Blocks.MYCELIUM) || s.is(Blocks.MOSS_BLOCK) || s.is(Blocks.MUD)
                || s.is(Blocks.SAND) || s.is(Blocks.RED_SAND) || s.is(Blocks.GRAVEL) || s.is(Blocks.SNOW_BLOCK)
                || s.is(Blocks.DIRT_PATH) || s.is(Blocks.FARMLAND) || s.is(Blocks.CLAY) || s.is(Blocks.WATER)
                || s.is(Blocks.SEAGRASS) || s.is(Blocks.TALL_SEAGRASS);
    }

    private static int regionMin(int origin, int size) {
        return (size >= 0) ? origin : origin + size + 1;
    }
}
