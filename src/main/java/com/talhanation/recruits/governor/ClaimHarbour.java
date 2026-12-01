package com.talhanation.recruits.governor;

import com.talhanation.recruits.compat.smallships.SmallShipsBridge;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.ai.controller.ship.ShipProfile;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.Container;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * The harbour of a claim: where a ship of the claim lies - the home harbour of a captain is a claim, this is the
 * spot on the water that belongs to it. It always lies in the claim.
 * <ul>
 *     <li>Harbour posts of the governor come first: the player sets them on the water like any other post.
 *     A post with a dockyard in reach is taken before one without.</li>
 *     <li>Without one the best spot is found: open water deep enough in the claim, in reach of a dockyard of
 *     the claim if it has one, else as near to its middle as possible.</li>
 * </ul>
 * A claim without such water has no harbour. Only loaded chunks are looked at.
 */
public final class ClaimHarbour {
    /** Water at least this deep. */
    private static final int MIN_DEPTH = 2;
    /** And open this far around (blocks), so a ship can lie there. */
    private static final int OPEN_RADIUS = 3;
    /** Every this many blocks a column is looked at. */
    private static final int SAMPLE = 2;
    /** Without the rules of Small Ships: how far a dockyard reaches (blocks). */
    private static final int DEFAULT_DOCKYARD_RANGE = 16;
    /** A storage or kitchen of Workers this close to the harbour can be its upkeep (blocks). */
    private static final double WORKERS_UPKEEP_SEARCH = 96.0D;

    private ClaimHarbour() {
    }

    /**
     * The harbour of the claim, null if it has none (or the water is not loaded).
     * @param near with several harbour posts, the one nearest to this; null: the middle of the claim
     */
    @Nullable
    public static BlockPos find(ServerLevel level, RecruitsClaim claim, @Nullable BlockPos near) {
        BlockPos post = postSpot(level, claim, near);
        return post != null ? post : scan(level, claim);
    }

    /**
     * The best spot on the water without a harbour post, null if there is none in the loaded chunks of the claim.
     * With dockyards in the claim only spots in reach of one count, nearest to it first; if there are none such,
     * the spot nearest to the middle of the claim.
     */
    @Nullable
    public static BlockPos scan(ServerLevel level, RecruitsClaim claim) {
        List<BlockPos> dockyards = findDockyards(level, claim);
        double reach = dockyardRange();
        BlockPos best = null;
        double bestScore = Double.MAX_VALUE;
        if (!dockyards.isEmpty()) {
            for (BlockPos dockyard : dockyards) {
                BlockPos spot = nearestWater(level, claim, Vec3.atCenterOf(dockyard), reach);
                if (spot == null) continue;
                double score = Vec3.atCenterOf(dockyard).distanceToSqr(Vec3.atCenterOf(spot));
                if (score < bestScore) {
                    bestScore = score;
                    best = spot;
                }
            }
            if (best != null) return best;
        }
        ChunkPos center = claim.getCenter();
        if (center == null && !claim.getClaimedChunks().isEmpty()) center = claim.getClaimedChunks().get(0);
        if (center == null) return null;
        return nearestWater(level, claim, new Vec3(center.getMiddleBlockX() + 0.5D, 0.0D, center.getMiddleBlockZ() + 0.5D), Double.MAX_VALUE);
    }

