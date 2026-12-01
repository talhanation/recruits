package com.talhanation.recruits.entities.ai.controller.ship;

import com.talhanation.recruits.ClaimEvents;
import com.talhanation.recruits.FactionEvents;
import com.talhanation.recruits.entities.AbstractLeaderEntity;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CaptainEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.ai.commander.CommanderBrain;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.entities.ai.commander.claim.ClaimScout;
import com.talhanation.recruits.governor.ClaimGovernorData;
import com.talhanation.recruits.governor.ClaimHarbour;
import com.talhanation.recruits.governor.GovernorManager;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import com.talhanation.recruits.world.SeaRoute;
import com.talhanation.recruits.world.SimulatedTravelManager;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.scores.Team;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * A captain's mission at a claim, from the Defend and Siege tabs of his screen - the same choices as a commander's:
 * the claim and the risk, plus whether he may hand over his soldiers.
 * <pre>
 * SIEGE (B)   off the coast of an enemy claim: on the move from spot to spot at range, never lying still (B1); the
 *             guns take what comes, ships first in reach (B2, nearest first). With hand-over on and a commander of
 *             his side besieging the claim, the soldiers land and follow that commander (B3); he stays aboard (B4).
 *             Taken: he defends it from now on and gets his soldiers back (B5).
 * DEFEND (D)  off a claim of his faction or an ally: the same at sea (D1, D2). With hand-over on and the claim about
 *             to be lost - besieged, and more attackers in it than defenders - the soldiers land and follow its
 *             governor, or a commander defending it (D3); back once the siege is over.
 * </pre>
 * Water for a ship must lie in the claim or at most {@link #MAX_CHUNKS} chunks from it (B6, D4). Every movement order
 * ends the mission, so does another tab. The ship controller does the sailing and the fighting, this only says where.
 * <p>
 * The way there: from afar the claim is mostly not loaded, the water off it unknown. The sea route planner finds
 * the way over water to the first water within reach of the claim, read from the chunk files ({@link #requestWay});
 * she sails from corner to corner of it - round a peninsula rather than into the bay nearest as the crow flies.
 */
public final class CaptainMission {
    public enum Type { NONE, DEFEND, SIEGE }

    /** B6, D4: the water may lie this many chunks off the claim. */
    public static final int MAX_CHUNKS = 3;
    /** spots off the claim he moves between; blocks between them at least; blocks from one that count as there */
    private static final int SPOTS = 4;
    private static final double SPACING = 32.0D, REACHED = 24.0D;
    /** ticks between two searches for the water; between two counts of attackers and defenders */
    private static final int SCAN_INTERVAL = 600, COUNT_INTERVAL = 100;
    /** blocks around the claim a commander besieging it may stand */
    private static final double BESIEGER_RANGE = 160.0D;
    /** ticks between two requests for the way there; blocks from a corner of it that count as passed */
    private static final int WAY_RETRY = 1200;
    private static final double CORNER_REACHED = 20.0D;

    private final CaptainEntity captain;
    private Type type = Type.NONE;
    @Nullable private UUID claimId;
    private CommanderRisk risk = CommanderRisk.NORMAL;
    private boolean handOver;
    /** his soldiers are handed over right now */
    private boolean handed;
    private final List<BlockPos> spots = new ArrayList<>();
    private int spotIndex, nextScan, nextCount;
    private boolean outnumbered;
    /** the way over water to the claim, corners x, z, ...; the corner she makes for; the request it answers */
    @Nullable private int[] way;
    private int wayIndex;
    private long waySignature;
    private int nextWayRequest;
    private boolean wayWanted;
    /** the y the way was asked at - the end of a journey out of the world must stay the same point */
    private int wayY;
    /** the mission sets his follow state itself: that is no order that ends it */
    private boolean internal;

    public CaptainMission(CaptainEntity captain) {
        this.captain = captain;
    }

    public Type getType() {
        return this.type;
    }

    public boolean isActive() {
        return this.type != Type.NONE;
    }

    /** @return true while the mission itself changes his orders */
    public boolean isInternal() {
        return this.internal;
    }

    ///////////////////////////////////ORDERS/////////////////////////////////////////

    /** From the screen: defend or besiege this claim. The rules are checked here; null player: nobody to tell. */
    public void start(Type type, RecruitsClaim claim, @Nullable Player player) {
        String name = this.captain.getName().getString();
        String refused = this.refusal(type, claim);
        if (refused != null) {
            tell(player, Component.translatableWithFallback("chat.recruits.text.captain_mission_refused", "%s: I cannot do that: %s.", name,
                    Component.translatableWithFallback("chat.recruits.text.captain_mission_rule_" + refused, ruleFallback(refused), MAX_CHUNKS)));
            return;
        }
        this.type = type;
        this.claimId = claim.getUUID();
        this.handed = false;
        this.spots.clear();
        this.spotIndex = 0;
        this.nextScan = 0;
        this.nextCount = 0;
        this.forgetWay();
        // no patrol, no hold: free to move off the claim
        AbstractLeaderEntity.State state = this.captain.getLeaderState();
        if (state != AbstractLeaderEntity.State.IDLE && state != AbstractLeaderEntity.State.STOPPED) {
            this.captain.setPatrolState(AbstractLeaderEntity.State.STOPPED);
        }
        this.internal = true;
        this.captain.setFollowState(0);
        this.internal = false;
        this.apply();
        tell(player, type == Type.SIEGE
                ? Component.translatableWithFallback("chat.recruits.text.captain_mission_siege", "%s: We blockade %s from the sea.", name, claim.getName())
                : Component.translatableWithFallback("chat.recruits.text.captain_mission_defend", "%s: We defend %s from the water.", name, claim.getName()));
    }

    /** @return why not, as the end of a translation key, null if it may be done */
    @Nullable
    private String refusal(Type type, RecruitsClaim claim) {
        if (!(this.captain.level() instanceof ServerLevel level)) return "claim";
        if (!this.captain.isSteeringShip()) return "ship";
        Team team = this.captain.getTeam();
        if (claim.isRemoved || claim.isAdmin || claim.getOwnerFaction() == null || team == null) return "claim";
        if (type == Type.DEFEND && !ClaimScout.mayDefend(team, claim)) return "defend";
        if (type == Type.SIEGE && !this.atWar(team, claim)) return "war";
        ClaimHarbour.SeaSpots sea = ClaimHarbour.seaNear(level, claim, MAX_CHUNKS, SPOTS, SPACING);
        if (sea.spots().isEmpty() && sea.complete()) return "water";
        this.spots.clear();
        this.spots.addAll(sea.spots());
        return null;
    }

    private static String ruleFallback(String rule) {
        return switch (rule) {
            case "ship" -> "I need a ship for that";
            case "defend" -> "it is not a claim of my faction or of an ally";
            case "war" -> "we are not at war with this faction";
            case "water" -> "there is no water within %s chunks of the claim";
            case "sea" -> "no way over water leads to the claim";
            case "ungenerated" -> "the world is not generated up to the claim";
            default -> "this claim cannot be chosen";
        };
    }

    private boolean atWar(Team team, RecruitsClaim claim) {
        if (team.getName().equals(claim.getOwnerFactionStringID()) || FactionEvents.recruitsDiplomacyManager == null) return false;
        return FactionEvents.recruitsDiplomacyManager.getRelation(team.getName(), claim.getOwnerFactionStringID())
                == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY;
    }

    /** Ends the mission - the soldiers handed over come back. */
    public void stop() {
        if (this.type == Type.NONE) return;
        this.type = Type.NONE;
        this.claimId = null;
        this.spots.clear();
        this.forgetWay();
        if (this.handed) this.captain.shipController.recallHandedOver();
        this.handed = false;
        this.captain.shipController.setMissionPoint(null);
        this.apply();
    }

    public void setRisk(CommanderRisk risk) {
        this.risk = risk;
        this.apply();
    }

    public void setHandOver(boolean handOver) {
        this.handOver = handOver;
        this.apply();
    }

    /** What the screen shows and the controller uses. */
    private void apply() {
        this.captain.shipController.setSeriousDamage(this.type == Type.NONE ? 0.33F : switch (this.risk) {
            case CAUTIOUS -> 0.5F;
            case NORMAL -> 0.33F;
            case RISKY -> 0.2F;
        });
        this.captain.syncMission(this.type.ordinal(), this.claimId, this.risk.ordinal(), this.handOver);
    }

    ///////////////////////////////////TICK/////////////////////////////////////////

    /** Every second, server side. */
    public void tick() {
        if (this.type == Type.NONE || !(this.captain.level() instanceof ServerLevel level) || ClaimEvents.recruitsClaimManager == null) return;
        if (!this.captain.isSteeringShip()) return; // no ship (lost, ashore for the upkeep): nothing to do at sea
        RecruitsClaim claim = this.claimId == null ? null : ClaimEvents.recruitsClaimManager.getClaim(this.claimId);
        String name = this.captain.getName().getString();
        Team team = this.captain.getTeam();
        if (claim == null || claim.isRemoved || team == null) {
            this.end("claim");
            return;
        }
        if (this.type == Type.SIEGE) {
            if (team.getName().equals(claim.getOwnerFactionStringID())) {
                // B5: taken - he stays and defends it, his soldiers come back
                this.tell(Component.translatableWithFallback("chat.recruits.text.captain_mission_taken",
                        "%s: %s is ours - we stay and defend it.", name, claim.getName()));
                if (this.handed) this.captain.shipController.recallHandedOver();
                this.handed = false;
                this.type = Type.DEFEND;
                this.apply();
            } else if (!this.atWar(team, claim)) {
                this.end("war");
                return;
            }
        } else if (!ClaimScout.mayDefend(team, claim)) {
            this.end("defend");
            return;
        }

        // the way there over water, corner by corner
        int now = this.captain.tickCount;
        BlockPos corner = this.followWay(level, claim, now);
        if (corner != null) {
            this.captain.shipController.setMissionPoint(corner);
            this.handOverTick(level, claim, team);
            return;
        }

        // the water off the claim
        if (this.spots.isEmpty() && now >= this.nextScan) {
            this.nextScan = now + SCAN_INTERVAL;
            ClaimHarbour.SeaSpots sea = ClaimHarbour.seaNear(level, claim, MAX_CHUNKS, SPOTS, SPACING);
            if (sea.spots().isEmpty() && sea.complete()) {
                this.end("water");
                return;
            }
            this.spots.addAll(sea.spots());
        }
        this.captain.shipController.setMissionPoint(this.nextSpot(level, claim));

        this.handOverTick(level, claim, team);
    }

    ///////////////////////////////////THE WAY THERE/////////////////////////////////////////

    /** Blocks around the middle of the claim within which water off it counts: its size plus MAX_CHUNKS. */
    private static int goalReach(RecruitsClaim claim) {
        ChunkPos center = claim.getCenter() != null ? claim.getCenter() : claim.getClaimedChunks().get(0);
        int chunks = 0;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            chunks = Math.max(chunks, Math.max(Math.abs(chunk.x - center.x), Math.abs(chunk.z - center.z)));
        }
        return (chunks + MAX_CHUNKS) * 16 + 8;
    }

    private static BlockPos middle(RecruitsClaim claim) {
        ChunkPos center = claim.getCenter() != null ? claim.getCenter() : claim.getClaimedChunks().get(0);
        return new BlockPos(center.getMiddleBlockX(), 64, center.getMiddleBlockZ());
    }

    /**
     * @return the corner of the way she makes for, null once she is off the claim (or has no way yet and is near):
     * then she moves between the spots off it
     */
    @Nullable
    private BlockPos followWay(ServerLevel level, RecruitsClaim claim, int now) {
        Entity ship = this.captain.getVehicle();
        if (ship == null) return null;
        BlockPos middle = middle(claim);
        double off = Math.hypot(ship.getX() - middle.getX(), ship.getZ() - middle.getZ());
        int reach = goalReach(claim);
        if (this.way == null) {
            if (off <= reach + 32) return null; // there already
            if (now >= this.nextWayRequest) this.requestWay(level, claim, ship);
            return ship.blockPosition(); // she waits for the way rather than make for the nearest bay
        }
        // past the corners she has reached - or one further on that is nearer than this one
        while (this.wayIndex < this.way.length / 2) {
            double here = Math.hypot(ship.getX() - this.way[this.wayIndex * 2], ship.getZ() - this.way[this.wayIndex * 2 + 1]);
            boolean next = this.wayIndex + 1 < this.way.length / 2
                    && Math.hypot(ship.getX() - this.way[this.wayIndex * 2 + 2], ship.getZ() - this.way[this.wayIndex * 2 + 3]) < here;
            if (here > CORNER_REACHED && !next) break;
            this.wayIndex++;
        }
        if (this.wayIndex >= this.way.length / 2) return null; // there
        return new BlockPos(this.way[this.wayIndex * 2], ship.getBlockY(), this.way[this.wayIndex * 2 + 1]);
    }

    /** The way over water from her to the first water within reach of the claim, in the background. */
    private void requestWay(ServerLevel level, RecruitsClaim claim, Entity ship) {
        SimulatedTravelManager manager = SimulatedTravelManager.get();
        ShipProfile profile = this.captain.shipController.getProfile();
        this.nextWayRequest = this.captain.tickCount + WAY_RETRY;
        if (manager == null || profile == null) return;
        long signature = 31L * claim.getUUID().hashCode() + ship.getId() + this.captain.tickCount;
        this.waySignature = signature;
        this.wayWanted = true;
        UUID asker = new UUID(this.captain.getUUID().getMostSignificantBits() ^ 0x6D697373696F6EL, this.captain.getUUID().getLeastSignificantBits());
        int surface = ShipPathfinder.surfaceY(level, ship.getX(), ship.getY(), ship.getZ()) + 1;
        manager.planSeaWay(level, asker, ship.blockPosition(), middle(claim), goalReach(claim), signature,
                profile.requiredDepth, profile.tightRadius(), surface, route -> this.onWay(route, signature));
    }

    private void onWay(SeaRoute route, long signature) {
        if (!this.wayWanted || signature != this.waySignature || this.type == Type.NONE) return;
        this.wayWanted = false;
        if (route.legs() < 1 || route.leg(0).length < 2) return; // asked again after WAY_RETRY
        if (route.isPartial(0)) {
            // no water leads there - B6, D4 also from afar
            this.end(route.isUngenerated(0) ? "ungenerated" : "sea");
            return;
        }
        this.way = route.leg(0);
        this.wayIndex = 0;
        this.wayY = this.captain.getBlockY();
    }

    /** Where the way there ends - the end of a journey on out of the world; null without a way (any more). */
    @Nullable
    public BlockPos travelTarget() {
        if (this.type == Type.NONE || this.way == null || this.wayIndex >= this.way.length / 2) return null;
        return new BlockPos(this.way[this.way.length - 2], this.wayY, this.way[this.way.length - 1]);
    }

    /** The rest of the way there as corners x, z, ..., from her - for that journey. Null without one. */
    @Nullable
    public int[] wayLeft(double x, double z) {
        if (this.travelTarget() == null) return null;
        int[] left = new int[this.way.length - this.wayIndex * 2 + 2];
        left[0] = (int) Math.floor(x);
        left[1] = (int) Math.floor(z);
        System.arraycopy(this.way, this.wayIndex * 2, left, 2, this.way.length - this.wayIndex * 2);
        return left;
    }

    private void forgetWay() {
        this.way = null;
        this.wayIndex = 0;
        this.wayWanted = false;
        this.nextWayRequest = 0;
    }

    /** B1, D1: from spot to spot off the claim, never lying still. Not loaded yet: towards the claim. */
    private BlockPos nextSpot(ServerLevel level, RecruitsClaim claim) {
        if (this.spots.isEmpty()) {
            ChunkPos center = claim.getCenter() != null ? claim.getCenter() : claim.getClaimedChunks().get(0);
            return new BlockPos(center.getMiddleBlockX(), this.captain.getBlockY(), center.getMiddleBlockZ());
        }
        if (this.spotIndex >= this.spots.size()) this.spotIndex = 0;
        BlockPos spot = this.spots.get(this.spotIndex);
        Entity ship = this.captain.getVehicle();
        if (ship != null && Math.hypot(ship.getX() - spot.getX() - 0.5D, ship.getZ() - spot.getZ() - 0.5D) <= REACHED) {
            this.spotIndex = (this.spotIndex + 1) % this.spots.size();
            spot = this.spots.get(this.spotIndex);
        }
        return spot;
    }

    /** B3, D3: the switch "hand over soldiers" - to a commander besieging the claim, or to its defenders in need. */
    private void handOverTick(ServerLevel level, RecruitsClaim claim, Team team) {
        CaptainShipController ship = this.captain.shipController;
        if (this.handed && !ship.hasHandedOver()) this.handed = false; // all fallen
        if (!this.handOver) {
            if (this.handed) ship.recallHandedOver();
            this.handed = false;
            return;
        }
        String name = this.captain.getName().getString();
        if (this.type == Type.SIEGE) {
            CommanderEntity besieger = this.besieger(level, claim, team);
            if (!this.handed && besieger != null && ship.soldiersAboard() > 0) {
                int count = ship.handOver(besieger);
                this.handed = count > 0;
                if (this.handed) this.tell(Component.translatableWithFallback("chat.recruits.text.captain_handover_siege",
                        "%s: %s soldiers go ashore to %s for the siege.", name, count, besieger.getName().getString()));
            } else if (this.handed && besieger == null) {
                ship.recallHandedOver(); // the siege is over without us
                this.handed = false;
            }
            return;
        }
        int now = this.captain.tickCount;
        if (now >= this.nextCount) {
            this.nextCount = now + COUNT_INTERVAL;
            this.outnumbered = claim.isUnderSiege && this.outnumbered(level, claim, team);
        }
        if (!this.handed && this.outnumbered && ship.soldiersAboard() > 0) {
            LivingEntity receiver = this.defender(level, claim, team);
            if (receiver != null) {
                int count = ship.handOver(receiver);
                this.handed = count > 0;
                if (this.handed) this.tell(Component.translatableWithFallback("chat.recruits.text.captain_handover_defend",
                        "%s: %s is about to fall - %s soldiers go ashore to %s.", name, claim.getName(), count, receiver.getName().getString()));
            }
        } else if (this.handed && !claim.isUnderSiege) {
            ship.recallHandedOver();
            this.handed = false;
        }
    }

    /** A commander of his side besieging this claim, near it - null if none. */
    @Nullable
    private CommanderEntity besieger(ServerLevel level, RecruitsClaim claim, Team team) {
        for (CommanderEntity commander : level.getEntitiesOfClass(CommanderEntity.class, claimBox(level, claim).inflate(BESIEGER_RANGE, 0.0D, BESIEGER_RANGE),
                commander -> commander.isAlive() && commander.getTeam() != null && team.getName().equals(commander.getTeam().getName()))) {
            CommanderBrain brain = commander.getCommanderBrain();
            if (brain != null && claim.getUUID().equals(brain.siege.getClaimId())) return commander;
        }
        return null;
    }

    /** D3: its governor, else a commander defending it - null if there is none in the world. */
    @Nullable
    private LivingEntity defender(ServerLevel level, RecruitsClaim claim, Team team) {
        GovernorManager governors = GovernorManager.get();
        ClaimGovernorData data = governors == null ? null : governors.getData(claim.getUUID());
        UUID governor = data == null ? null : data.getGovernorId();
        Entity entity = governor == null ? null : level.getEntity(governor);
        if (entity instanceof LivingEntity living && living.isAlive()) return living;
        for (CommanderEntity commander : level.getEntitiesOfClass(CommanderEntity.class, claimBox(level, claim),
                commander -> commander.isAlive() && commander.isDefending() && ClaimScout.mayDefend(commander.getTeam(), claim))) {
            CommanderBrain brain = commander.getCommanderBrain();
            if (brain != null && claim.getUUID().equals(brain.defend.getClaimId())) return commander;
        }
        return null;
    }

    /** D3: more attackers in the claim than defenders. */
    private boolean outnumbered(ServerLevel level, RecruitsClaim claim, Team team) {
        int attackers = 0, defenders = 0;
        for (LivingEntity living : level.getEntitiesOfClass(LivingEntity.class, claimBox(level, claim),
                living -> living.isAlive() && GovernorManager.isInClaim(claim, living.blockPosition()))) {
            if (ClaimScout.isAttacker(living, claim)) attackers++;
            else if ((living instanceof AbstractRecruitEntity || living instanceof Player) && ClaimScout.mayDefend(living.getTeam(), claim)) defenders++;
        }
        return attackers > defenders;
    }

    private static AABB claimBox(ServerLevel level, RecruitsClaim claim) {
        int minX = Integer.MAX_VALUE, minZ = Integer.MAX_VALUE, maxX = Integer.MIN_VALUE, maxZ = Integer.MIN_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            minX = Math.min(minX, chunk.getMinBlockX());
            minZ = Math.min(minZ, chunk.getMinBlockZ());
            maxX = Math.max(maxX, chunk.getMaxBlockX() + 1);
            maxZ = Math.max(maxZ, chunk.getMaxBlockZ() + 1);
        }
        if (minX == Integer.MAX_VALUE) return new AABB(BlockPos.ZERO);
        return new AABB(minX, level.getMinBuildHeight(), minZ, maxX, level.getMaxBuildHeight(), maxZ);
    }

    private void end(String rule) {
        this.tell(Component.translatableWithFallback("chat.recruits.text.captain_mission_ended", "%s: The mission is over: %s.",
                this.captain.getName().getString(),
                Component.translatableWithFallback("chat.recruits.text.captain_mission_rule_" + rule, ruleFallback(rule), MAX_CHUNKS)));
        this.stop();
    }

    private void tell(Component message) {
        tell(this.captain.getOwner(), message);
    }

    private static void tell(@Nullable Player player, Component message) {
        if (player != null) player.sendSystemMessage(message);
    }

    ///////////////////////////////////SAVE/////////////////////////////////////////

    public void save(CompoundTag nbt) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("Type", this.type.ordinal());
        if (this.claimId != null) tag.putUUID("Claim", this.claimId);
        tag.putInt("Risk", this.risk.ordinal());
        tag.putBoolean("HandOver", this.handOver);
        tag.putBoolean("Handed", this.handed);
        nbt.put("Mission", tag);
    }

    public void load(CompoundTag nbt) {
        if (!nbt.contains("Mission")) return;
        CompoundTag tag = nbt.getCompound("Mission");
        int type = tag.getInt("Type");
        this.type = type >= 0 && type < Type.values().length ? Type.values()[type] : Type.NONE;
        this.claimId = tag.hasUUID("Claim") ? tag.getUUID("Claim") : null;
        if (this.claimId == null) this.type = Type.NONE;
        this.risk = CommanderRisk.fromIndex(tag.getInt("Risk"));
        this.handOver = tag.getBoolean("HandOver");
        this.handed = false; // the controller forgets who is ashore on loading: they follow the one they were handed to
        this.apply();
    }
}
