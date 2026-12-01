package com.talhanation.recruits.world;

import com.talhanation.recruits.Main;
import it.unimi.dsi.fastutil.longs.Long2ByteOpenHashMap;
import it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.Util;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.tags.FluidTags;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.Mth;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.PriorityQueue;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * Finds the way along a whole route, however far it reaches - without loading a single chunk: over water for a
 * ship, over land for everybody on foot or on horseback ({@link #requestLand}).
 * <p>
 * <b>Land.</b> The same strip of chunks, the same reading of height maps. A column is the ground a soldier stands
 * on and the water above it, if any: up to {@value #MAX_WADE} blocks of water are waded through, deeper water is no
 * way, nor is lava where the chunk is loaded (the file does not tell lava from water: there it counts as water). A
 * cell of {@value #LAND_CELL} blocks is crossed along its rows of columns that are not too deep, so a narrow bridge
 * is a way and a deep stream is none; at the edge of two cells the ground may rise or fall a block, see
 * {@link LandGrid}. Wet cells cost more, the way keeps to dry land where it can. A chunk that was never generated is no way: the way goes over explored land only.
 * <p>
 * <b>Water.</b> Along every stretch from way point to way point a strip of chunks is looked at: a chunk that is
 * loaded anyway is asked directly, of every other one only the height maps are read from its file, in the
 * background. A column is water if its surface lies at the level the ship floats on; the depth is the room down to
 * the sea floor. A chunk that was never generated is unknown and counts as land.
 * <p>
 * <b>Way.</b> A* in cells of 4 blocks over these columns. A cell carries the ship if a disc of her beam plus a block
 * to spare around its centre (three blocks at least) touches only deep enough water. No way in the strip: it is made wider, twice. Still no
 * way: the leg ends at the nearest water that can be reached and counts as partial.
 * <p>
 * What the height maps cannot show: a bridge reads as land, so does water under overhanging trees; water that is
 * not at the level of the ship (a river higher up) is land too. Ice and dams are seen once their chunk was saved.
 * <p>
 * One route at a time, the others wait: reading is spread out so the loading of chunks for players is not held
 * up. The search itself runs off the server thread. Everything else here belongs to the server thread.
 */
public final class SeaRoutePlanner {
    /** Cells of the sea search, blocks. */
    static final int CELL = 4;
    /** Cells of the land search, blocks: coarser, a soldier needs no room for a hull. See {@link LandGrid}. */
    static final int LAND_CELL = 8;
    /** Two cells of land may lie this many blocks apart (the middle heights), two more diagonally. */
    static final int LAND_CLIMB = 8;
    /** Chunks read in one go, then the server gets a turn. */
    private static final int BATCH = 96;
    /** Blocks to either side of the straight line that are looked at - wider only if no way is found. */
    private static final int[] WIDTHS = {96, 256, 512, 1024};
    /** More chunks than this are not read for one widening of a leg. */
    private static final int MAX_CHUNKS = 40000;
    /** Columns kept from leg to leg (they overlap at the way points) up to this many chunks. */
    private static final int KEEP_CHUNKS = 48000;
    /**
     * Over land the way may start and end this many cells from its points: a player in his house, a messenger in a
     * walled village stand on a cell no step leads to (roofs, walls are "cliffs" to the heightmap). The last bit
     * they walk with the normal path finding, which knows doors and gates.
     */
    private static final int LAND_REACH = 4;
    /** A way point on land or in the shallows: the nearest cell that carries her within this many cells counts. */
    private static final int SNAP = 10;
    private static final int MAX_NODES = 300000;
    /** A corner is pulled straight over this many cells at most. */
    private static final int SMOOTH_LOOK = 64;
    /** Room to spare beyond a tight fit that makes open water, blocks. The way keeps to it where it can. */
    private static final double OPEN_EXTRA = 4.0D;
    private static final double TIGHT_COST = 1.0D, HEURISTIC_WEIGHT = 1.2D, DIAGONAL = Math.sqrt(2.0D);
    private static final int[][] NEIGHBOURS = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}, {1, 1}, {1, -1}, {-1, 1}, {-1, -1}};
    /** Per chunk 256 columns. On water: the depth. On land: the height of the ground above the bottom of the world, times 8, plus the depth of the water above it. */
    private static final short[] UNKNOWN = new short[0];
    private static final byte BLOCKED = 1, TIGHT = 2, OPEN = 3;
    /** On land: water up to this deep is waded through (blocks). */
    static final int MAX_WADE = 2;

    private final ArrayDeque<Job> queue = new ArrayDeque<>();
    @Nullable
    private Job running;

    private static final class Job {
        final ServerLevel level;
        final UUID owner;
        final List<BlockPos> points;
        final boolean cycle;
        final long signature;
        final int depth, surface;
        final double radius;
        /** Blocks around the last point within which any water that carries her counts as the goal; 0: the point itself (snapped). */
        int goalReach;
        /** A way over land instead of water, see {@link #requestLand}. */
        final boolean land;
        final Consumer<SeaRoute> done;
        /** per chunk 256 columns, see {@link #UNKNOWN}. An empty array: unknown. */
        final Long2ObjectOpenHashMap<short[]> columns = new Long2ObjectOpenHashMap<>();
        final int[][] legs;
        final boolean[] partial;
        /** per leg: partial because the search ran into chunks that were never generated */
        final boolean[] ungenerated;
        final long started = System.currentTimeMillis();
        int leg, stage, read;
        LongArrayList pending = new LongArrayList();
        int pendingAt;
        boolean cancelled;

        Job(ServerLevel level, UUID owner, List<BlockPos> points, boolean cycle, long signature, int depth, double radius,
            int surface, boolean land, Consumer<SeaRoute> done) {
            this.level = level;
            this.land = land;
            this.owner = owner;
            this.points = points;
            this.cycle = cycle;
            this.signature = signature;
            this.depth = depth;
            this.radius = radius;
            this.surface = surface;
            this.done = done;
            int count = points.size() < 2 ? 0 : cycle ? points.size() : points.size() - 1;
            this.legs = new int[count][];
            this.partial = new boolean[count];
            this.ungenerated = new boolean[count];
        }

        BlockPos from() {
            return points.get(leg);
        }

        BlockPos to() {
            return points.get((leg + 1) % points.size());
        }
    }

    private record Found(int[] way, boolean reached, boolean widen, boolean ungenerated) {
    }

    /**
     * Finds the way along these way points. A request of the same owner that still waits is replaced.
     *
     * @param owner   who asks - one request each
     * @param depth   blocks of water the ship needs
     * @param radius  blocks either side of her keel line the hull takes, see {@code ShipProfile#tightRadius()}
     * @param surface the y just above the water she floats on
     * @param done    gets the result, on the server thread
     */
    public void request(ServerLevel level, UUID owner, List<BlockPos> points, boolean cycle, long signature, int depth,
                        double radius, int surface, Consumer<SeaRoute> done) {
        this.request(level, owner, points, cycle, signature, depth, radius, surface, 0, done);
    }

    /**
     * As above; the last point may lie on land (the middle of a claim): any water that carries her within goalReach
     * blocks of it is the goal - the nearest one the way reaches first. The way is not drawn towards the water that
     * is nearest as the crow flies, which may lie behind land.
     */
    public void request(ServerLevel level, UUID owner, List<BlockPos> points, boolean cycle, long signature, int depth,
                        double radius, int surface, int goalReach, Consumer<SeaRoute> done) {
        if (running != null && running.owner.equals(owner)) {
            if (running.signature == signature) return;
            running.cancelled = true;
        }
        for (Iterator<Job> it = queue.iterator(); it.hasNext(); ) {
            if (it.next().owner.equals(owner)) it.remove();
        }
        // the hull just fits: narrow water she can pass in the world (see ShipPathfinder) is a way out of it too
        Job job = new Job(level, owner, List.copyOf(points), cycle, signature, Math.max(1, Math.min(7, depth)),
                Math.max(1.0D, radius), surface, false, done);
        job.goalReach = cycle ? 0 : Math.max(0, goalReach);
        queue.add(job);
        next();
    }

    /**
     * Finds the way over land along these way points, for soldiers on foot or on horseback. A request of the same
     * owner that still waits is replaced. Not a route (one journey to its points): give the start as first point.
     *
     * @param done gets the result, on the server thread
     */
    public void requestLand(ServerLevel level, UUID owner, List<BlockPos> points, boolean cycle, long signature, Consumer<SeaRoute> done) {
        if (running != null && running.owner.equals(owner)) {
            if (running.signature == signature) return;
            running.cancelled = true;
        }
        for (Iterator<Job> it = queue.iterator(); it.hasNext(); ) {
            if (it.next().owner.equals(owner)) it.remove();
        }
        queue.add(new Job(level, owner, List.copyOf(points), cycle, signature, 0, 0.0D, 0, true, done));
        next();
    }

    private void next() {
        if (running != null) return;
        running = queue.poll();
        if (running != null) startLeg(running);
    }

    private void finish(Job job) {
        if (running == job) running = null;
        if (!job.cancelled) {
            Main.LOGGER.debug("Recruits travel: {} route of {} legs found in {} ms, {} chunks read",
                    job.land ? "land" : "sea", job.legs.length, System.currentTimeMillis() - job.started, job.read);
            try {
                job.done.accept(new SeaRoute(job.signature, job.legs, job.partial, job.ungenerated));
            } catch (RuntimeException e) {
                Main.LOGGER.error("Recruits travel: could not hand over a sea route", e);
            }
        }
        next();
    }

    // ---- Reading the water ----

    private void startLeg(Job job) {
        if (job.cancelled || job.leg >= job.legs.length) {
            finish(job);
            return;
        }
        if (job.columns.size() > KEEP_CHUNKS) job.columns.clear();
        job.stage = 0;
        if (!startStage(job)) { // a leg too long to look at: no way known
            job.legs[job.leg] = new int[0];
            job.partial[job.leg] = true;
            job.leg++;
            startLeg(job);
        }
    }

    /** @return false if this widening would read more chunks than allowed - nothing was started then */
    private boolean startStage(Job job) {
        LongArrayList chunks = strip(job, WIDTHS[job.stage]);
        if (chunks.size() > MAX_CHUNKS) return false;
        job.pending = chunks;
        job.pendingAt = 0;
        readBatch(job);
        return true;
    }

    /** The chunks within this many blocks of the straight line of the leg that are not known yet. */
    private static LongArrayList strip(Job job, int width) {
        BlockPos a = job.from(), b = job.to();
        double reach = width + 12.0D;
        int minX = (Math.min(a.getX(), b.getX()) - width) >> 4, maxX = (Math.max(a.getX(), b.getX()) + width) >> 4;
        int minZ = (Math.min(a.getZ(), b.getZ()) - width) >> 4, maxZ = (Math.max(a.getZ(), b.getZ()) + width) >> 4;
        LongArrayList chunks = new LongArrayList();
        // a strip of this size cannot be within the limit: do not even count it
        if ((long) (maxX - minX + 1) * (maxZ - minZ + 1) > 64L * MAX_CHUNKS) {
            chunks.size(MAX_CHUNKS + 1);
            return chunks;
        }
        for (int x = minX; x <= maxX; x++) {
            for (int z = minZ; z <= maxZ; z++) {
                if (distanceToSegment(x * 16 + 8, z * 16 + 8, a.getX(), a.getZ(), b.getX(), b.getZ()) > reach) continue;
                long key = ChunkPos.asLong(x, z);
                if (!job.columns.containsKey(key)) chunks.add(key);
            }
        }
        return chunks;
    }

    private static double distanceToSegment(double x, double z, double ax, double az, double bx, double bz) {
        double dx = bx - ax, dz = bz - az, lengthSqr = dx * dx + dz * dz;
        double t = lengthSqr < 1.0E-6D ? 0.0D : Math.max(0.0D, Math.min(1.0D, ((x - ax) * dx + (z - az) * dz) / lengthSqr));
        return Math.hypot(ax + dx * t - x, az + dz * t - z);
    }

    private void readBatch(Job job) {
        while (!job.cancelled && job.pendingAt < job.pending.size()) {
            int end = Math.min(job.pending.size(), job.pendingAt + BATCH);
            List<Long> keys = new ArrayList<>();
            List<CompletableFuture<short[]>> reads = new ArrayList<>();
            int minY = job.level.getMinBuildHeight(), height = job.level.getHeight(), surface = job.surface;
            boolean land = job.land;
            for (; job.pendingAt < end; job.pendingAt++) {
                long key = job.pending.getLong(job.pendingAt);
                int x = ChunkPos.getX(key), z = ChunkPos.getZ(key);
                LevelChunk loaded = job.level.getChunkSource().getChunkNow(x, z);
                if (loaded != null) {
                    job.columns.put(key, land ? landFromChunk(loaded, minY) : fromChunk(loaded, surface));
                    continue;
                }
                keys.add(key);
                reads.add(job.level.getChunkSource().chunkMap.read(new ChunkPos(x, z))
                        .thenApply(tag -> land ? landFromTag(tag.orElse(null), minY, height) : fromTag(tag.orElse(null), minY, height, surface))
                        .exceptionally(error -> UNKNOWN));
            }
            if (reads.isEmpty()) continue;
            job.read += reads.size();
            CompletableFuture.allOf(reads.toArray(new CompletableFuture[0])).whenCompleteAsync((nothing, error) -> {
                if (!job.level.getServer().isSameThread()) return; // the server stopped meanwhile
                for (int i = 0; i < keys.size(); i++) job.columns.put((long) keys.get(i), reads.get(i).getNow(UNKNOWN));
                readBatch(job);
            }, job.level.getServer());
            return;
        }
        if (job.cancelled) finish(job);
        else search(job);
    }

    private static short[] fromChunk(LevelChunk chunk, int surface) {
        short[] columns = new short[256];
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                if (chunk.getHeight(Heightmap.Types.WORLD_SURFACE, x, z) + 1 != surface) continue;
                int floor = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) + 1;
                columns[z * 16 + x] = (short) Mth.clamp(surface - floor, 0, 7);
            }
        }
        return columns;
    }

    /**
     * On land, from a loaded chunk: the ground and the water on it. MOTION_BLOCKING_NO_LEAVES ends on the water
     * surface and under the leaves, OCEAN_FLOOR on the ground under the water; lava is never a way.
     */
    private static short[] landFromChunk(LevelChunk chunk, int minY) {
        short[] columns = new short[256];
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                int top = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z) + 1;
                int floor = chunk.getHeight(Heightmap.Types.OCEAN_FLOOR, x, z) + 1;
                int depth = Mth.clamp(top - floor, 0, 7);
                if (depth > 0 && chunk.getFluidState(pos.set(chunk.getPos().getMinBlockX() + x, top - 1, chunk.getPos().getMinBlockZ() + z)).is(FluidTags.LAVA)) depth = 7;
                columns[z * 16 + x] = landColumn(top - depth - minY, depth);
            }
        }
        return columns;
    }

    /** On land, from the file: the same two height maps. */
    private static short[] landFromTag(@Nullable CompoundTag tag, int minY, int height) {
        if (tag == null) return UNKNOWN;
        if (tag.contains("Level", Tag.TAG_COMPOUND)) { // saved before 1.18 and not loaded since
            tag = tag.getCompound("Level");
            minY = 0;
            height = 256;
        }
        if (!tag.getString("Status").endsWith("full")) return UNKNOWN;
        CompoundTag maps = tag.getCompound("Heightmaps");
        long[] top = maps.getLongArray("MOTION_BLOCKING_NO_LEAVES"), floor = maps.getLongArray("OCEAN_FLOOR");
        int bits = Mth.ceillog2(height + 1), perLong = 64 / bits;
        int needed = (256 + perLong - 1) / perLong;
        if (top.length != needed || floor.length != needed) return UNKNOWN;
        long mask = (1L << bits) - 1L;
        short[] columns = new short[256];
        for (int i = 0; i < 256; i++) {
            int shift = (i % perLong) * bits;
            int topY = (int) ((top[i / perLong] >> shift) & mask);
            int floorY = (int) ((floor[i / perLong] >> shift) & mask);
            int depth = Mth.clamp(topY - floorY, 0, 7);
            columns[i] = landColumn(topY - depth, depth);
        }
        return columns;
    }

    /** @param ground height of the ground above the bottom of the world */
    private static short landColumn(int ground, int depth) {
        return (short) ((Mth.clamp(ground, 0, 4095) << 3) | depth);
    }

    /** The columns of a chunk from its file - only finished chunks, only the height maps are looked at. */
    private static short[] fromTag(@Nullable CompoundTag tag, int minY, int height, int surface) {
        if (tag == null) return UNKNOWN;
        if (tag.contains("Level", Tag.TAG_COMPOUND)) { // saved before 1.18 and not loaded since
            tag = tag.getCompound("Level");
            minY = 0;
            height = 256;
        }
        if (!tag.getString("Status").endsWith("full")) return UNKNOWN;
        CompoundTag maps = tag.getCompound("Heightmaps");
        long[] top = maps.getLongArray("WORLD_SURFACE"), floor = maps.getLongArray("OCEAN_FLOOR");
        int bits = Mth.ceillog2(height + 1), perLong = 64 / bits;
        int needed = (256 + perLong - 1) / perLong;
        if (top.length != needed || floor.length != needed) return UNKNOWN;
        long mask = (1L << bits) - 1L;
        short[] columns = new short[256];
        for (int i = 0; i < 256; i++) {
            int shift = (i % perLong) * bits;
            if ((int) ((top[i / perLong] >> shift) & mask) + minY != surface) continue;
            int floorY = (int) ((floor[i / perLong] >> shift) & mask) + minY;
            columns[i] = (short) Mth.clamp(surface - floorY, 0, 7);
        }
        return columns;
    }

    // ---- The way ----

    private void search(Job job) {
        BlockPos from = job.from(), to = job.to();
        int goalCells = job.leg == job.legs.length - 1 ? job.goalReach / CELL : 0;
        Search search = job.land ? new Search(new LandGrid(job.columns), LAND_REACH, 0)
                : new Search(new WaterGrid(job.columns, job.depth, job.radius), 0, goalCells);
        CompletableFuture.supplyAsync(() -> search.find(from.getX(), from.getZ(), to.getX(), to.getZ()), Util.backgroundExecutor())
                .whenCompleteAsync((found, error) -> {
                    if (!job.level.getServer().isSameThread()) return; // the server stopped meanwhile
                    if (error != null) Main.LOGGER.error("Recruits travel: route search failed", error);
                    if (job.cancelled) {
                        finish(job);
                        return;
                    }
                    boolean reached = found != null && found.reached();
                    if (!reached && found != null && found.widen() && job.stage + 1 < WIDTHS.length) {
                        job.stage++;
                        if (startStage(job)) return;
                    }
                    job.legs[job.leg] = found == null ? new int[0] : found.way();
                    job.partial[job.leg] = !reached;
                    job.ungenerated[job.leg] = !reached && found != null && found.ungenerated();
                    job.leg++;
                    startLeg(job);
                }, job.level.getServer());
    }

    /** What the search walks on: cells of {@value #CELL} blocks, and which step from cell to cell is allowed. */
    private interface Grid {
        /** Blocks per cell. */
        default int cell() {
            return CELL;
        }

        /** BLOCKED, TIGHT (a way, but a worse one) or OPEN */
        byte classOf(int cx, int cz);

        /** From one cell to the next one (also diagonally), both not blocked. */
        boolean canStep(int fromX, int fromZ, int toX, int toZ);

        /** The search ran into a chunk that was read and never generated (not one outside the strip). */
        boolean sawUngenerated();

        /** A chunk read and never generated lies within this many chunks of the block, see Columns#ungeneratedNear. */
        boolean ungeneratedNear(int x, int z, int chunks);
    }

    /** The columns of one search, read cell by cell. Used by one thread at a time. */
    private abstract static class Columns {
        private final Long2ObjectOpenHashMap<short[]> columns;
        private long lastChunk = Long.MIN_VALUE;
        private short[] lastColumns = UNKNOWN;
        private boolean ungenerated;

        Columns(Long2ObjectOpenHashMap<short[]> columns) {
            this.columns = columns;
        }

        /** @return the column, -1 if its chunk is unknown */
        int column(int x, int z) {
            long chunk = ChunkPos.asLong(x >> 4, z >> 4);
            if (chunk != lastChunk) {
                lastChunk = chunk;
                short[] found = columns.get(chunk);
                // read but empty: never generated; not read at all: outside the strip
                if (found != null && found.length == 0) ungenerated = true;
                lastColumns = found == null ? UNKNOWN : found;
            }
            return lastColumns.length == 0 ? -1 : lastColumns[(z & 15) * 16 + (x & 15)];
        }

        public boolean sawUngenerated() {
            return ungenerated;
        }

        /**
         * @return true if a chunk that was read and never generated lies within this many chunks of the block -
         * where a way that ends short stopped: only then is the missing world the reason, not narrow water or land
         */
        public boolean ungeneratedNear(int x, int z, int chunks) {
            int cx = x >> 4, cz = z >> 4;
            for (int i = -chunks; i <= chunks; i++) {
                for (int j = -chunks; j <= chunks; j++) {
                    short[] found = columns.get(ChunkPos.asLong(cx + i, cz + j));
                    if (found != null && found.length == 0) return true;
                }
            }
            return false;
        }
    }

    /** Water: a cell carries the ship if a disc of her beam around its centre lies on deep enough water. */
    private static final class WaterGrid extends Columns implements Grid {
        /** Points in a cell of CELL blocks, half a block apart, nearest to the centre first. */
        private static final double[][] OFFSETS = offsets();

        private static double[][] offsets() {
            List<double[]> list = new ArrayList<>();
            for (double dx = -1.5D; dx <= 1.5D; dx += 0.5D) {
                for (double dz = -1.5D; dz <= 1.5D; dz += 0.5D) list.add(new double[]{dx, dz});
            }
            list.sort((a, b) -> Double.compare(a[0] * a[0] + a[1] * a[1], b[0] * b[0] + b[1] * b[1]));
            return list.toArray(new double[0][]);
        }

        private final int depth;
        private final double tight, open;
        private final Long2ByteOpenHashMap classes = new Long2ByteOpenHashMap();
        /** Per cell that carries her: which of the OFFSETS she fits at. */
        private final Long2ByteOpenHashMap fitAt = new Long2ByteOpenHashMap();

        WaterGrid(Long2ObjectOpenHashMap<short[]> columns, int depth, double radius) {
            super(columns);
            this.depth = depth;
            this.tight = radius;
            this.open = radius + OPEN_EXTRA;
        }

        @Override
        public byte classOf(int cx, int cz) {
            long key = key(cx, cz);
            byte known = classes.get(key);
            if (known != 0) return known;
            double x = cx * CELL + CELL / 2.0D, z = cz * CELL + CELL / 2.0D;
            byte cls = BLOCKED;
            // anywhere in the cell, the centre first: a channel just her beam wide is found however it lies
            for (int i = 0; i < OFFSETS.length; i++) {
                double px = x + OFFSETS[i][0], pz = z + OFFSETS[i][1];
                if (!discFits(px, pz, tight)) continue;
                cls = discFits(px, pz, open) ? OPEN : TIGHT;
                fitAt.put(key, (byte) i);
                break;
            }
            classes.put(key, cls);
            return cls;
        }

        /**
         * The hull goes from the point it fits at in one cell straight to the one in the other: with discs this
         * small a dyke between two channels would be stepped over otherwise. Open water needs no look.
         */
        @Override
        public boolean canStep(int fromX, int fromZ, int toX, int toZ) {
            if (classOf(fromX, fromZ) == OPEN && classOf(toX, toZ) == OPEN) return true;
            double[] a = OFFSETS[fitAt.get(key(fromX, fromZ))], b = OFFSETS[fitAt.get(key(toX, toZ))];
            double ax = fromX * CELL + CELL / 2.0D + a[0], az = fromZ * CELL + CELL / 2.0D + a[1];
            double bx = toX * CELL + CELL / 2.0D + b[0], bz = toZ * CELL + CELL / 2.0D + b[1];
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(bx - ax, bz - az)));
            for (int i = 1; i < steps; i++) {
                double t = (double) i / steps;
                if (!discFits(ax + (bx - ax) * t, az + (bz - az) * t, tight)) return false;
            }
            return true;
        }

        private boolean discFits(double x, double z, double radius) {
            double radiusSqr = radius * radius;
            int minX = Mth.floor(x - radius), maxX = Mth.floor(x + radius);
            int minZ = Mth.floor(z - radius), maxZ = Mth.floor(z + radius);
            for (int bx = minX; bx <= maxX; bx++) {
                double nx = Math.max(bx, Math.min(x, bx + 1.0D)) - x;
                for (int bz = minZ; bz <= maxZ; bz++) {
                    double nz = Math.max(bz, Math.min(z, bz + 1.0D)) - z;
                    if (nx * nx + nz * nz < radiusSqr && Math.max(0, column(bx, bz)) < depth) return false;
                }
            }
            return true;
        }
    }

    /**
     * Land: cells of {@value #LAND_CELL} blocks. A row of a cell (8 columns along x) or a line (8 columns along z)
     * is walkable if none of its columns lies under more than {@value #MAX_WADE} blocks of water (or lava). A step
     * along x needs a walkable row both cells have at the same place, a step along z a walkable line: a bridge of
     * one block runs on through the cells as the same row, a deep stream between two banks in one cell cuts every
     * row across it. Diagonal steps only between dry cells.
     * <p>
     * At the edge the two columns of such a row must lie at most a block apart: no cliff between two cells. The
     * height of a cell is the middle one of its dry columns - a single tree trunk does not make a wall - and two
     * cells may lie at most {@value #LAND_CLIMB} blocks apart.
     */
    private static final class LandGrid extends Columns implements Grid {
        /** All 8 rows or lines walkable. */
        private static final int ALL = 0xFF;
        private final Long2ByteOpenHashMap classes = new Long2ByteOpenHashMap();
        private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap heights = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
        /** rows << 8 | lines: bit k set if row (line) k is walkable. */
        private final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap masks = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();

        LandGrid(Long2ObjectOpenHashMap<short[]> columns) {
            super(columns);
        }

        @Override
        public int cell() {
            return LAND_CELL;
        }

        @Override
        public byte classOf(int cx, int cz) {
            long key = key(cx, cz);
            byte known = classes.get(key);
            if (known != 0) return known;
            int rows = ALL, lines = ALL;
            boolean wading = false;
            int[] ground = new int[LAND_CELL * LAND_CELL];
            int n = 0;
            byte cls = OPEN;
            scan:
            for (int i = 0; i < LAND_CELL; i++) {
                for (int k = 0; k < LAND_CELL; k++) {
                    int column = column(cx * LAND_CELL + i, cz * LAND_CELL + k);
                    if (column < 0) { // unknown chunk: no way through
                        cls = BLOCKED;
                        break scan;
                    }
                    int depth = column & 7;
                    if (depth > MAX_WADE) {
                        rows &= ~(1 << k);  // row k along x is cut here
                        lines &= ~(1 << i); // line i along z is cut here
                        continue;
                    }
                    if (depth > 0) wading = true;
                    ground[n++] = column >> 3;
                }
            }
            if (cls != BLOCKED) {
                if (rows == 0 && lines == 0) cls = BLOCKED;
                // a bank, a bridge or wading: a way, but the dry one is better
                else if (wading || rows != ALL || lines != ALL) cls = TIGHT;
            }
            if (cls != BLOCKED) {
                java.util.Arrays.sort(ground, 0, n);
                heights.put(key, ground[n / 2]);
                masks.put(key, rows << 8 | lines);
            }
            classes.put(key, cls);
            return cls;
        }

        @Override
        public boolean canStep(int fromX, int fromZ, int toX, int toZ) {
            if (classOf(fromX, fromZ) == BLOCKED || classOf(toX, toZ) == BLOCKED) return false;
            long from = key(fromX, fromZ), to = key(toX, toZ);
            boolean diagonal = fromX != toX && fromZ != toZ;
            int climb = Math.abs(heights.get(from) - heights.get(to));
            if (climb > LAND_CLIMB + (diagonal ? 2 : 0)) return false;

            if (diagonal) {
                // over the corner only on dry land: the two cells beside it too
                return isDry(fromX, fromZ) && isDry(toX, toZ) && isDry(toX, fromZ) && isDry(fromX, toZ);
            }
            int maskFrom = masks.get(from), maskTo = masks.get(to);
            boolean alongX = fromX != toX;
            int common = alongX ? (maskFrom >> 8) & (maskTo >> 8) : maskFrom & maskTo & ALL;
            if (common == 0) return false;
            // the edge: at least one common row where the last column of one cell and the first of the next lie a block apart
            int edgeFrom = alongX ? (toX > fromX ? fromX * LAND_CELL + LAND_CELL - 1 : fromX * LAND_CELL) : (toZ > fromZ ? fromZ * LAND_CELL + LAND_CELL - 1 : fromZ * LAND_CELL);
            int edgeTo = alongX ? (toX > fromX ? toX * LAND_CELL : toX * LAND_CELL + LAND_CELL - 1) : (toZ > fromZ ? toZ * LAND_CELL : toZ * LAND_CELL + LAND_CELL - 1);
            for (int k = 0; k < LAND_CELL; k++) {
                if ((common & (1 << k)) == 0) continue;
                int a = alongX ? column(edgeFrom, fromZ * LAND_CELL + k) : column(fromX * LAND_CELL + k, edgeFrom);
                int b = alongX ? column(edgeTo, toZ * LAND_CELL + k) : column(toX * LAND_CELL + k, edgeTo);
                if (a >= 0 && b >= 0 && Math.abs((a >> 3) - (b >> 3)) <= 1) return true;
            }
            return false;
        }

        /** No column of the cell under deep water. */
        private boolean isDry(int cx, int cz) {
            if (classOf(cx, cz) == BLOCKED) return false;
            return masks.get(key(cx, cz)) == (ALL << 8 | ALL);
        }
    }

    /** One search over the columns read so far. Used by one thread at a time. */
    private static final class Search {
        private final Grid grid;
        /** Cells around start and goal that count as start and goal, see {@link #LAND_REACH}. 0: only the cells. */
        private final int reach;
        /** Cells around the goal point within which any cell that carries her is the goal, 0: none - see Job#goalReach. */
        private final int goalReach;

        Search(Grid grid, int reach, int goalReach) {
            this.grid = grid;
            this.reach = reach;
            this.goalReach = goalReach;
        }

        Found find(int fromX, int fromZ, int toX, int toZ) {
            int[] start = snap(cellOf(fromX), cellOf(fromZ), SNAP), goal = snap(cellOf(toX), cellOf(toZ), Math.max(SNAP, this.goalReach));
            if (start == null) return new Found(new int[0], false, false, grid.sawUngenerated());
            boolean goalInWater = goal != null;
            // a goal area: aimed at its middle, ended at the first cell inside it
            boolean area = this.goalReach > 0;
            int gx = goalInWater && !area ? goal[0] : cellOf(toX), gz = goalInWater && !area ? goal[1] : cellOf(toZ);
            int goalSqr = area ? this.goalReach * this.goalReach : 0;

            Long2ObjectOpenHashMap<Node> nodes = new Long2ObjectOpenHashMap<>();
            PriorityQueue<Node> queue = new PriorityQueue<>();
            Node first = new Node(start[0], start[1], null, 0.0D, heuristic(start[0], start[1], gx, gz));
            nodes.put(key(first.x, first.z), first);
            queue.add(first);
            // over land: every free cell near the start is a start too, as far from it as it costs to walk there
            int sx = cellOf(fromX), sz = cellOf(fromZ), reachSqr = this.reach * this.reach;
            for (int i = -this.reach; i <= this.reach; i++) {
                for (int j = -this.reach; j <= this.reach; j++) {
                    if (i * i + j * j > reachSqr || classOf(sx + i, sz + j) == BLOCKED) continue;
                    long seedKey = key(sx + i, sz + j);
                    if (nodes.containsKey(seedKey)) continue;
                    Node seed = new Node(sx + i, sz + j, null, Math.sqrt(i * i + j * j), heuristic(sx + i, sz + j, gx, gz));
                    nodes.put(seedKey, seed);
                    queue.add(seed);
                }
            }
            Node closest = first, end = null;
            int expanded = 0;
            while (!queue.isEmpty() && expanded < MAX_NODES) {
                Node node = queue.poll();
                if (node.closed) continue;
                node.closed = true;
                expanded++;
                if (node.h < closest.h) closest = node;
                int dgx = node.x - gx, dgz = node.z - gz;
                if ((node.x == gx && node.z == gz) || dgx * dgx + dgz * dgz <= Math.max(reachSqr, goalSqr)) {
                    end = node;
                    break;
                }
                for (int[] step : NEIGHBOURS) {
                    int nx = node.x + step[0], nz = node.z + step[1];
                    byte cls = classOf(nx, nz);
                    if (cls == BLOCKED) continue;
                    boolean diagonal = step[0] != 0 && step[1] != 0;
                    // no cutting a corner of land (of water, of a cliff)
                    if (diagonal && (classOf(node.x + step[0], node.z) == BLOCKED || classOf(node.x, node.z + step[1]) == BLOCKED)) continue;
                    if (!grid.canStep(node.x, node.z, nx, nz)) continue;
                    double g = node.g + (diagonal ? DIAGONAL : 1.0D) * (cls == TIGHT ? 1.0D + TIGHT_COST : 1.0D);
                    long key = key(nx, nz);
                    Node known = nodes.get(key);
                    if (known != null && (known.closed || g >= known.g)) continue;
                    if (known != null) known.closed = true; // the stale entry is skipped later
                    Node better = new Node(nx, nz, node, g, heuristic(nx, nz, gx, gz));
                    nodes.put(key, better);
                    queue.add(better);
                }
            }
            boolean reached = end != null;
            // out of nodes is not a matter of the strip: more water would not help
            boolean widen = !reached && goalInWater && expanded < MAX_NODES;
            // the world missing is the reason only where the way stopped, not somewhere at the edge of the strip
            int endX = closest.x * grid.cell() + grid.cell() / 2, endZ = closest.z * grid.cell() + grid.cell() / 2;
            boolean ungenerated = !reached && grid.sawUngenerated() && grid.ungeneratedNear(endX, endZ, 2);
            return new Found(smooth(reached ? end : closest), reached, widen, ungenerated);
        }

        /** Pulls the chain of cells tight: from each corner straight on to the furthest cell with only water between - first cell by cell over a limited stretch, then over the corners that are left. */
        private int[] smooth(Node end) {
            List<Node> chain = new ArrayList<>();
            for (Node node = end; node != null; node = node.parent) chain.add(node);
            Collections.reverse(chain);
            List<Node> corners = pull(chain, SMOOTH_LOOK);
            corners = pull(corners, corners.size()); // the few corners left: once more, as far as the water is clear
            int[] way = new int[corners.size() * 2];
            for (int i = 0; i < corners.size(); i++) {
                way[i * 2] = corners.get(i).x * grid.cell() + grid.cell() / 2;
                way[i * 2 + 1] = corners.get(i).z * grid.cell() + grid.cell() / 2;
            }
            return way;
        }

        private List<Node> pull(List<Node> chain, int look) {
            List<Node> corners = new ArrayList<>();
            corners.add(chain.get(0));
            int at = 0;
            while (at < chain.size() - 1) {
                int furthest = at + 1;
                for (int j = Math.min(chain.size() - 1, at + look); j > at + 1; j--) {
                    if (isClear(chain.get(at), chain.get(j))) {
                        furthest = j;
                        break;
                    }
                }
                corners.add(chain.get(furthest));
                at = furthest;
            }
            return corners;
        }

        private boolean isClear(Node a, Node b) {
            double ax = a.x + 0.5D, az = a.z + 0.5D, dx = b.x - a.x, dz = b.z - a.z;
            int steps = Math.max(1, (int) Math.ceil(Math.hypot(dx, dz) * 2.0D));
            int lastX = a.x, lastZ = a.z;
            for (int i = 1; i <= steps; i++) {
                double t = (double) i / steps;
                int cx = (int) Math.floor(ax + dx * t), cz = (int) Math.floor(az + dz * t);
                if (classOf(cx, cz) == BLOCKED) return false;
                if ((cx != lastX || cz != lastZ) && !grid.canStep(lastX, lastZ, cx, cz)) return false;
                lastX = cx;
                lastZ = cz;
            }
            return true;
        }

        /** @return the nearest cell that carries her within this many cells, null if there is none */
        @Nullable
        private int[] snap(int cx, int cz, int rings) {
            for (int ring = 0; ring <= rings; ring++) {
                int[] best = null;
                int bestSqr = Integer.MAX_VALUE;
                for (int i = -ring; i <= ring; i++) {
                    for (int j = -ring; j <= ring; j++) {
                        if (Math.max(Math.abs(i), Math.abs(j)) != ring) continue;
                        int sqr = i * i + j * j;
                        if (sqr >= bestSqr || classOf(cx + i, cz + j) == BLOCKED) continue;
                        best = new int[]{cx + i, cz + j};
                        bestSqr = sqr;
                    }
                }
                if (best != null) return best;
            }
            return null;
        }

        private byte classOf(int cx, int cz) {
            return grid.classOf(cx, cz);
        }

        private static double heuristic(int x, int z, int gx, int gz) {
            int dx = Math.abs(gx - x), dz = Math.abs(gz - z);
            return (Math.max(dx, dz) + (DIAGONAL - 1.0D) * Math.min(dx, dz)) * HEURISTIC_WEIGHT;
        }

        private int cellOf(int block) {
            return Math.floorDiv(block, grid.cell());
        }
    }

    private static long key(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    private static final class Node implements Comparable<Node> {
        final int x, z;
        @Nullable
        final Node parent;
        final double g, h;
        boolean closed;

        Node(int x, int z, @Nullable Node parent, double g, double h) {
            this.x = x;
            this.z = z;
            this.parent = parent;
            this.g = g;
            this.h = h;
        }

        @Override
        public int compareTo(Node other) {
            return Double.compare(g + h, other.g + other.h);
        }
    }
}
