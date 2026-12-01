package com.talhanation.recruits.entities.ai.commander.battle;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.IRangedRecruit;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.function.Predicate;

/**
 * What the commander knows of the enemy: everybody he or one of his soldiers can see (Option 2 - no knowledge of
 * what hides behind a wall), grouped into clusters. The army fights the cluster nearest to it.
 */
public final class EnemyPicture {
    /** Enemies this close to each other belong to the same group (blocks). */
    private static final double CLUSTER_DISTANCE = 16.0D;
    /**
     * How far around the commander and his army he looks (blocks). The same as the look that starts a battle (see
     * CommanderEntity#checkForPotentialEnemies): a battle that sees less than what started it finds nobody, ends at
     * once and starts again - both armies stand there for ever.
     */
    public static final double SIGHT = 100.0D;
    /** Own soldiers who can see an enemy are looked for this close to him (blocks, squared). */
    private static final double SPOTTER_RANGE_SQR = 32.0D * 32.0D;
    /** At most this many soldiers are asked whether they see an enemy the commander does not see. */
    private static final int MAX_SPOTTERS = 3;

    /** All enemies in sight. */
    private final List<LivingEntity> enemies = new ArrayList<>();
    /**
     * The owner ordered to attack this one (see {@link #order}): he, and whoever is on his side - same faction, same
     * owner - is an enemy even if the commander would leave them alone by his aggro state.
     */
    @Nullable
    private LivingEntity ordered;
    @Nullable
    private String orderedTeam;
    @Nullable
    private UUID orderedOwner;
    /** The group the army fights, a part of {@link #enemies}. */
    private final List<LivingEntity> target = new ArrayList<>();
    @Nullable
    private Vec3 targetCenter;
    private boolean onlyMonsters;
    private int targetShooters;

    /**
     * Looks again.
     * @param own     the soldiers of the commander who are here
     * @param allowed only enemies who stand here count, e.g. in the claim the army defends; null: all
     */
    /** Order of the owner: attack him and his side. Null: the commander chooses by his aggro state again. */
    public void order(@Nullable LivingEntity target) {
        this.ordered = target;
        this.orderedTeam = target != null && target.getTeam() != null ? target.getTeam().getName() : null;
        this.orderedOwner = null;
        if (target instanceof AbstractRecruitEntity recruit) this.orderedOwner = recruit.getOwnerUUID();
        else if (target instanceof Player player) this.orderedOwner = player.getUUID();
    }

    public boolean isOrdered() {
        return this.ordered != null;
    }

    /** On the side the owner ordered to attack. Never anybody of the commander's own side. */
    private boolean onOrderedSide(CommanderEntity leader, LivingEntity candidate) {
        if (this.ordered == null) return false;
        if (candidate == this.ordered) return true;
        if (!leader.canAttack(candidate) || leader.isAlliedTo(candidate)) return false;
        if (this.orderedTeam != null && candidate.getTeam() != null && this.orderedTeam.equals(candidate.getTeam().getName())) return true;
        if (this.orderedOwner == null) return false;
        if (candidate instanceof AbstractRecruitEntity recruit) return this.orderedOwner.equals(recruit.getOwnerUUID());
        return candidate.getUUID().equals(this.orderedOwner);
    }

    /**
     * @param ignored enemies the commander leaves alone right now - let go after they fled, or standing in a claim of
     *                another faction (see CommanderBrain#ignores); never the side he was ordered to attack. Null: none
     */
    public void update(ServerLevel level, CommanderEntity leader, List<AbstractRecruitEntity> own, @Nullable Predicate<Vec3> allowed,
                       @Nullable Predicate<LivingEntity> ignored) {
        this.enemies.clear();
        this.target.clear();
        this.targetCenter = null;
        this.onlyMonsters = false;
        this.targetShooters = 0;

        Vec3 ownCenter = center(own, leader.position());
        AABB area = new AABB(ownCenter, ownCenter).inflate(SIGHT).minmax(leader.getBoundingBox().inflate(SIGHT));

        // what the soldiers are fighting right now, or what just hurt one of them, has been seen by them
        Set<LivingEntity> fought = attackersOf(own);
        for (AbstractRecruitEntity recruit : own) {
            LivingEntity target = recruit.getTarget();
            if (target != null && target.isAlive() && leader.shouldAttack(target)) fought.add(target);
        }
        // the one he was ordered to attack was pointed out to him
        if (this.ordered != null && this.ordered.isAlive()) fought.add(this.ordered);
        // what his last look around found: he saw it, it does not vanish because nobody has a clear view right now
        if (leader.enemyArmy != null) {
            for (LivingEntity known : leader.enemyArmy.getAllUnits()) {
                if (known != null && known.isAlive()) fought.add(known);
            }
        }

        Set<LivingEntity> ownSet = new HashSet<>(own);
        for (LivingEntity candidate : level.getEntitiesOfClass(LivingEntity.class, area, entity -> entity.isAlive() && entity != leader)) {
            if (ownSet.contains(candidate)) continue;
            boolean ordered = this.onOrderedSide(leader, candidate);
            if (!(leader.shouldAttack(candidate) || ordered) || IRangedRecruit.isTooDeepUnderwater(candidate)) continue;
            if (!ordered && ignored != null && ignored.test(candidate)) continue;
            if (allowed != null && !allowed.test(candidate.position())) continue;
            if (fought.contains(candidate) || isSeen(leader, own, candidate)) this.enemies.add(candidate);
        }
        if (this.enemies.isEmpty()) return;

        this.pickTargetGroup(ownCenter);
    }

