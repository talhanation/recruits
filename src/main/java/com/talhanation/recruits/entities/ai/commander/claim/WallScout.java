package com.talhanation.recruits.entities.ai.commander.claim;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoorBlock;
import net.minecraft.world.level.block.FenceGateBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;

/**
 * Can the army walk into the claim from its camp, and if not, where is the wall thinnest?
 * <p>
 * Read from the ground heights along the border on the side of the camp, not with path probes: a wall is a step
 * of at least {@link #WALL_STEP} blocks up from outside, followed by a step down again within
 * {@link #MAX_THICKNESS} blocks. Ground that rises and stays up is a hill, it can be walked. A column without such
 * a wall, or a gate one can open (wooden doors, fence gates), is a way in.
 * <p>
 * Explosions only break blocks with a low resistance; a wall with obsidian and the like in it is no breach.
 */
public final class WallScout {
    public enum Access { OPEN, BREACH, CLOSED }

    /** A wall rises at least this high in one step (blocks). */
    private static final int WALL_STEP = 2;
    /** A wall is at most this thick; behind that it is a hill (blocks). */
    private static final int MAX_THICKNESS = 8;
    /** Border columns up to this much farther from the camp than the nearest one count as its side (blocks). */
    private static final double SIDE_WIDTH = 48.0D;
    /** Blocks above this resistance an explosion does not break (obsidian has 1200). */
    private static final float MAX_BREAKABLE_RESISTANCE = 100.0F;
    /** Explosion pots needed per block of wall thickness. */
    public static final int SHOTS_PER_BLOCK = 3;

    private Access access = Access.CLOSED;
    /** Where the army goes in: the gate, the gap or the breach (on the ground outside). */
    @Nullable
    private BlockPos entry;
    /** Into the claim from the entry, level. */
    private Vec3 inward = new Vec3(1.0D, 0.0D, 0.0D);
    /** What the catapults aim at: the outer face of the wall. */
    @Nullable
    private BlockPos target;
    private int thickness;
    /** The wall columns of the breach and the ground height outside them: open once they are down to it. */
    private final List<BlockPos> breachColumns = new ArrayList<>();
    private int outsideHeight;

    /** @param camp where the army stands outside */
    public void scan(ServerLevel level, ClaimScout claim, Vec3 camp) {
        this.access = Access.CLOSED;
        this.entry = null;
        this.target = null;
        this.thickness = 0;
        this.breachColumns.clear();

        List<BlockPos> side = this.campSide(claim, camp);
        if (side.isEmpty()) {
            // nothing of the border is loaded: march in and see
            this.access = Access.OPEN;
            this.entry = claim.borderToward(direction(Vec3.atBottomCenterOf(claim.getCore()), camp));
            this.inward = direction(camp, Vec3.atBottomCenterOf(claim.getCore()));
            return;
        }

        // a gate one can open: the best way in
        for (BlockPos gate : claim.getGates()) {
            BlockState state = level.getBlockState(gate);
            boolean opens = state.getBlock() instanceof FenceGateBlock || (state.getBlock() instanceof DoorBlock && !state.is(Blocks.IRON_DOOR));
            if (opens && this.onSide(gate, side)) {
                this.open(gate, claim, camp);
                return;
            }
        }

        BlockPos bestBreach = null;
        int bestThickness = Integer.MAX_VALUE;
        double bestDistance = Double.MAX_VALUE;
        double gapDistance = Double.MAX_VALUE;
        int bestOutside = 0;
        int[] bestOut = null;

        for (BlockPos column : side) {
            int[] out = claim.outward(column.getX(), column.getZ());
            if (out[0] == 0 && out[1] == 0) continue;
            Wall wall = this.measure(level, column, out);
            double distance = Vec3.atBottomCenterOf(column).distanceToSqr(camp.x, column.getY(), camp.z);

            if (wall == null) {
                // no wall here: the nearest gap is the way in
                if (distance < gapDistance) {
                    this.access = Access.OPEN;
                    gapDistance = distance;
                    this.entry = column;
                }
                continue;
            }
            if (this.access == Access.OPEN || !wall.breakable) continue;
            if (wall.thickness < bestThickness || (wall.thickness == bestThickness && distance < bestDistance)) {
                bestThickness = wall.thickness;
                bestDistance = distance;
                bestBreach = wall.outerFace;
                bestOutside = wall.outsideHeight;
                bestOut = out;
            }
        }

        if (this.access == Access.OPEN && this.entry != null) {
            this.open(this.entry, claim, camp);
            return;
        }
        if (bestBreach == null || bestOut == null) return; // CLOSED: no wall that can be broken

        this.access = Access.BREACH;
        this.thickness = bestThickness;
        this.outsideHeight = bestOutside;
        this.target = bestBreach.above();
        this.inward = new Vec3(-bestOut[0], 0.0D, -bestOut[1]);
        this.entry = new BlockPos(bestBreach.getX() + bestOut[0] * 2, bestOutside, bestBreach.getZ() + bestOut[1] * 2);
        for (int i = 0; i < bestThickness; i++) {
            this.breachColumns.add(new BlockPos(bestBreach.getX() - bestOut[0] * i, 0, bestBreach.getZ() - bestOut[1] * i));
        }
    }

