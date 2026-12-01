package com.talhanation.recruits.governor;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.ai.commander.claim.ClaimScout;
import com.talhanation.recruits.world.RecruitsClaim;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.registries.ForgeRegistries;

import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Set;

/**
 * The Governor sets his posts himself, if the player lets him ({@link ClaimGovernorData#isAutoPosts()}):
 * <ul>
 *     <li>archers on the walls - the high spots near the border that the commander's {@link ClaimScout} finds,</li>
 *     <li>soldiers behind the gates and in the holes of the wall,</li>
 *     <li>patrol points spread over the streets of the claim (paths, gravel, cobblestone).</li>
 * </ul>
 * Only as many as the garrison can hold: never more archer posts than archers, at most {@link #MELEE_SHARE} of the
 * soldiers at the gates - the rest is the reserve, and from it come the patrols. He plans again when the garrison
 * changes, and every {@link #REPLAN_TICKS} anyway (walls get built, gates move). A post that is still right stays
 * where it is, with its guard. Posts of the player are never touched.
 */
public final class GovernorAutoPosts {

    private static final long REPLAN_TICKS = 5L * 60L * 20L;
    private static final double MELEE_SHARE = 0.6D;
    /** At most this many archer posts on the walls, and this many patrol points. */
    private static final int MAX_RANGED = 16;
    private static final int MAX_PATROL = 8;
    /** Patrol points lie at least this far apart (blocks). */
    private static final double PATROL_SPACING = 20.0D;
    /** Every this many blocks a column is looked at for a street. */
    private static final int STREET_STEP = 4;
    /** A post that is to stay where one is wanted may lie this far from it (blocks, squared). */
    private static final double SAME_PLACE_SQR = 3.0D * 3.0D;
    /** No automatic post this close to one of the player (blocks, squared). */
    private static final double NEAR_PLAYER_POST_SQR = 4.0D * 4.0D;
    /** Behind a gate, inside (blocks), and how far the two guards stand apart. */
    private static final double GATE_INSIDE = 3.0D;
    private static final double GATE_SIDE = 1.0D;

    private static final Set<Block> STREETS = Set.of(Blocks.DIRT_PATH, Blocks.GRAVEL, Blocks.COBBLESTONE,
            Blocks.MOSSY_COBBLESTONE, Blocks.STONE_BRICKS, Blocks.MOSSY_STONE_BRICKS, Blocks.SMOOTH_STONE,
            Blocks.POLISHED_ANDESITE, Blocks.COBBLESTONE_SLAB, Blocks.STONE_BRICK_SLAB);

    private GovernorAutoPosts() {
    }

    /** Called by the Governor now and then; plans only when it is time or the garrison changed. */
    public static void update(ServerLevel level, RecruitsClaim claim, ClaimGovernorData data, List<AbstractRecruitEntity> garrison) {
        if (!data.isAutoPosts()) {
            removeAll(data);
            return;
        }
        int melee = 0, ranged = 0;
        for (AbstractRecruitEntity recruit : garrison) {
            GovernorUnitType type = GovernorUnitType.of(recruit);
            if (type == null) continue;
            if (type.fitsPost(GovernorPost.Type.MELEE)) melee++;
            else if (type.fitsPost(GovernorPost.Type.RANGED)) ranged++;
        }
        int key = melee * 10000 + ranged;
        long now = level.getGameTime();
        if (key == data.autoPostsPlannedFor && now - data.autoPostsPlannedAt < REPLAN_TICKS) return;

        ClaimScout scout = new ClaimScout(claim);
        scout.survey(level);
        if (!scout.isSurveyed()) return;
        data.autoPostsPlannedAt = now;
        data.autoPostsPlannedFor = key;

        List<BlockPos> rangedSpots = new ArrayList<>();
        for (BlockPos spot : scout.getHighSpots()) {
            if (rangedSpots.size() >= Math.min(MAX_RANGED, ranged)) break;
            rangedSpots.add(spot);
        }
        int meleeBudget = (int) Math.floor(melee * MELEE_SHARE);
        List<BlockPos> meleeSpots = new ArrayList<>();
        // the gates first, two each, then the holes, one each
        for (ClaimScout.Opening opening : scout.getOpenings()) {
            if (!opening.gate()) continue;
            Vec3 inside = opening.spot().add(opening.inward().scale(GATE_INSIDE));
            Vec3 side = new Vec3(-opening.inward().z, 0.0D, opening.inward().x).scale(GATE_SIDE);
            addSpot(level, meleeSpots, inside.add(side), meleeBudget);
            addSpot(level, meleeSpots, inside.subtract(side), meleeBudget);
        }
        for (ClaimScout.Opening opening : scout.getOpenings()) {
            if (!opening.gate()) addSpot(level, meleeSpots, opening.spot(), meleeBudget);
        }
        List<BlockPos> patrolSpots = streetPoints(level, claim, scout);

        reconcile(data, GovernorPost.Type.RANGED, rangedSpots);
        reconcile(data, GovernorPost.Type.MELEE, meleeSpots);
        reconcile(data, GovernorPost.Type.PATROL, patrolSpots);
    }