    /** Who hurt one of these soldiers in the last seconds - e.g. archers shooting from where nobody sees them. */
    public static Set<LivingEntity> attackersOf(List<AbstractRecruitEntity> own) {
        Set<LivingEntity> attackers = new HashSet<>();
        for (AbstractRecruitEntity recruit : own) {
            LivingEntity attacker = recruit.getLastHurtByMob(); // vanilla forgets him after 5 seconds
            if (attacker != null && attacker.isAlive()) attackers.add(attacker);
        }
        return attackers;
    }

    /** The commander or one of his soldiers near the enemy can see him. */
    public static boolean isSeen(CommanderEntity leader, List<AbstractRecruitEntity> own, LivingEntity enemy) {
        if (leader.hasLineOfSight(enemy)) return true;
        int asked = 0;
        for (AbstractRecruitEntity recruit : own) {
            if (recruit.distanceToSqr(enemy) > SPOTTER_RANGE_SQR) continue;
            if (recruit.hasLineOfSight(enemy)) return true;
            if (++asked >= MAX_SPOTTERS) break;
        }
        return false;
    }

    /** Groups the enemies and keeps the group nearest to the army. */
    private void pickTargetGroup(Vec3 ownCenter) {
        int size = this.enemies.size();
        int[] group = new int[size];
        for (int i = 0; i < size; i++) group[i] = i;

        double joinSqr = CLUSTER_DISTANCE * CLUSTER_DISTANCE;
        for (int i = 0; i < size; i++) {
            for (int j = i + 1; j < size; j++) {
                if (this.enemies.get(i).distanceToSqr(this.enemies.get(j)) <= joinSqr) union(group, i, j);
            }
        }

        // the group of the enemy he was ordered to attack, else the one nearest to the army
        int nearest = this.ordered != null ? this.enemies.indexOf(this.ordered) : -1;
        double best = nearest >= 0 ? -1.0D : Double.MAX_VALUE;
        if (nearest < 0) nearest = 0;
        for (int i = 0; i < size && best >= 0.0D; i++) {
            double distance = this.enemies.get(i).position().distanceToSqr(ownCenter);
            if (distance < best) {
                best = distance;
                nearest = i;
            }
        }
        int root = find(group, nearest);

        boolean monsters = true;
        for (int i = 0; i < size; i++) {
            if (find(group, i) != root) continue;
            LivingEntity enemy = this.enemies.get(i);
            this.target.add(enemy);
            if (!(enemy instanceof Enemy)) monsters = false;
            if (ArmyRole.of(enemy).shoots()) this.targetShooters++;
        }
        this.onlyMonsters = monsters;
        this.targetCenter = center(this.target, ownCenter);
    }

    private static int find(int[] group, int i) {
        while (group[i] != i) {
            group[i] = group[group[i]];
            i = group[i];
        }
        return i;
    }

    private static void union(int[] group, int a, int b) {
        int rootA = find(group, a);
        int rootB = find(group, b);
        if (rootA != rootB) group[rootB] = rootA;
    }

    public static Vec3 center(List<? extends LivingEntity> units, Vec3 fallback) {
        if (units.isEmpty()) return fallback;
        double x = 0.0D, y = 0.0D, z = 0.0D;
        for (LivingEntity unit : units) {
            x += unit.getX();
            y += unit.getY();
            z += unit.getZ();
        }
        int n = units.size();
        return new Vec3(x / n, y / n, z / n);
    }

    public boolean isEmpty() {
        return this.target.isEmpty();
    }

    public List<LivingEntity> all() {
        return this.enemies;
    }

    /** The group the army fights. */
    public List<LivingEntity> target() {
        return this.target;
    }

    @Nullable
    public Vec3 targetCenter() {
        return this.targetCenter;
    }

    /** Only monsters: no line, everybody picks the next one. */
    public boolean isOnlyMonsters() {
        return this.onlyMonsters;
    }

    public int targetShooters() {
        return this.targetShooters;
    }

    /** The smallest distance between one of these soldiers and the enemy group (blocks). */
    public double distanceTo(List<? extends LivingEntity> units) {
        double best = Double.MAX_VALUE;
        for (LivingEntity unit : units) {
            for (LivingEntity enemy : this.target) {
                double distance = unit.distanceToSqr(enemy);
                if (distance < best) best = distance;
            }
        }
        return best == Double.MAX_VALUE ? Double.MAX_VALUE : Math.sqrt(best);
    }
}