    private void open(BlockPos entry, ClaimScout claim, Vec3 camp) {
        this.access = Access.OPEN;
        this.entry = entry;
        this.inward = direction(Vec3.atBottomCenterOf(entry), Vec3.atBottomCenterOf(claim.getCore()));
    }

    /** The border columns on the side of the camp. */
    private List<BlockPos> campSide(ClaimScout claim, Vec3 camp) {
        List<BlockPos> side = new ArrayList<>();
        double nearest = Double.MAX_VALUE;
        for (BlockPos spot : claim.getBorderSpots()) {
            nearest = Math.min(nearest, Math.sqrt(horizontal(spot, camp)));
        }
        for (BlockPos spot : claim.getBorderSpots()) {
            if (Math.sqrt(horizontal(spot, camp)) <= nearest + SIDE_WIDTH) side.add(spot);
        }
        return side;
    }

    private boolean onSide(BlockPos gate, List<BlockPos> side) {
        for (BlockPos spot : side) {
            int dx = spot.getX() - gate.getX();
            int dz = spot.getZ() - gate.getZ();
            if (dx * dx + dz * dz <= 4) return true;
        }
        return false;
    }

    private record Wall(int thickness, BlockPos outerFace, int outsideHeight, boolean breakable) {
    }

    /**
     * Walks from three blocks outside the border inward and looks for a wall.
     * @return null if there is none (open ground or a hill)
     */
    @Nullable
    private Wall measure(ServerLevel level, BlockPos column, int[] out) {
        int startX = column.getX() + out[0] * 3;
        int startZ = column.getZ() + out[1] * 3;
        if (!level.hasChunk(startX >> 4, startZ >> 4)) return null;
        int outside = height(level, startX, startZ);
        int previous = outside;

        int wallStart = -1;
        for (int step = 1; step <= 3 + MAX_THICKNESS + 2; step++) {
            int x = startX - out[0] * step;
            int z = startZ - out[1] * step;
            if (!level.hasChunk(x >> 4, z >> 4)) return null;
            int y = height(level, x, z);

            if (wallStart < 0) {
                if (y - previous >= WALL_STEP) wallStart = step;
            } else if (previous - y >= WALL_STEP || y <= outside + 1) {
                int thickness = step - wallStart;
                if (thickness > MAX_THICKNESS) return null;
                BlockPos face = new BlockPos(startX - out[0] * wallStart, outside, startZ - out[1] * wallStart);
                return new Wall(thickness, face, outside, this.breakable(level, face, out, thickness));
            }
            if (wallStart >= 0 && step - wallStart > MAX_THICKNESS) return null; // it stays up: a hill
            previous = y;
        }
        return null;
    }

    private boolean breakable(ServerLevel level, BlockPos face, int[] out, int thickness) {
        for (int i = 0; i < thickness; i++) {
            int x = face.getX() - out[0] * i;
            int z = face.getZ() - out[1] * i;
            int top = height(level, x, z);
            for (int y = face.getY(); y < top; y++) {
                BlockPos pos = new BlockPos(x, y, z);
                BlockState state = level.getBlockState(pos);
                if (state.getBlock().getExplosionResistance() > MAX_BREAKABLE_RESISTANCE) return false;
            }
        }
        return true;
    }

    /** The breach is open once its wall columns are down to the ground outside (one block left is enough to climb). */
    public boolean isBreachOpen(ServerLevel level) {
        if (this.access != Access.BREACH) return this.access == Access.OPEN;
        for (BlockPos column : this.breachColumns) {
            if (!level.hasChunk(column.getX() >> 4, column.getZ() >> 4)) return false;
            if (height(level, column.getX(), column.getZ()) > this.outsideHeight + 1) return false;
        }
        return true;
    }

    private static int height(ServerLevel level, int x, int z) {
        return level.getHeight(Heightmap.Types.MOTION_BLOCKING_NO_LEAVES, x, z);
    }

    private static double horizontal(BlockPos pos, Vec3 to) {
        double dx = pos.getX() + 0.5D - to.x;
        double dz = pos.getZ() + 0.5D - to.z;
        return dx * dx + dz * dz;
    }

    static Vec3 direction(Vec3 from, Vec3 to) {
        Vec3 flat = new Vec3(to.x - from.x, 0.0D, to.z - from.z);
        return flat.lengthSqr() < 1.0E-4D ? new Vec3(1.0D, 0.0D, 0.0D) : flat.normalize();
    }

    public Access getAccess() {
        return this.access;
    }

    @Nullable
    public BlockPos getEntry() {
        return this.entry;
    }

    public Vec3 getInward() {
        return this.inward;
    }

    @Nullable
    public BlockPos getTarget() {
        return this.target;
    }

    public int getThickness() {
        return this.thickness;
    }
}
