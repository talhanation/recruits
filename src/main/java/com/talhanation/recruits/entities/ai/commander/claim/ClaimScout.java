package com.talhanation.recruits.entities.ai.commander.claim;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.governor.ClaimGovernorData;
import com.talhanation.recruits.governor.GovernorManager;
import com.talhanation.recruits.governor.GovernorPost;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import com.talhanation.recruits.world.RecruitsFaction;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.scores.Team;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * What the commander knows about a claim: where its border runs, where the gates are, which spots near the border
 * stand high, and where its core is. Read once when he arrives ({@link #survey}), only from chunks that are loaded.
 * <p>
 * Also answers the questions of the siege rules (see {@code ClaimEvents#classifyEntities}): who counts as attacker
 * and who as defender of a claim.
 */
public final class ClaimScout {
    /** Spots up to this far inside the border count as near the border (blocks). */
    private static final int BORDER_DEPTH = 8;
    /** A spot this much higher than the ground around the border counts as high (blocks). */
    private static final int HIGH_GROUND = 4;
    /** Gates are looked for this far above and below the ground. */
    private static final int GATE_HEIGHT = 3;
    /** At most this many high spots are kept. */
    private static final int MAX_HIGH_SPOTS = 48;
    /** High spots this close to a post of the governor are his, not ours (blocks, squared). */
    private static final double POST_CLEARANCE_SQR = 3.0D * 3.0D;

    /** Going inward, a rise of this many blocks stops a man: a wall, a cliff. */
    private static final int BARRIER_STEP = 2;
    /** Only if this share of the border is walled are the gaps in it holes; an open claim has no holes. */
    private static final double WALLED_SHARE = 0.5D;
    /** Open border columns this close together are one hole (blocks, squared). */
    private static final double OPENING_MERGE_SQR = 4.0D * 4.0D;

    /**
     * A place where one gets in: a gate, or a hole in the wall (where the border is walled for the most part).
     * {@code spot} is just inside, {@code inward} points into the claim, {@code width} counts its border columns.
     */
    public record Opening(Vec3 spot, Vec3 inward, int width, boolean gate) {}

    private final RecruitsClaim claim;
    private final List<Opening> openings = new ArrayList<>();
    private final Set<ChunkPos> chunks = new HashSet<>();
    private final List<BlockPos> gates = new ArrayList<>();
    private final List<BlockPos> highSpots = new ArrayList<>();
    private final List<BlockPos> borderSpots = new ArrayList<>();
    private BlockPos core;
    private boolean surveyed;

    public ClaimScout(RecruitsClaim claim) {
        this.claim = claim;
        this.chunks.addAll(claim.getClaimedChunks());
        ChunkPos center = claim.getCenter() != null ? claim.getCenter() : claim.getClaimedChunks().get(0);
        this.core = center.getMiddleBlockPosition(64);
    }

    public RecruitsClaim getClaim() {
        return this.claim;
    }

    ///////////////////////////////////SURVEY/////////////////////////////////////////

    /** Border, gates, high spots and core. Chunks that are not loaded are left out. */
    public void survey(ServerLevel level) {
        this.gates.clear();
        this.highSpots.clear();
        this.borderSpots.clear();
        this.openings.clear();
        List<Vec3[]> holes = new ArrayList<>();
        List<Vec3[]> gateways = new ArrayList<>();
        int walled = 0, border = 0;

        this.core = this.findCore(level);

        List<BlockPos> nearBorder = new ArrayList<>();
        long heightSum = 0;
        for (ChunkPos chunk : this.chunks) {
            if (!level.hasChunk(chunk.x, chunk.z)) continue;
            for (int dx = 0; dx < 16; dx++) {
                for (int dz = 0; dz < 16; dz++) {
                    int x = chunk.getMinBlockX() + dx;
                    int z = chunk.getMinBlockZ() + dz;
                    int depth = this.depthInside(x, z);
                    if (depth > BORDER_DEPTH) continue;

                    int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
                    BlockPos ground = new BlockPos(x, y, z);
                    nearBorder.add(ground);
                    heightSum += y;
                    if (depth == 0) {
                        this.borderSpots.add(ground);
                        this.findGate(level, ground);
                        int found = this.scanInward(level, x, z, holes, gateways);
                        if (found >= 0) {
                            border++;
                            if (found == 1) walled++;
                        }
                    }
                }
            }
        }
        // gates always; the holes only in a border that is walled for the most part
        this.merge(gateways, true);
        if (border > 0 && walled >= border * WALLED_SHARE) this.merge(holes, false);

        if (nearBorder.isEmpty()) {
            this.surveyed = true;
            return;
        }

        // high spots: clearly above the average of the border ground, and not on a post of the governor
        double average = (double) heightSum / nearBorder.size();
        List<Vec3> posts = this.governorPosts();
        for (BlockPos spot : nearBorder) {
            if (spot.getY() < average + HIGH_GROUND) continue;
            if (this.nearPost(spot, posts)) continue;
            if (isWet(level, spot)) continue;
            this.highSpots.add(spot);
        }
        this.highSpots.sort((a, b) -> Integer.compare(b.getY(), a.getY()));
        this.thinOut(this.highSpots, 3.0D, MAX_HIGH_SPOTS);
        this.surveyed = true;
    }

    /** How many blocks a column lies inside the border: 0 = right at it. */
    private int depthInside(int x, int z) {
        int depth = 0;
        while (depth <= BORDER_DEPTH) {
            int d = depth + 1;
            if (!this.contains(x + d, z) || !this.contains(x - d, z) || !this.contains(x, z + d) || !this.contains(x, z - d)) return depth;
            depth++;
        }
        return depth;
    }

    /**
     * From a border column inward ({@link #BORDER_DEPTH} blocks): walled if the ground rises {@link #BARRIER_STEP}
     * blocks at once on the way - a wall or a cliff. A door or a fence gate on the way makes it a gate.
     * @return 1 walled, 0 open (added to holes or gateways), -1 unknown (not loaded or no way inward)
     */
    private int scanInward(ServerLevel level, int x, int z, List<Vec3[]> holes, List<Vec3[]> gateways) {
        int[] out = this.outward(x, z);
        if (out[0] == 0 && out[1] == 0) return -1;
        int ix = -out[0], iz = -out[1];
        Vec3 inward = new Vec3(ix, 0.0D, iz);
        int last = Integer.MIN_VALUE;
        boolean barrier = false;
        for (int d = 0; d <= BORDER_DEPTH; d++) {
            int cx = x + ix * d, cz = z + iz * d;
            if (!this.contains(cx, cz) || !level.hasChunk(cx >> 4, cz >> 4)) break;
            int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, cx, cz);
            BlockPos gate = this.gateAt(level, new BlockPos(cx, y, cz));
            if (gate != null) {
                gateways.add(new Vec3[]{Vec3.atBottomCenterOf(gate).add(inward.scale(2.0D)), inward});
                return 0;
            }
            if (last != Integer.MIN_VALUE && y - last >= BARRIER_STEP) barrier = true;
            // water: no way in on foot, and no place to stand guard
            if (isWet(level, new BlockPos(cx, y, cz))) barrier = true;
            last = y;
        }
        if (last == Integer.MIN_VALUE) return -1;
        if (barrier) return 1;
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x + ix * 3, z + iz * 3);
        holes.add(new Vec3[]{new Vec3(x + ix * 3 + 0.5D, y, z + iz * 3 + 0.5D), inward});
        return 0;
    }

    /** A door or fence gate up to {@link #GATE_HEIGHT} around this ground, or null. */
    @Nullable
    private BlockPos gateAt(ServerLevel level, BlockPos ground) {
        for (int dy = -GATE_HEIGHT; dy <= GATE_HEIGHT; dy++) {
            BlockState state = level.getBlockState(ground.above(dy));
            if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock) return ground.above(dy).immutable();
        }
        return null;
    }

    /** Open columns close together become one opening, at their middle. */
    private void merge(List<Vec3[]> columns, boolean gate) {
        List<List<Vec3[]>> groups = new ArrayList<>();
        for (Vec3[] column : columns) {
            List<Vec3[]> home = null;
            for (List<Vec3[]> group : groups) {
                for (Vec3[] other : group) {
                    if (other[0].distanceToSqr(column[0]) <= OPENING_MERGE_SQR) {
                        home = group;
                        break;
                    }
                }
                if (home != null) break;
            }
            if (home == null) {
                home = new ArrayList<>();
                groups.add(home);
            }
            home.add(column);
        }
        for (List<Vec3[]> group : groups) {
            Vec3 spot = Vec3.ZERO, inward = Vec3.ZERO;
            for (Vec3[] column : group) {
                spot = spot.add(column[0]);
                inward = inward.add(column[1]);
            }
            spot = spot.scale(1.0D / group.size());
            inward = inward.lengthSqr() < 1.0E-4D ? new Vec3(1.0D, 0.0D, 0.0D) : inward.normalize();
            this.openings.add(new Opening(spot, inward, group.size(), gate));
        }
    }

    private void findGate(ServerLevel level, BlockPos ground) {
        for (int dy = -GATE_HEIGHT; dy <= GATE_HEIGHT; dy++) {
            BlockPos pos = ground.above(dy);
            BlockState state = level.getBlockState(pos);
            if (state.getBlock() instanceof DoorBlock || state.getBlock() instanceof FenceGateBlock) {
                for (BlockPos gate : this.gates) {
                    if (gate.distSqr(pos) < 16) return; // the same gate, one block further
                }
                this.gates.add(pos.immutable());
                return;
            }
        }
    }

    /** The middle of the claim: the treasury of its governor, else the middle of its center chunk. */
    private BlockPos findCore(ServerLevel level) {
        GovernorManager governors = GovernorManager.get();
        ClaimGovernorData data = governors == null ? null : governors.getData(this.claim.getUUID());
        if (data != null && data.getTreasuryPos() != null) return data.getTreasuryPos();

        ChunkPos center = this.claim.getCenter() != null ? this.claim.getCenter() : this.claim.getClaimedChunks().get(0);
        int x = center.getMiddleBlockX();
        int z = center.getMiddleBlockZ();
        if (!level.hasChunk(center.x, center.z)) return new BlockPos(x, this.core.getY(), z);
        int y = level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
        // a pond in the middle of the claim: the core is the nearest dry ground
        return dryGround(level, new BlockPos(x, y, z), CORE_DRY_SEARCH);
    }

    /** How far from the middle of the claim the core may move to find dry ground (blocks). */
    private static final int CORE_DRY_SEARCH = 32;

    /** Water or lava stands at the feet or right below. */
    public static boolean isWet(net.minecraft.world.level.Level level, BlockPos feet) {
        return !level.getFluidState(feet).isEmpty() || !level.getFluidState(feet.below()).isEmpty();
    }

    /**
     * The spot itself if it is dry, else the nearest dry ground around it (heightmap columns, loaded chunks only,
     * up to {@code radius} blocks). Nobody of the commander's army is sent to stand in water.
     */
    public static BlockPos dryGround(net.minecraft.world.level.Level level, BlockPos spot, int radius) {
        if (!isWet(level, spot)) return spot;
        for (int r = 1; r <= radius; r++) {
            BlockPos best = null;
            double bestDistance = Double.MAX_VALUE;
            for (int dx = -r; dx <= r; dx++) {
                for (int dz = -r; dz <= r; dz++) {
                    if (Math.max(Math.abs(dx), Math.abs(dz)) != r) continue; // the ring only
                    int x = spot.getX() + dx, z = spot.getZ() + dz;
                    if (!level.hasChunk(x >> 4, z >> 4)) continue;
                    BlockPos ground = new BlockPos(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z), z);
                    if (isWet(level, ground)) continue;
                    double distance = dx * dx + dz * dz;
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        best = ground;
                    }
                }
            }
            if (best != null) return best;
        }
        return spot;
    }

    private List<Vec3> governorPosts() {
        List<Vec3> posts = new ArrayList<>();
        GovernorManager governors = GovernorManager.get();
        ClaimGovernorData data = governors == null ? null : governors.getData(this.claim.getUUID());
        if (data == null) return posts;
        for (GovernorPost post : data.getPosts()) {
            if (post.getType().isGuardPost()) posts.add(post.getStandPos());
        }
        return posts;
    }

    private boolean nearPost(BlockPos spot, List<Vec3> posts) {
        Vec3 center = Vec3.atBottomCenterOf(spot);
        for (Vec3 post : posts) {
            if (post.distanceToSqr(center) <= POST_CLEARANCE_SQR) return true;
        }
        return false;
    }

    /** Keeps the first spots and drops those too close to a kept one. */
    private void thinOut(List<BlockPos> spots, double gap, int max) {
        List<BlockPos> kept = new ArrayList<>();
        double gapSqr = gap * gap;
        for (BlockPos spot : spots) {
            boolean free = true;
            for (BlockPos other : kept) {
                if (other.distSqr(spot) < gapSqr) {
                    free = false;
                    break;
                }
            }
            if (free) kept.add(spot);
            if (kept.size() >= max) break;
        }
        spots.clear();
        spots.addAll(kept);
    }

    ///////////////////////////////////QUESTIONS/////////////////////////////////////////

    public boolean isSurveyed() {
        return this.surveyed;
    }

    public BlockPos getCore() {
        return this.core;
    }

    public List<BlockPos> getGates() {
        return this.gates;
    }

    /** Gates and holes in the wall, see {@link Opening}. Only of chunks that were loaded at the survey. */
    public List<Opening> getOpenings() {
        return this.openings;
    }

    public List<BlockPos> getHighSpots() {
        return this.highSpots;
    }

    /** The columns right at the border, on the ground. Only of chunks that were loaded at the survey. */
    public List<BlockPos> getBorderSpots() {
        return this.borderSpots;
    }

    /**
     * Out of the claim from a border column: the first neighbour direction that leaves it.
     * @return {dx, dz}, or {0, 0} if the column is not at the border
     */
    public int[] outward(int x, int z) {
        if (!this.contains(x + 1, z)) return new int[]{1, 0};
        if (!this.contains(x - 1, z)) return new int[]{-1, 0};
        if (!this.contains(x, z + 1)) return new int[]{0, 1};
        if (!this.contains(x, z - 1)) return new int[]{0, -1};
        return new int[]{0, 0};
    }

    /** The claimed chunk nearest to this point. */
    public ChunkPos nearestChunk(Vec3 pos) {
        ChunkPos best = null;
        double bestDistance = Double.MAX_VALUE;
        for (ChunkPos chunk : this.chunks) {
            double dx = chunk.getMiddleBlockX() + 0.5D - pos.x;
            double dz = chunk.getMiddleBlockZ() + 0.5D - pos.z;
            double distance = dx * dx + dz * dz;
            if (distance < bestDistance) {
                bestDistance = distance;
                best = chunk;
            }
        }
        return best;
    }

    public boolean contains(int blockX, int blockZ) {
        return this.chunks.contains(new ChunkPos(blockX >> 4, blockZ >> 4));
    }

    public boolean contains(Vec3 pos) {
        return this.contains((int) Math.floor(pos.x), (int) Math.floor(pos.z));
    }

    /** In the claim or at most this many chunks outside of it. */
    public boolean isNear(Vec3 pos, int chunksAround) {
        int cx = ((int) Math.floor(pos.x)) >> 4;
        int cz = ((int) Math.floor(pos.z)) >> 4;
        for (ChunkPos chunk : this.chunks) {
            if (Math.abs(chunk.x - cx) <= chunksAround && Math.abs(chunk.z - cz) <= chunksAround) return true;
        }
        return false;
    }

    /** The border spot that lies farthest in this direction from the core: where an attack from there hits. */
    public BlockPos borderToward(Vec3 direction) {
        Vec3 core = Vec3.atBottomCenterOf(this.core);
        BlockPos best = null;
        double bestScore = -Double.MAX_VALUE;
        for (BlockPos spot : this.borderSpots) {
            Vec3 offset = Vec3.atBottomCenterOf(spot).subtract(core);
            double score = offset.x * direction.x + offset.z * direction.z;
            if (score > bestScore) {
                bestScore = score;
                best = spot;
            }
        }
        if (best != null) return best;
        // nothing of the border is loaded: two chunks from the core in that direction
        return BlockPos.containing(core.add(direction.scale(32.0D)));
    }

    /**
     * From which side an attack is most likely: toward the nearest claim of a faction at war with the owner.
     * @return a level direction from the core, or null if no such claim exists
     */
    @Nullable
    public Vec3 likelyAttackSide() {
        if (ClaimEvents.recruitsClaimManager == null || FactionEvents.recruitsDiplomacyManager == null) return null;
        String owner = this.claim.getOwnerFactionStringID();
        Vec3 core = Vec3.atBottomCenterOf(this.core);
        Vec3 best = null;
        double bestDistance = Double.MAX_VALUE;
        for (RecruitsClaim other : ClaimEvents.recruitsClaimManager.getAllClaims()) {
            if (other == null || other == this.claim || other.getOwnerFaction() == null || other.getCenter() == null) continue;
            if (FactionEvents.recruitsDiplomacyManager.getRelation(owner, other.getOwnerFactionStringID()) != RecruitsDiplomacyManager.DiplomacyStatus.ENEMY) continue;
            Vec3 center = Vec3.atBottomCenterOf(other.getCenter().getMiddleBlockPosition(64));
            double distance = center.distanceToSqr(core.x, 64.0D, core.z);
            if (distance < bestDistance) {
                bestDistance = distance;
                best = center;
            }
        }
        if (best == null) return null;
        Vec3 direction = new Vec3(best.x - core.x, 0.0D, best.z - core.z);
        return direction.lengthSqr() < 1.0E-4D ? null : direction.normalize();
    }

    ///////////////////////////////////RULES OF THE SIEGE/////////////////////////////////////////

    /** As in the siege tick: a member of a faction at war with the owner. */
    public static boolean isAttacker(LivingEntity entity, RecruitsClaim claim) {
        Team team = entity.getTeam();
        if (team == null || FactionEvents.recruitsFactionManager == null || FactionEvents.recruitsDiplomacyManager == null) return false;
        RecruitsFaction faction = FactionEvents.recruitsFactionManager.getFactionByStringID(team.getName());
        if (faction == null || faction.getStringID().equals(claim.getOwnerFactionStringID())) return false;
        return FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(), claim.getOwnerFactionStringID()) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY;
    }

    /** The team may defend this claim: it is the owner or an ally of the owner. */
    public static boolean mayDefend(@Nullable Team team, RecruitsClaim claim) {
        if (team == null || claim.getOwnerFaction() == null) return false;
        String owner = claim.getOwnerFactionStringID();
        if (team.getName().equals(owner)) return true;
        return FactionEvents.recruitsDiplomacyManager != null
                && FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(), owner) == RecruitsDiplomacyManager.DiplomacyStatus.ALLY;
    }
}