    /** Open, deep water in the claim nearest to the anchor (only x and z count), at most maxDistance away. */
    @Nullable
    private static BlockPos nearestWater(ServerLevel level, RecruitsClaim claim, Vec3 anchor, double maxDistance) {
        BlockPos best = null;
        double bestSqr = maxDistance == Double.MAX_VALUE ? Double.MAX_VALUE : maxDistance * maxDistance;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            if (!level.hasChunk(chunk.x, chunk.z)) continue;
            // the whole chunk is further away than the best so far
            double cdx = Math.max(0.0D, Math.max(chunk.getMinBlockX() - anchor.x, anchor.x - chunk.getMaxBlockX() - 1));
            double cdz = Math.max(0.0D, Math.max(chunk.getMinBlockZ() - anchor.z, anchor.z - chunk.getMaxBlockZ() - 1));
            if (cdx * cdx + cdz * cdz >= bestSqr) continue;
            for (int x = chunk.getMinBlockX(); x <= chunk.getMaxBlockX(); x += SAMPLE) {
                for (int z = chunk.getMinBlockZ(); z <= chunk.getMaxBlockZ(); z += SAMPLE) {
                    double dx = x + 0.5D - anchor.x;
                    double dz = z + 0.5D - anchor.z;
                    double distance = dx * dx + dz * dz;
                    if (distance >= bestSqr) continue;
                    BlockPos water = surfaceWater(level, x, z);
                    if (water == null || !isOpen(level, water)) continue;
                    best = water;
                    bestSqr = distance;
                }
            }
        }
        return best;
    }

    /**
     * The harbour posts of the governor of the claim: those with a dockyard in reach first, of them the one
     * nearest to near. Null if there is none (any more).
     */
    @Nullable
    public static BlockPos postSpot(ServerLevel level, RecruitsClaim claim, @Nullable BlockPos near) {
        GovernorManager governors = GovernorManager.get();
        ClaimGovernorData data = governors == null ? null : governors.getData(claim.getUUID());
        if (data == null) return null;
        List<GovernorPost> posts = data.getPosts(GovernorPost.Type.HARBOUR);
        if (posts.isEmpty()) return null;
        ChunkPos center = claim.getCenter();
        Vec3 from = near != null ? Vec3.atCenterOf(near)
                : center != null ? new Vec3(center.getMiddleBlockX(), 0.0D, center.getMiddleBlockZ()) : Vec3.ZERO;
        BlockPos best = null;
        boolean bestDockyard = false;
        double bestSqr = Double.MAX_VALUE;
        for (GovernorPost post : posts) {
            BlockPos pos = post.getPos();
            if (!GovernorManager.isInClaim(claim, pos)) continue;
            // a post on water that is gone (filled up) does not count; not loaded: trust it
            boolean loaded = level.hasChunkAt(pos);
            if (loaded && surfaceWater(level, pos.getX(), pos.getZ()) == null) continue;
            boolean dockyard = loaded && dockyardNear(level, pos) != null;
            double dx = pos.getX() + 0.5D - from.x;
            double dz = pos.getZ() + 0.5D - from.z;
            double distance = dx * dx + dz * dz;
            if (bestDockyard && !dockyard) continue;
            if (dockyard == bestDockyard && distance >= bestSqr) continue;
            best = pos;
            bestDockyard = dockyard;
            bestSqr = distance;
        }
        return best;
    }

    /**
     * The water surface of the column at x, z if it is deep enough, else null. Not loaded: null.
     */
    @Nullable
    public static BlockPos surfaceWater(Level level, int x, int z) {
        if (!level.hasChunk(x >> 4, z >> 4)) return null;
        // the fluids count for this height map: its top is the water surface where there is water
        int top = level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z) - 1;
        BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos(x, top, z);
        for (int depth = 0; depth < MIN_DEPTH; depth++) {
            if (!level.getFluidState(pos.setY(top - depth)).is(FluidTags.WATER)) return null;
        }
        return new BlockPos(x, top, z);
    }

    /** Open water around the spot: the columns around it are water at the same height. */
    private static boolean isOpen(Level level, BlockPos water) {
        for (int dx = -OPEN_RADIUS; dx <= OPEN_RADIUS; dx += OPEN_RADIUS) {
            for (int dz = -OPEN_RADIUS; dz <= OPEN_RADIUS; dz += OPEN_RADIUS) {
                if (dx == 0 && dz == 0) continue;
                BlockPos other = surfaceWater(level, water.getX() + dx, water.getZ() + dz);
                if (other == null || other.getY() != water.getY()) return false;
            }
        }
        return true;
    }

    /** How far a dockyard reaches a ship (blocks), from the rules of Small Ships. */
    public static double dockyardRange() {
        CompoundTag rules = ShipProfile.rules();
        int range = rules != null && rules.contains("DockyardRange") ? rules.getInt("DockyardRange") : DEFAULT_DOCKYARD_RANGE;
        return Math.max(1, range);
    }

    /** A dockyard in reach of a ship lying at pos, the nearest; null if none is loaded there. */
    @Nullable
    public static BlockPos dockyardNear(Level level, BlockPos pos) {
        double range = dockyardRange();
        ChunkPos from = new ChunkPos(BlockPos.containing(pos.getX() - range, 0, pos.getZ() - range));
        ChunkPos to = new ChunkPos(BlockPos.containing(pos.getX() + range, 0, pos.getZ() + range));
        BlockPos best = null;
        double bestSqr = range * range;
        Vec3 center = Vec3.atCenterOf(pos);
        for (int cx = from.x; cx <= to.x; cx++) {
            for (int cz = from.z; cz <= to.z; cz++) {
                if (!level.hasChunk(cx, cz)) continue;
                for (BlockPos found : level.getChunk(cx, cz).getBlockEntities().keySet()) {
                    double distance = found.distToCenterSqr(center);
                    if (distance >= bestSqr || !SmallShipsBridge.isDockyard(level, found)) continue;
                    best = found;
                    bestSqr = distance;
                }
            }
        }
        return best;
    }

    /** The dockyards of Small Ships in the loaded chunks of the claim. */
    public static List<BlockPos> findDockyards(ServerLevel level, RecruitsClaim claim) {
        List<BlockPos> found = new ArrayList<>();
        for (ChunkPos chunkPos : claim.getClaimedChunks()) {
            if (!level.hasChunk(chunkPos.x, chunkPos.z)) continue;
            LevelChunk chunk = level.getChunk(chunkPos.x, chunkPos.z);
            for (BlockEntity entity : chunk.getBlockEntities().values()) {
                BlockPos pos = entity.getBlockPos();
                if (SmallShipsBridge.isDockyard(level, pos)) found.add(pos);
            }
        }
        return found;
    }

    /**
     * Open water off a claim, for a ship on a mission there (a blockade, the defence from the water): in the claim
     * or at most maxChunks from it, nearest to the claim first, at least spacing blocks apart, count at most.
     * @param spots    what was found
     * @param complete every chunk that was to be looked at is loaded: nothing found means there is no such water
     */
    public record SeaSpots(List<BlockPos> spots, boolean complete) {}

    public static SeaSpots seaNear(ServerLevel level, RecruitsClaim claim, int maxChunks, int count, double spacing) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            minX = Math.min(minX, chunk.x);
            minZ = Math.min(minZ, chunk.z);
            maxX = Math.max(maxX, chunk.x);
            maxZ = Math.max(maxZ, chunk.z);
        }
        if (minX == Integer.MAX_VALUE) return new SeaSpots(List.of(), true);
        boolean complete = true;
        List<long[]> found = new ArrayList<>(); // {pos, chunk distance, squared distance to the middle}
        ChunkPos center = claim.getCenter() != null ? claim.getCenter() : claim.getClaimedChunks().get(0);
        for (int cx = minX - maxChunks; cx <= maxX + maxChunks; cx++) {
            for (int cz = minZ - maxChunks; cz <= maxZ + maxChunks; cz++) {
                ChunkPos chunk = new ChunkPos(cx, cz);
                int distance = chunkDistance(claim, chunk);
                if (distance > maxChunks) continue;
                if (!level.hasChunk(cx, cz)) {
                    complete = false;
                    continue;
                }
                for (int x = chunk.getMinBlockX() + 2; x <= chunk.getMaxBlockX(); x += 4) {
                    for (int z = chunk.getMinBlockZ() + 2; z <= chunk.getMaxBlockZ(); z += 4) {
                        BlockPos water = surfaceWater(level, x, z);
                        if (water == null || !isOpen(level, water)) continue;
                        long dx = x - center.getMiddleBlockX(), dz = z - center.getMiddleBlockZ();
                        found.add(new long[]{water.asLong(), distance, dx * dx + dz * dz});
                    }
                }
            }
        }
        found.sort((a, b) -> a[1] != b[1] ? Long.compare(a[1], b[1]) : Long.compare(a[2], b[2]));
        List<BlockPos> spots = new ArrayList<>();
        for (long[] entry : found) {
            if (spots.size() >= count) break;
            BlockPos pos = BlockPos.of(entry[0]);
            boolean apart = true;
            for (BlockPos other : spots) {
                if (other.distSqr(pos) < spacing * spacing) {
                    apart = false;
                    break;
                }
            }
            if (apart) spots.add(pos);
        }
        return new SeaSpots(spots, complete);
    }

    /** In chunks, how far the chunk is from the claim: 0 inside, 1 right next to it, ... */
    public static int chunkDistance(RecruitsClaim claim, ChunkPos chunk) {
        int best = Integer.MAX_VALUE;
        for (ChunkPos own : claim.getClaimedChunks()) {
            best = Math.min(best, Math.max(Math.abs(own.x - chunk.x), Math.abs(own.z - chunk.z)));
            if (best == 0) break;
        }
        return best;
    }

    /** All chunks of the claim are loaded: if {@link #scan} finds nothing, the claim has no water for a ship. */
    public static boolean isLoaded(ServerLevel level, RecruitsClaim claim) {
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            if (!level.hasChunk(chunk.x, chunk.z)) return false;
        }
        return !claim.getClaimedChunks().isEmpty();
    }

    /**
     * The upkeep of the claim becomes the upkeep of the leader: the Upkeep post of its governor nearest to the
     * harbour, else a storage or kitchen of Workers in the claim. The harbour routine of the captain takes his crew
     * there, for food, arrows and the materials of the repair.
     * @return false if the claim has none
     */
    public static boolean applyUpkeep(ServerLevel level, AbstractRecruitEntity leader, RecruitsClaim claim, BlockPos harbour) {
        GovernorManager governors = GovernorManager.get();
        ClaimGovernorData data = governors == null ? null : governors.getData(claim.getUUID());
        GovernorPost post = data == null ? null : data.getNearest(GovernorPost.Type.UPKEEP, Vec3.atCenterOf(harbour));
        if (post != null) {
            GovernorGarrison.setUpkeep(leader, post);
            return true;
        }
        Entity best = null;
        double bestSqr = Double.MAX_VALUE;
        for (Entity entity : level.getEntities((Entity) null, new AABB(harbour).inflate(WORKERS_UPKEEP_SEARCH),
                entity -> entity.isAlive() && entity instanceof Container && isWorkersStore(entity))) {
            if (!GovernorManager.isInClaim(claim, entity.blockPosition())) continue;
            double distance = entity.distanceToSqr(Vec3.atCenterOf(harbour));
            if (distance < bestSqr) {
                bestSqr = distance;
                best = entity;
            }
        }
        if (best == null) return false;
        if (!best.getUUID().equals(leader.getUpkeepUUID())) {
            leader.setUpkeepUUID(Optional.of(best.getUUID()));
            leader.clearUpkeepPos();
        }
        return true;
    }

    /** Entities of Workers whose name says storage or kitchen. */
    private static boolean isWorkersStore(Entity entity) {
        ResourceLocation key = EntityType.getKey(entity.getType());
        if (key == null || !"workers".equals(key.getNamespace())) return false;
        String path = key.getPath();
        return path.contains("storage") || path.contains("kitchen");
    }
}
