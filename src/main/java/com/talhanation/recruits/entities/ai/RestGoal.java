package com.talhanation.recruits.entities.ai;

import com.talhanation.recruits.entities.AbstractRecruitEntity;
import com.talhanation.recruits.entities.ICompanion;
import com.talhanation.recruits.entities.VillagerNobleEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.navigation.PathNavigation;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.phys.Vec3;

import java.util.Comparator;
import java.util.Stack;

public class RestGoal extends Goal {
    private final AbstractRecruitEntity recruit;
    private Stack<BlockPos> stackOfBeds;
    private BlockPos sleepPos;
    private long lastCanUseCheck;
    public RestGoal(AbstractRecruitEntity recruit) {
        this.recruit = recruit;
        // while he rests no other goal walks him around
        this.setFlags(java.util.EnumSet.of(Flag.MOVE, Flag.LOOK, Flag.JUMP));
    }

    private boolean isHealth(){
        return recruit.getHealth() < recruit.getMaxHealth();
    }

    private boolean isMorale(){
        return recruit.getMorale() < 45;
    }
    private boolean canRest(){
        if(recruit instanceof ICompanion companion && companion.isAtMission()){
            return false;
        }
        else if(recruit instanceof VillagerNobleEntity){
            return this.recruit.getCommandSenderWorld().isNight();
        }
        return (recruit.getShouldRest() || this.recruit.getCommandSenderWorld().isNight()) && recruit.getFollowState() == 0 && recruit.getTarget() == null && (isMorale() || isHealth());
    }

    @Override
    public boolean canUse() {
        long i = this.recruit.getCommandSenderWorld().getGameTime();
        if (i - this.lastCanUseCheck >= 20L) {
            this.lastCanUseCheck = i;
            return this.canRest();
        }
        return false;
    }

    public boolean canContinueToUse() {
        return this.canRest();
    }

    @Override
    public void start() {
        super.start();
        this.recruit.setFollowState(0);
        this.stackOfBeds = this.getListOfBeds();

        // Der Noble schläft zuerst in seinem eigenen Bett (das Bett des Villagers, aus dem er gewählt wurde).
        if(recruit instanceof VillagerNobleEntity noble && noble.getHomeBed() != null){
            BlockPos home = noble.getHomeBed();
            BlockState state = recruit.getCommandSenderWorld().getBlockState(home);
            if(state.isBed(recruit.getCommandSenderWorld(), home, recruit) && !state.getValue(BlockStateProperties.OCCUPIED)){
                this.stackOfBeds.remove(home);
                this.stackOfBeds.push(home);
            }
        }
    }

    @Override
    public void stop() {
        super.stop();
        this.stackOfBeds.removeAllElements();
        this.recruit.stopSleeping();
        this.recruit.clearSleepingPos();
        this.recruit.setShouldRest(false);

        if(recruit instanceof VillagerNobleEntity noble){
            noble.returnToAnchor();
        }
    }

    @Override
    public void tick() {
        if (recruit.isSleeping()) {
            this.recruit.getNavigation().stop();
            this.recruit.heal(0.0025F);
            if(this.recruit.getMorale() < 60) this.recruit.setMoral(this.recruit.getMorale() + 0.0025F);
            return;
        }

        if(!stackOfBeds.isEmpty()){
            if(this.sleepPos != null){
                BlockState state = recruit.getCommandSenderWorld().getBlockState(sleepPos);
                if (state.isBed(recruit.getCommandSenderWorld(), sleepPos, recruit) && !state.getValue(BlockStateProperties.OCCUPIED)) {
                    this.goToBed(sleepPos);
                }

                else{
                    this.sleepPos = this.stackOfBeds.pop();
                }
            }
            else{
                this.sleepPos = this.stackOfBeds.pop();
            }

        }
        else stop();
    }


    private void goToBed(BlockPos bedPos) {
        if (bedPos == null) {
            return;
        }
        // Move to the bed and stay there.
        PathNavigation pathFinder = this.recruit.getNavigation();
        pathFinder.moveTo(bedPos.getX(), bedPos.getY(), bedPos.getZ(), 1D);
        this.recruit.getLookControl().setLookAt(
                bedPos.getX(),
                bedPos.getY() + 1,
                bedPos.getZ(),
                10.0F,
                (float) this.recruit.getMaxHeadXRot()
        );

        if (bedPos.distToCenterSqr(recruit.position()) <= 35) {
            // on the head part, so he lies along the bed; someone already lies there: the next bed
            BlockPos head = AbstractRecruitEntity.bedHead(recruit.getCommandSenderWorld(), bedPos);
            BlockState headState = recruit.getCommandSenderWorld().getBlockState(head);
            if (headState.hasProperty(BlockStateProperties.OCCUPIED) && headState.getValue(BlockStateProperties.OCCUPIED)) {
                this.sleepPos = null;
                return;
            }
            this.recruit.startSleeping(head);
            this.recruit.setSleepingPos(head);
            pathFinder.stop();
        }
    }

    public static final IntegerProperty MULTI_BLOCK_INDEX = IntegerProperty.create("multi_block_index", 0, 2); // Fantasy Furniture beds
    private Stack<BlockPos> getListOfBeds() {
        Stack<BlockPos> stack = new Stack<>();
        int range = 25;

        for (int x = -range; x < range; x++) {
            for (int y = -3; y < 10; y++) {
                for (int z = -range; z < range; z++) {
                    BlockPos pos = recruit.getOnPos().offset(x, y, z);
                    BlockState state = recruit.getCommandSenderWorld().getBlockState(pos);

                    if (state.isBed(recruit.getCommandSenderWorld(), pos, this.recruit) && !state.getValue(BlockStateProperties.OCCUPIED)){
                        try{
                            if (state.getValue(MULTI_BLOCK_INDEX) == 1){
                                stack.push(pos);
                            }
                            else if(state.getValue(BlockStateProperties.BED_PART) == BedPart.FOOT){
                                stack.push(pos);
                            }

                        } catch (IllegalArgumentException e){
                            stack.push(pos);
                        }
                    }
                }
            }
        }
        stack.sort(Comparator.comparing(pos -> recruit.distanceToSqr(pos.getCenter())));

        return stack;
    }


}