    /** The automatic posts go; those of the player stay. */
    public static void removeAll(ClaimGovernorData data) {
        data.getPosts().removeIf(GovernorPost::isAuto);
        data.autoPostsPlannedFor = -1;
    }

    private static void addSpot(ServerLevel level, List<BlockPos> spots, Vec3 at, int budget) {
        if (spots.size() >= budget) return;
        BlockPos ground = BlockPos.containing(at.x, at.y, at.z);
        if (level.hasChunk(ground.getX() >> 4, ground.getZ() >> 4)) {
            ground = new BlockPos(ground.getX(), level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, ground.getX(), ground.getZ()), ground.getZ());
            ground = ClaimScout.dryGround(level, ground, 6);
        }
        spots.add(ground);
    }

    /**
     * The automatic posts of this type become exactly the wanted spots: whoever stands near one stays (with his
     * guard), the others go, the missing ones are added - not where the player has a post of his own.
     */
    private static void reconcile(ClaimGovernorData data, GovernorPost.Type type, List<BlockPos> wanted) {
        List<BlockPos> missing = new ArrayList<>(wanted);
        List<GovernorPost> playerPosts = new ArrayList<>();
        for (GovernorPost post : data.getPosts()) {
            if (post.getType() == type && !post.isAuto()) playerPosts.add(post);
        }
        missing.removeIf(spot -> near(spot, playerPosts, NEAR_PLAYER_POST_SQR));

        Iterator<GovernorPost> iterator = data.getPosts().iterator();
        while (iterator.hasNext()) {
            GovernorPost post = iterator.next();
            if (post.getType() != type || !post.isAuto()) continue;
            BlockPos keep = null;
            for (BlockPos spot : missing) {
                if (spot.distSqr(post.getPos()) <= SAME_PLACE_SQR) {
                    keep = spot;
                    break;
                }
            }
            if (keep != null) missing.remove(keep);
            else iterator.remove();
        }
        for (BlockPos spot : missing) data.addPost(type, spot).setAuto(true);
    }

    private static boolean near(BlockPos spot, List<GovernorPost> posts, double distanceSqr) {
        for (GovernorPost post : posts) {
            if (post.getPos().distSqr(spot) <= distanceSqr) return true;
        }
        return false;
    }

    /**
     * Patrol points on the streets, spread over the claim: the one nearest to the core first, then always the one
     * furthest from all chosen so far, as long as it is at least {@link #PATROL_SPACING} away.
     */
    private static List<BlockPos> streetPoints(ServerLevel level, RecruitsClaim claim, ClaimScout scout) {
        List<BlockPos> streets = new ArrayList<>();
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            if (!level.hasChunk(chunk.x, chunk.z)) continue;
            for (int dx = 0; dx < 16; dx += STREET_STEP) {
                for (int dz = 0; dz < 16; dz += STREET_STEP) {
                    int x = chunk.getMinBlockX() + dx, z = chunk.getMinBlockZ() + dz;
                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos ground = new BlockPos(x, y, z);
                    if (isStreet(level.getBlockState(ground.below()).getBlock()) && !ClaimScout.isWet(level, ground)) {
                        streets.add(ground);
                    }
                }
            }
        }
        List<BlockPos> chosen = new ArrayList<>();
        if (streets.isEmpty()) return chosen;

        BlockPos core = scout.getCore();
        BlockPos first = streets.get(0);
        for (BlockPos street : streets) {
            if (street.distSqr(core) < first.distSqr(core)) first = street;
        }
        chosen.add(first);
        while (chosen.size() < MAX_PATROL) {
            BlockPos best = null;
            double bestDistance = PATROL_SPACING * PATROL_SPACING;
            for (BlockPos street : streets) {
                double distance = Double.MAX_VALUE;
                for (BlockPos point : chosen) distance = Math.min(distance, street.distSqr(point));
                if (distance > bestDistance) {
                    bestDistance = distance;
                    best = street;
                }
            }
            if (best == null) break;
            chosen.add(best);
        }
        return chosen;
    }

    /** Paths, gravel, cobblestone - and blocks of other mods whose name says path or road. */
    private static boolean isStreet(Block block) {
        if (STREETS.contains(block)) return true;
        ResourceLocation key = ForgeRegistries.BLOCKS.getKey(block);
        if (key == null) return false;
        String path = key.getPath();
        return path.contains("path") || path.contains("road");
    }
}
