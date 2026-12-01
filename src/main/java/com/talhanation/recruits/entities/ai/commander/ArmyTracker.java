package com.talhanation.recruits.entities.ai.commander;

import com.talhanation.recruits.RecruitEvents;
import com.talhanation.recruits.config.RecruitsServerConfig;
import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.GovernorEntity;
import com.talhanation.recruits.entities.ICompanion;
import com.talhanation.recruits.util.NPCArmy;
import com.talhanation.recruits.world.RecruitsGroup;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * The army of a commander: every member of the group he leads, whether it is in the world right now or not.
 * <p>
 * The group is the source of truth ({@link RecruitsGroup#members} with {@link RecruitsGroup#leaderUUID} pointing at
 * this commander). A member that is not loaded is <b>missing</b>, not gone: it is looked for by its UUID every round
 * and taken in the moment it shows up - loaded later than the commander, back from an unloaded chunk, or added to
 * the group afterwards. Who dies or leaves the group drops out with the next look at the group.
 * <p>
 * Whoever is present is handed to the rest of the mod as the commander's {@link NPCArmy}, so the attack controller,
 * the simulated journey and the orders keep working on {@code leader.army} as before.
 * <p>
 * A commander whose group does not point at him (old save, or no group assigned) keeps the army he has; the tracker
 * then only passes it on, see {@link #units()}.
 */
public final class ArmyTracker {
    /** Rounds of the brain between two looks at the group. */
    private static final int GROUP_SYNC_ROUNDS = 4;
    /** Below this average morale the army is low on morale, see {@link #isMoraleLow()}. */
    private static final double LOW_MORALE = 40.0D;
    /** This close to his place in the formation a soldier counts as in place (blocks, squared). */
    private static final double IN_PLACE_SQR = 24.0D * 24.0D;
    /** Without a place in a formation: this close to the commander (blocks, squared). */
    private static final double NEAR_LEADER_SQR = 32.0D * 32.0D;

    private static final class Member {
        final UUID uuid;
        boolean present;
        @Nullable
        BlockPos lastPos;
        long lastSeen;
        /** The owner was told that this member is missing; told again only after it was back in between. */
        boolean reported;

        Member(UUID uuid, long now) {
            this.uuid = uuid;
            this.lastSeen = now;
        }
    }

    private final CommanderEntity leader;
    private final CommanderBrain brain;
    private final Map<UUID, Member> members = new LinkedHashMap<>();
    /** Present soldiers the march gave up waiting for. They count again once they are back in their place. */
    private final Set<UUID> stragglers = new HashSet<>();
    /** Members of the group who are no soldiers of the army (a governor): left out of it, see update. */
    private final Set<UUID> notSoldiers = new HashSet<>();
    private List<AbstractRecruitEntity> present = List.of();
    private boolean active;
    private int roundsSinceGroupSync = GROUP_SYNC_ROUNDS;

    ArmyTracker(CommanderBrain brain, CommanderEntity leader) {
        this.brain = brain;
        this.leader = leader;
    }

    ///////////////////////////////////UPDATE/////////////////////////////////////////

    /** One round: who belongs to the army, and who of them is here. */
    public void update(ServerLevel level, long now) {
        if (++this.roundsSinceGroupSync >= GROUP_SYNC_ROUNDS) {
            this.roundsSinceGroupSync = 0;
            this.syncWithGroup(level, now);
        }
        if (!this.active) return;

        List<AbstractRecruitEntity> found = new ArrayList<>(this.members.size());
        for (Member member : this.members.values()) {
            Entity entity = level.getEntity(member.uuid);
            if (entity instanceof GovernorEntity governor) {
                // a governor stays with his claim, even in the group: never a soldier of the army - dropped with the next look at the group
                this.release(governor);
                this.notSoldiers.add(governor.getUUID());
                this.roundsSinceGroupSync = GROUP_SYNC_ROUNDS;
                member.present = false;
                member.lastSeen = now;
                continue;
            }
            if (entity instanceof AbstractRecruitEntity recruit && recruit.isAlive() && !recruit.isGarrison()) {
                member.present = true;
                member.lastPos = recruit.blockPosition();
                member.lastSeen = now;
                member.reported = false;
                // new in the army, or loaded for the first time since the group was assigned
                if (!this.leader.getUUID().equals(recruit.getProtectUUID())) ICompanion.assignToLeaderCompanion(this.leader, recruit);
                found.add(recruit);
            } else {
                member.present = false;
            }
        }

        if (!sameUnits(found, this.present)) {
            this.present = found;
            this.publish(level);
        }
        this.reportMissing(now);
    }

    /** The members of the group are the army. Called every few rounds, the group changes rarely. */
    private void syncWithGroup(ServerLevel level, long now) {
        UUID groupId = this.leader.getGroup();
        RecruitsGroup group = groupId == null || RecruitEvents.recruitsGroupsManager == null
                ? null : RecruitEvents.recruitsGroupsManager.getGroup(groupId);

        if (group == null || !this.leader.getUUID().equals(group.leaderUUID)) {
            this.clear();
            return;
        }
        this.active = true;

        Set<UUID> inGroup = new HashSet<>(group.members);
        inGroup.remove(this.leader.getUUID());
        inGroup.removeAll(this.notSoldiers);

        // gone from the group: died, dismissed or moved to another group
        Iterator<Member> iterator = this.members.values().iterator();
        while (iterator.hasNext()) {
            Member member = iterator.next();
            if (inGroup.contains(member.uuid)) continue;
            iterator.remove();
            this.stragglers.remove(member.uuid);
            Entity entity = level.getEntity(member.uuid);
            if (entity instanceof AbstractRecruitEntity recruit && recruit.isAlive()) this.release(recruit);
        }

        for (UUID uuid : inGroup) {
            if (!this.members.containsKey(uuid)) this.members.put(uuid, new Member(uuid, now));
        }
    }

    /** The group was just handed to the commander: take everybody in right now instead of with the next round. */
    public void assign(ServerLevel level) {
        this.roundsSinceGroupSync = GROUP_SYNC_ROUNDS;
        this.update(level, level.getGameTime());
    }

    /** The group was taken from the commander. The soldiers themselves are set free by the order that did it. */
    public void clear() {
        this.active = false;
        this.members.clear();
        this.stragglers.clear();
        this.present = List.of();
    }

    /** A soldier who left the group while he marched with the army listens to his owner again. */
    private void release(AbstractRecruitEntity recruit) {
        if (!this.leader.getUUID().equals(recruit.getProtectUUID())) return;
        free(recruit);
    }

    /**
     * The soldier no longer belongs to a leader: he listens to his owner again and holds where he stands. Everything a
     * commander set on him goes too - his place in a formation, the raised shield, the pace, the command over his
     * targets. Used for the release in the screen, the death of the leader, a group taken away, and by the soldier
     * himself when he is loaded after his group was released ({@link AbstractRecruitEntity#checkLeaderBond()}).
     */
    public static void free(AbstractRecruitEntity recruit) {
        recruit.setListen(true);
        recruit.setProtectUUID(Optional.empty());
        recruit.commandedUntil = 0L;
        recruit.holdFormation = false;
        recruit.isInFormation = false;
        recruit.setShouldBlock(false);
        recruit.moveSpeed = 1.0F;
        recruit.setFollowState(2);
    }

    /** Hands the soldiers who are here to the rest of the mod, as the army of the commander. */
    private void publish(ServerLevel level) {
        List<LivingEntity> units = new ArrayList<>(this.present);
        List<UUID> uuids = new ArrayList<>(this.present.size());
        for (AbstractRecruitEntity recruit : this.present) uuids.add(recruit.getUUID());
        this.leader.army = new NPCArmy(level, units, uuids);
    }

    private static boolean sameUnits(List<AbstractRecruitEntity> a, List<AbstractRecruitEntity> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i) != b.get(i)) return false;
        }
        return true;
    }

    /** Missing for too long: the owner is told once, how many. They stay members and join again when they show up. */
    private void reportMissing(long now) {
        long timeout = RecruitsServerConfig.CommanderMissingTimeout.get();
        int count = 0;
        for (Member member : this.members.values()) {
            if (member.present || member.reported || now - member.lastSeen < timeout) continue;
            member.reported = true;
            count++;
        }
        if (count > 0) {
            this.brain.tell(false, "chat.recruits.text.commander_members_missing",
                    "%s: %s of my soldiers are missing.", this.leader.getName().getString(), count);
        }
    }

    ///////////////////////////////////QUESTIONS/////////////////////////////////////////

    /** true: the army is the group of the commander. false: he only has the army he was given the old way. */
    public boolean isActive() {
        return this.active;
    }

    /** The soldiers who are in the world right now. */
    public List<AbstractRecruitEntity> units() {
        if (this.active) return this.present;
        return this.leader.army == null ? List.of() : this.leader.army.getAllRecruitUnits();
    }

    /** All members, here or not. */
    public int size() {
        return this.active ? this.members.size() : this.units().size();
    }

    public int presentCount() {
        return this.units().size();
    }

    /** 0..1: how much of the army is in the world. */
    public double presentShare() {
        if (!this.active || this.members.isEmpty()) return 1.0D;
        return (double) this.present.size() / this.members.size();
    }

    /**
     * 0..1: how many of the soldiers who are here stand in their place. Soldiers the march gave up waiting for do
     * not count until they are back; members who are not in the world never count - nobody can wait for them.
     */
    public double cohesion() {
        int counted = 0;
        int inPlace = 0;
        for (AbstractRecruitEntity recruit : this.units()) {
            boolean ok = this.isInPlace(recruit);
            if (this.stragglers.contains(recruit.getUUID())) {
                if (!ok) continue;
                this.stragglers.remove(recruit.getUUID());
            }
            counted++;
            if (ok) inPlace++;
        }
        return counted == 0 ? 1.0D : (double) inPlace / counted;
    }

    private boolean isInPlace(AbstractRecruitEntity recruit) {
        Vec3 hold = recruit.getHoldPos();
        if (recruit.getFollowState() == 3 && hold != null) return recruit.distanceToSqr(hold) <= IN_PLACE_SQR;
        return recruit.distanceToSqr(this.leader) <= NEAR_LEADER_SQR;
    }

    /** The march goes on without those who are still not in their place. @return how many */
    public int giveUpStragglers() {
        int count = 0;
        for (AbstractRecruitEntity recruit : this.units()) {
            if (!this.isInPlace(recruit) && this.stragglers.add(recruit.getUUID())) count++;
        }
        return count;
    }

    public double averageMorale() {
        List<AbstractRecruitEntity> units = this.units();
        if (units.isEmpty()) return 100.0D;
        double sum = 0.0D;
        for (AbstractRecruitEntity recruit : units) sum += recruit.getMorale();
        return sum / units.size();
    }

    /** 0..1: the average health of the soldiers who are here, as a share of their full health. */
    public double averageHealthShare() {
        List<AbstractRecruitEntity> units = this.units();
        if (units.isEmpty()) return 1.0D;
        double sum = 0.0D;
        for (AbstractRecruitEntity recruit : units) sum += recruit.getHealth() / Math.max(1.0F, recruit.getMaxHealth());
        return sum / units.size();
    }

    /** 0..1: how many of the soldiers who are here have a morale below this. */
    public double shareBelowMorale(float morale) {
        List<AbstractRecruitEntity> units = this.units();
        if (units.isEmpty()) return 0.0D;
        int below = 0;
        for (AbstractRecruitEntity recruit : units) {
            if (recruit.getMorale() < morale) below++;
        }
        return (double) below / units.size();
    }

    /**
     * Low: the average is below 40, or nearly a third is close to useless (below 20). Then the patrol resupplies at
     * its upkeep - eating is what brings the morale back.
     */
    public boolean isMoraleLow() {
        if (this.units().isEmpty()) return false;
        return this.averageMorale() < LOW_MORALE || this.shareBelowMorale(20.0F) >= 0.3D;
    }

    /** Somebody carries food he would eat. */
    public boolean hasFood() {
        for (AbstractRecruitEntity recruit : this.units()) {
            if (recruit.hasFoodInInv()) return true;
        }
        return false;
    }

    ///////////////////////////////////DATA/////////////////////////////////////////

    public void save(CompoundTag nbt) {
        ListTag list = new ListTag();
        for (Member member : this.members.values()) {
            CompoundTag tag = new CompoundTag();
            tag.putUUID("Id", member.uuid);
            tag.putLong("LastSeen", member.lastSeen);
            tag.putBoolean("Reported", member.reported);
            if (member.lastPos != null) tag.putLong("LastPos", member.lastPos.asLong());
            list.add(tag);
        }
        nbt.put("Members", list);
    }

    public void load(CompoundTag nbt) {
        this.members.clear();
        ListTag list = nbt.getList("Members", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag tag = list.getCompound(i);
            if (!tag.hasUUID("Id")) continue;
            Member member = new Member(tag.getUUID("Id"), tag.getLong("LastSeen"));
            member.reported = tag.getBoolean("Reported");
            if (tag.contains("LastPos")) member.lastPos = BlockPos.of(tag.getLong("LastPos"));
            this.members.put(member.uuid, member);
        }
        // whether the group still points at this commander is found out with the first round
        this.roundsSinceGroupSync = GROUP_SYNC_ROUNDS;
    }
}
