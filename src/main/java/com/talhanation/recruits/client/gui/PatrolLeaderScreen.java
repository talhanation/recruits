package com.talhanation.recruits.client.gui;

import com.talhanation.recruits.Main;
import com.talhanation.recruits.client.ClientManager;
import com.talhanation.recruits.client.gui.commander.CommanderStatusLines;
import com.talhanation.recruits.client.gui.governor.ClaimPickerScreen;
import com.talhanation.recruits.client.gui.governor.IClaimSelection;
import com.talhanation.recruits.client.gui.governor.IClaimSelection.ClaimStatus;
import com.talhanation.recruits.client.gui.widgets.ScrollDropDownMenu;
import com.talhanation.recruits.client.gui.widgets.SelectedClaimWidget;
import com.talhanation.recruits.entities.AbstractLeaderEntity;
import com.talhanation.recruits.entities.AbstractLeaderEntity.EnemyAction;
import com.talhanation.recruits.entities.AbstractLeaderEntity.InfoMode;
import com.talhanation.recruits.entities.CaptainEntity;
import com.talhanation.recruits.entities.CommanderEntity;
import com.talhanation.recruits.entities.IHasTargetPriority;
import com.talhanation.recruits.entities.ai.commander.battle.CommanderRisk;
import com.talhanation.recruits.network.*;
import com.talhanation.recruits.world.RecruitsClaim;
import com.talhanation.recruits.world.RecruitsDiplomacyManager;
import com.talhanation.recruits.world.RecruitsGroup;
import com.talhanation.recruits.world.RecruitsRoute;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.scores.Team;
import net.minecraftforge.client.gui.widget.ExtendedButton;

import javax.annotation.Nullable;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * The screen of a leader (commander, captain).
 * <pre>
 *   [ group v .................. ] [Release]
 *   ( Patrol )( Defend )( Siege )                 commander only
 *   ------------------------------------------
 *   Patrol:  [route v]  [Start][Stop]  [Report][Risk/Priority]  [On Enemy]  (captain: [Home harbour: claim][Return])
 *   Defend/Siege:  [Claim: name]  [Defend|Siege / Attack, Re-evaluate, Call off][Risk]
 *   A claim is chosen in its own list (ClaimPickerScreen), as the Governor chooses his.
 *   ------------------------------------------
 *   info: what the commander is doing, his army, the siege
 * </pre>
 * The tab of the running mission is open when the screen opens. Changing the tab stops the running mission.
 * Every button acts at once, as before.
 */
public class PatrolLeaderScreen extends RecruitsScreenBase {
    private static final MutableComponent BTN_START    = Component.translatable("gui.recruits.inv.text.start");
    private static final MutableComponent BTN_STOP     = Component.translatable("gui.recruits.inv.text.stop");
    private static final MutableComponent BTN_PAUSE    = Component.translatable("gui.recruits.inv.text.pause");
    private static final MutableComponent BTN_RESUME   = Component.translatable("gui.recruits.inv.text.resume");
    private static final MutableComponent TT_START     = Component.translatable("gui.recruits.inv.tooltip.patrol_leader_start");
    private static final MutableComponent TT_STOP      = Component.translatable("gui.recruits.inv.tooltip.patrol_leader_stop");
    private static final MutableComponent TT_PAUSE     = Component.translatable("gui.recruits.inv.tooltip.patrol_leader_pause");
    private static final MutableComponent TT_RESUME    = Component.translatable("gui.recruits.inv.tooltip.patrol_leader_resume");
    private static final Component BTN_RELEASE_GROUP = Component.translatableWithFallback("gui.recruits.leader.release_group", "Release");
    private static final Component TT_RELEASE_GROUP  = Component.translatableWithFallback("gui.recruits.leader.release_group.tooltip",
            "The group no longer follows this leader. Its soldiers stay where they are and take your orders again.");
    private static final MutableComponent BTN_RETURN_HARBOUR = Component.translatable("gui.recruits.command.text.return_harbour");
    private static final MutableComponent TT_HARBOUR         = Component.translatableWithFallback("gui.recruits.captain.tooltip.home_harbour",
            "A claim of your faction with water in it. Repair, cannon balls and food come from its upkeep and from a dockyard at its harbour. Without one he takes the nearest claim of your faction.");
    private static final MutableComponent TT_RETURN_HARBOUR  = Component.translatable("gui.recruits.command.tooltip.return_harbour");
    private static final Component TAB_PATROL = Component.translatableWithFallback("gui.recruits.commander.tab.patrol", "Patrol");
    private static final Component TAB_DEFEND = Component.translatableWithFallback("gui.recruits.commander.tab.defend", "Defend");
    private static final Component TAB_SIEGE  = Component.translatableWithFallback("gui.recruits.commander.tab.siege", "Siege");
    private static final Component TT_TAB_CHANGE = Component.translatableWithFallback("gui.recruits.commander.tooltip.tab_change",
            "Changing to this order stops the running one.");
    private static final Component BTN_CAPTAIN_DEFEND = Component.translatableWithFallback("gui.recruits.captain.text.defend", "Defend");
    private static final Component BTN_CAPTAIN_SIEGE = Component.translatableWithFallback("gui.recruits.captain.text.blockade", "Blockade");
    private static final Component BTN_CAPTAIN_STOP = Component.translatableWithFallback("gui.recruits.captain.text.stop_mission", "Stop");
    private static final Component TT_CAPTAIN_DEFEND = Component.translatableWithFallback("gui.recruits.captain.tooltip.defend",
            "He keeps moving off the claim and helps with his guns from the water. The water may lie up to 3 chunks off the claim.");
    private static final Component TT_CAPTAIN_SIEGE = Component.translatableWithFallback("gui.recruits.captain.tooltip.blockade",
            "He blockades the claim from the sea: always on the move at range, he fires at what he reaches and catches ships coming in.");
    private static final Component TT_CAPTAIN_STOP = Component.translatableWithFallback("gui.recruits.captain.tooltip.stop_mission",
            "The mission ends, soldiers handed over come back aboard.");
    private static final Component TT_HAND_OVER = Component.translatableWithFallback("gui.recruits.captain.tooltip.hand_over",
            "Siege: his soldiers land to a commander of yours besieging the claim. Defend: they land to the governor or a defending commander once the claim is about to fall. They come back when it is over.");
    private static final MutableComponent BTN_DEFEND      = Component.translatableWithFallback("gui.recruits.commander.text.defend", "Defend Claim");
    private static final MutableComponent BTN_STOP_DEFEND = Component.translatableWithFallback("gui.recruits.commander.text.stop_defend", "Stop Defending");
    private static final MutableComponent TT_DEFEND       = Component.translatableWithFallback("gui.recruits.commander.tooltip.defend",
            "Choose a claim of your faction or of an ally. The army defends it at any cost. Starting a patrol ends it.");
    private static final MutableComponent TT_STOP_DEFEND  = Component.translatableWithFallback("gui.recruits.commander.tooltip.stop_defend",
            "The army stops defending and stays where it is.");
    private static final MutableComponent BTN_SIEGE       = Component.translatableWithFallback("gui.recruits.commander.text.siege", "Siege Claim");
    private static final MutableComponent BTN_CANCEL      = Component.translatableWithFallback("gui.recruits.commander.text.cancel_siege", "Call Off Siege");
    private static final MutableComponent BTN_REEVALUATE  = Component.translatableWithFallback("gui.recruits.commander.text.reevaluate", "Re-evaluate");
    private static final MutableComponent TT_SIEGE        = Component.translatableWithFallback("gui.recruits.commander.tooltip.siege",
            "Choose a claim of a faction we are at war with. With a high chance he attacks right away, otherwise he asks you here first.");
    private static final MutableComponent TT_CANCEL       = Component.translatableWithFallback("gui.recruits.commander.tooltip.cancel_siege",
            "The army withdraws and marches back to where the siege began.");
    private static final MutableComponent TT_REEVALUATE   = Component.translatableWithFallback("gui.recruits.commander.tooltip.reevaluate",
            "The commander scouts the claim again and estimates anew.");
    private static final MutableComponent TT_ATTACK_BLOCKED = Component.translatableWithFallback("gui.recruits.commander.tooltip.attack_blocked",
            "An attack is not possible, the reason is in the chat.");
    private static final Component TT_SELECT_CLAIM = Component.translatableWithFallback("gui.recruits.commander.tooltip.select_claim",
            "Choose a claim first.");
    private static final Component TT_CHOOSE_CLAIM = Component.translatableWithFallback("gui.recruits.commander.tooltip.choose_claim",
            "Opens the list of claims.");
    private static final Component BTN_CHOOSE = Component.translatableWithFallback("gui.recruits.claim_picker.choose", "Choose");
    private static final Component TT_NOT_AT_WAR = Component.translatableWithFallback("gui.recruits.commander.claim_list.tooltip_not_at_war",
            "We are not at war with this faction. The commander never declares war himself.");
    private static final Component INFO_TITLE = Component.translatableWithFallback("gui.recruits.commander.status.title", "Status");
    private static final Component INFO_WAITING = Component.translatableWithFallback("gui.recruits.commander.status.waiting", "Asking the commander...");

    private static final ResourceLocation TEXTURE = new ResourceLocation(Main.MOD_ID, "textures/gui/professions/blank_gui.png");
    /** The panel is drawn nine-sliced from this part of the texture, so it can be bigger than it. */
    private static final int TEXTURE_W = 195;
    private static final int TEXTURE_H = 160;
    private static final int SCREEN_W = 256;
    /** The commander has the tabs and the info, the captain only the patrol. */
    private static final int SCREEN_H = 280;
    private static final int CAPTAIN_H = 180;
    private static final int PAD = 8;
    private static final int BTN_H = 18;
    private static final int ROW = BTN_H + 4;
    private static final int LINE = 10;
    private static final int SEPARATOR_COLOR = 0xFF8B8B8B;
    private static final int INACTIVE_TAB_TEXT = 0xFF9A9A9A;

    private enum Tab { PATROL, DEFEND, SIEGE }

    private final Player player;
    private final AbstractLeaderEntity leaderEntity;
    private AbstractLeaderEntity.State patrolState;
    private InfoMode infoMode;
    private EnemyAction enemyAction;
    private RecruitsRoute selectedRoute;
    private RecruitsGroup selectedGroup;
    private ScrollDropDownMenu<RecruitsRoute> routeDropDown;
    private ScrollDropDownMenu<RecruitsGroup> groupDropDown;
    private Tab tab = Tab.PATROL;
    @Nullable
    private RecruitsClaim selectedClaim;
    /** "Defend Claim" or "Siege Claim": follows the choice in the list without building the screen anew. */
    @Nullable
    private Button orderButton;
    @Nullable
    private CompoundTag status;
    private int requestTicks;
    /** Shows the chosen claim and opens the list of claims. */
    @Nullable
    private AbstractWidget claimButton;
    /** The claim the claim row shows - another one from the server: the row is built anew. */
    @Nullable
    private RecruitsClaim shownClaim;
    /** Where the info is drawn, below the widgets of the tab. */
    private int infoTop;
    /** What the screen was built from, see {@link #tick}: built anew when the leader changes it. */
    private String builtFrom = "";

    public PatrolLeaderScreen(AbstractLeaderEntity leaderEntity, Player player) {
        super(Component.literal(""), SCREEN_W, leaderEntity instanceof CommanderEntity ? SCREEN_H : CAPTAIN_H);
        this.player = player;
        this.leaderEntity = leaderEntity;
    }

    @Override
    protected void init() {
        super.init();
        this.patrolState = AbstractLeaderEntity.State.fromIndex(leaderEntity.getPatrollingState());
        this.infoMode = InfoMode.fromIndex(leaderEntity.getInfoMode());
        this.enemyAction = EnemyAction.fromIndex(leaderEntity.getEnemyAction());

        if (leaderEntity.getRouteID() != null) {
            this.selectedRoute = ClientManager.routesMap.get(leaderEntity.getRouteID().toString());
        }
        if (leaderEntity.getGroup() != null) {
            // only while it is still his: a released group stays his group as a recruit, but not as a leader
            RecruitsGroup group = ClientManager.getGroup(leaderEntity.getGroup());
            this.selectedGroup = group != null && leaderEntity.getUUID().equals(group.leaderUUID) ? group : null;
        }
        // open on the tab of what he is doing
        Tab running = this.runningTab();
        if (running != null) this.tab = running;

        ClientManager.loadRoutes();
        buildWidgets();
        requestStatus();
    }

    ///////////////////////////////////TABS/////////////////////////////////////////

    /** The tab of the mission running now, null if none. */
    @Nullable
    private Tab runningTab() {
        if (leaderEntity instanceof CommanderEntity commander) {
            if (commander.isDefending()) return Tab.DEFEND;
            if (commander.getSiegeState() != 0) return Tab.SIEGE;
        }
        if (leaderEntity instanceof CaptainEntity captain) {
            if (captain.getMissionType() == 1) return Tab.DEFEND;
            if (captain.getMissionType() == 2) return Tab.SIEGE;
        }
        AbstractLeaderEntity.State state = AbstractLeaderEntity.State.fromIndex(leaderEntity.getPatrollingState());
        return state == AbstractLeaderEntity.State.IDLE || state == AbstractLeaderEntity.State.STOPPED ? null : Tab.PATROL;
    }

    /** Another tab: the running mission stops, whatever it is. */
    private void switchTab(Tab next) {
        if (next == this.tab) return;
        Tab running = this.runningTab();
        if (running != null && running != next) this.stopMission(running);
        this.tab = next;
        this.selectedClaim = null;
        buildWidgets();
    }

    private void stopMission(Tab mission) {
        switch (mission) {
            case PATROL -> {
                this.patrolState = AbstractLeaderEntity.State.STOPPED;
                Main.SIMPLE_CHANNEL.sendToServer(new MessagePatrolLeaderSetPatrolState(leaderEntity.getUUID(),
                        (byte) AbstractLeaderEntity.State.STOPPED.getIndex()));
            }
            case DEFEND, SIEGE -> {
                if (leaderEntity instanceof CaptainEntity) {
                    Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainMission(leaderEntity.getUUID(), MessageCaptainMission.STOP, null, 0));
                } else if (mission == Tab.DEFEND) {
                    Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderDefendClaim(leaderEntity.getUUID(), false));
                } else {
                    Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderSiege(leaderEntity.getUUID(), MessageCommanderSiege.CANCEL));
                }
            }
        }
    }

    ///////////////////////////////////WIDGETS/////////////////////////////////////////

    private void buildWidgets() {
        clearWidgets();
        this.claimButton = null;
        this.shownClaim = null;
        this.routeDropDown = null;
        this.groupDropDown = null;
        this.orderButton = null;
        this.builtFrom = this.buildKey();

        int x = guiLeft + PAD;
        int y = guiTop + PAD;
        int fullW = xSize - 2 * PAD;
        int half = (fullW - 4) / 2;

        // --- group and release ---
        int groupY = y;
        y += ROW;

        // --- tabs ---
        if (hasTabs()) {
            int third = (fullW - 8) / 3;
            addTab(Tab.PATROL, TAB_PATROL, x, y, third);
            addTab(Tab.DEFEND, TAB_DEFEND, x + third + 4, y, third);
            addTab(Tab.SIEGE, TAB_SIEGE, x + 2 * (third + 4), y, fullW - 2 * (third + 4));
            y += ROW + 4;
        }

        switch (this.tab) {
            case PATROL -> y = buildPatrol(x, y, fullW, half);
            case DEFEND, SIEGE -> y = buildClaimTab(x, y, fullW, half);
        }
        this.infoTop = y + 4;

        // the dropdowns are drawn last (see renderForeground): open, they lie over the rest
        buildGroupRow(x, groupY, fullW);
        if (routeDropDown != null) addWidget(routeDropDown);
    }

    private void addTab(Tab tab, Component label, int x, int y, int w) {
        boolean selected = this.tab == tab;
        ExtendedButton button = new ExtendedButton(x, y, w, BTN_H, label, btn -> switchTab(tab)) {
            @Override
            public void renderWidget(GuiGraphics guiGraphics, int mouseX, int mouseY, float partialTick) {
                // the chosen tab as a normal button, the others pressed back and grey
                setAlpha(selected ? 1.0F : 0.55F);
                setFGColor(selected ? 0xFFFFFF : INACTIVE_TAB_TEXT);
                super.renderWidget(guiGraphics, mouseX, mouseY, partialTick);
            }
        };
        if (!selected && this.runningTab() != null && this.runningTab() != tab) button.setTooltip(Tooltip.create(TT_TAB_CHANGE));
        addRenderableWidget(button);
    }

    private int buildPatrol(int x, int y, int fullW, int btnW) {
        // --- route ---
        List<RecruitsRoute> routeOptions = new ArrayList<>();
        routeOptions.add(null);
        routeOptions.addAll(ClientManager.getRoutesList());
        routeDropDown = new ScrollDropDownMenu<>(
                selectedRoute, x, y, fullW, BTN_H, routeOptions,
                r -> r == null ? "-- No Route --" : r.getName(),
                r -> {
                    selectedRoute = r;
                    sendRouteToServer(r);
                    buildWidgets();
                });
        y += ROW;

        // --- start / stop ---
        boolean isPatrolling = patrolState == AbstractLeaderEntity.State.PATROLLING;
        boolean isPaused = patrolState == AbstractLeaderEntity.State.PAUSED;
        boolean canStart = selectedRoute != null
                && (patrolState == AbstractLeaderEntity.State.STOPPED || patrolState == AbstractLeaderEntity.State.IDLE || isPaused);

        Button startButton = addRenderableWidget(new ExtendedButton(x, y, btnW, BTN_H, isPaused ? BTN_RESUME : BTN_START, btn -> {
            patrolState = AbstractLeaderEntity.State.PATROLLING;
            sendRouteToServer(selectedRoute);
            Main.SIMPLE_CHANNEL.sendToServer(new MessagePatrolLeaderSetPatrolState(leaderEntity.getUUID(), (byte) 1));
            buildWidgets();
        }));
        startButton.active = canStart;
        startButton.setTooltip(Tooltip.create(!canStart && selectedRoute == null ? Component.literal("No route selected")
                : (isPaused ? TT_RESUME : TT_START)));

        Button stopButton = addRenderableWidget(new ExtendedButton(x + btnW + 4, y, btnW, BTN_H, isPatrolling ? BTN_PAUSE : BTN_STOP, btn -> {
            patrolState = isPatrolling ? AbstractLeaderEntity.State.PAUSED : AbstractLeaderEntity.State.STOPPED;
            Main.SIMPLE_CHANNEL.sendToServer(new MessagePatrolLeaderSetPatrolState(leaderEntity.getUUID(), (byte) patrolState.getIndex()));
            buildWidgets();
        }));
        stopButton.active = patrolState != AbstractLeaderEntity.State.STOPPED && patrolState != AbstractLeaderEntity.State.IDLE;
        stopButton.setTooltip(Tooltip.create(isPatrolling ? TT_PAUSE : TT_STOP));
        y += ROW;

        // --- report, and risk (commander) or target priority (captain) ---
        String infoLabel = "Report: " + switch (infoMode) {
            case ALL -> "All";
            case HOSTILE -> "Hostiles";
            case ENEMY -> "Enemies";
            case NONE -> "None";
        };
        boolean second = leaderEntity instanceof CaptainEntity || leaderEntity instanceof CommanderEntity;
        addRenderableWidget(new ExtendedButton(x, y, second ? btnW : fullW, BTN_H, Component.literal(infoLabel), btn -> {
            infoMode = infoMode.getNext();
            Main.SIMPLE_CHANNEL.sendToServer(new MessagePatrolLeaderSetInfoMode(leaderEntity.getUUID(), infoMode.getIndex()));
            buildWidgets();
        }));
        if (leaderEntity instanceof CommanderEntity commander) addRiskButton(commander, x + btnW + 4, y, btnW);
        if (leaderEntity instanceof CaptainEntity captain) {
            IHasTargetPriority.TargetPriority prio = IHasTargetPriority.TargetPriority.fromIndex(captain.getTargetPriority());
            Button prioButton = addRenderableWidget(new ExtendedButton(x + btnW + 4, y, btnW, BTN_H, prioName(prio), btn -> {
                IHasTargetPriority.TargetPriority next = nextCaptainPriority(IHasTargetPriority.TargetPriority.fromIndex(captain.getTargetPriority()));
                captain.setTargetPriority(next); // shown right away, the server sets it as well
                Main.SIMPLE_CHANNEL.sendToServer(new MessageSetTargetPrio(captain.getUUID(), next.getIndex()));
                buildWidgets();
            }));
            prioButton.setTooltip(Tooltip.create(Component.translatable("gui.recruits.captain.tooltip.targetPrio", prioTooltip(prio))));
        }
        y += ROW;

        // --- on enemy ---
        String actionLabel = "On Enemy: " + switch (enemyAction) {
            case CHARGE -> "Charge";
            case HOLD -> "Hold";
            case KEEP_PATROLLING -> "Keep Patrolling";
        };
        addRenderableWidget(new ExtendedButton(x, y, fullW, BTN_H, Component.literal(actionLabel), btn -> {
            enemyAction = enemyAction.getNext();
            Main.SIMPLE_CHANNEL.sendToServer(new MessagePatrolLeaderSetEnemyAction(leaderEntity.getUUID(), enemyAction.getIndex()));
            buildWidgets();
        }));
        y += ROW;

        // --- captain: home harbour, a claim of the faction - the server says whether it has water near it ---
        if (leaderEntity instanceof CaptainEntity captain) {
            int returnW = 70;
            RecruitsClaim home = findClaim(captain.getHomeClaimId());
            Runnable open = () -> minecraft.setScreen(new ClaimPickerScreen(this, player,
                    Component.translatableWithFallback("gui.recruits.captain.home_harbour.title", "Home harbour"),
                    BTN_CHOOSE, TT_HARBOUR, harbourSource(captain), home,
                    claim -> Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainHarbour(captain.getUUID(), claim.getUUID()))));
            int claimW = fullW - returnW - 4;
            if (home == null) {
                // like the Governor: a button to choose one, once chosen the claim with its banner
                Button select = addRenderableWidget(new ExtendedButton(x, y, claimW, BTN_H,
                        Component.translatableWithFallback("gui.recruits.captain.home_harbour.select", "Choose home harbour"), btn -> open.run()));
                select.setTooltip(Tooltip.create(TT_HARBOUR));
            } else {
                // no [x]: without one he takes the nearest claim anyway - the button opens the list as well
                SelectedClaimWidget widget = new SelectedClaimWidget(font, x, y, claimW, BTN_H, Component.literal("\u2026"),
                        open, open);
                widget.setClaim(home.getName(), harbourSource(captain).getStatusText(home, ClaimStatus.CURRENT).getString(), home.getOwnerFaction());
                widget.setButtonTooltip(Component.translatableWithFallback("gui.recruits.captain.home_harbour.tooltip_change",
                        "Choose another home harbour."));
                widget.setTooltip(Tooltip.create(TT_HARBOUR));
                addRenderableWidget(widget);
            }
            Button returnButton = addRenderableWidget(new ExtendedButton(x + fullW - returnW, y, returnW, BTN_H, BTN_RETURN_HARBOUR, btn -> {
                Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainHarbour(captain.getUUID()));
                onClose();
            }));
            returnButton.setTooltip(Tooltip.create(TT_RETURN_HARBOUR));
            returnButton.active = captain.getHarbourPos() != null;
            y += ROW;
        }
        return y;
    }

    /** Commander and captain have the Defend and Siege tabs. */
    private boolean hasTabs() {
        return leaderEntity instanceof CommanderEntity || leaderEntity instanceof CaptainEntity;
    }

    /**
     * The claim, as the Governor shows his: a button to choose one, once chosen the claim with its banner, its
     * status below the name and [x] to take it away - while the mission of this tab runs it is the mission's claim,
     * [x] stops the mission. Chosen in its own list (ClaimPickerScreen).
     */
    private void addClaimButton(int x, int y, int fullW, boolean running) {
        Component title = this.tab == Tab.SIEGE ? TAB_SIEGE : TAB_DEFEND;
        Runnable open = () -> minecraft.setScreen(new ClaimPickerScreen(this, player, title, BTN_CHOOSE,
                this.tab == Tab.SIEGE ? TT_SIEGE : TT_DEFEND, missionSource(), selectedClaim, claim -> this.selectedClaim = claim));
        this.shownClaim = selectedClaim;
        if (selectedClaim == null) {
            Button select = addRenderableWidget(new ExtendedButton(x, y, fullW, BTN_H,
                    Component.translatableWithFallback("gui.recruits.commander.claim.select", "Choose claim"), btn -> open.run()));
            select.active = !running;
            select.setTooltip(Tooltip.create(TT_CHOOSE_CLAIM));
            this.claimButton = select;
            return;
        }
        Tab mission = this.tab;
        SelectedClaimWidget widget = new SelectedClaimWidget(font, x, y, fullW, BTN_H, Component.literal("x"), () -> {
            if (running) stopMission(mission);
            this.selectedClaim = null;
            buildWidgets();
        }, running ? () -> {} : open);
        Component status = getStatusText(selectedClaim, getStatus(selectedClaim));
        widget.setClaim(selectedClaim.getName(), status == null ? "" : status.getString(), selectedClaim.getOwnerFaction());
        widget.setButtonTooltip(running
                ? Component.translatableWithFallback("gui.recruits.commander.claim.tooltip_stop", "Stops the mission.")
                : Component.translatableWithFallback("gui.recruits.commander.claim.tooltip_clear", "Takes the claim away."));
        if (!running) widget.setTooltip(Tooltip.create(TT_CHOOSE_CLAIM));
        addRenderableWidget(widget);
        this.claimButton = widget;
    }

    /** Defend or Siege: which claim, then the order and the risk. */
    private int buildClaimTab(int x, int y, int fullW, int half) {
        if (leaderEntity instanceof CaptainEntity captain) return buildCaptainClaimTab(captain, x, y, fullW, half);
        if (!(leaderEntity instanceof CommanderEntity commander)) return y;
        boolean running = this.tab == Tab.DEFEND ? commander.isDefending() : commander.getSiegeState() != 0;
        addClaimButton(x, y, fullW, running);
        y += ROW;
        if (this.tab == Tab.DEFEND) {
            if (commander.isDefending()) {
                Button stop = addRenderableWidget(new ExtendedButton(x, y, half, BTN_H, BTN_STOP_DEFEND, btn ->
                        Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderDefendClaim(commander.getUUID(), false))));
                stop.setTooltip(Tooltip.create(TT_STOP_DEFEND));
            } else {
                orderButton = addRenderableWidget(new ExtendedButton(x, y, half, BTN_H, BTN_DEFEND, btn -> orderMission(commander)));
                updateOrderButton();
            }
            addRiskButton(commander, x + half + 4, y, fullW - half - 4);
            return y + ROW;
        }

        int siege = commander.getSiegeState();
        switch (siege) {
            case 2, 4 -> {
                int third = (fullW - 8) / 3;
                Component attackLabel = Component.translatableWithFallback("gui.recruits.commander.text.attack", "Attack %s%%", commander.getSiegeChance());
                Button attack = addRenderableWidget(new ExtendedButton(x, y, third, BTN_H, attackLabel, btn -> sendSiege(commander, MessageCommanderSiege.ATTACK)));
                attack.active = siege == 2;
                attack.setTooltip(Tooltip.create(siege == 4 ? TT_ATTACK_BLOCKED : Component.translatableWithFallback("gui.recruits.commander.tooltip.attack",
                        "Confirms the attack. The chance of success is %s%%.", commander.getSiegeChance())));
                Button again = addRenderableWidget(new ExtendedButton(x + third + 4, y, third, BTN_H, BTN_REEVALUATE,
                        btn -> sendSiege(commander, MessageCommanderSiege.REEVALUATE)));
                again.setTooltip(Tooltip.create(TT_REEVALUATE));
                Button cancel = addRenderableWidget(new ExtendedButton(x + 2 * (third + 4), y, fullW - 2 * (third + 4), BTN_H, BTN_CANCEL,
                        btn -> sendSiege(commander, MessageCommanderSiege.CANCEL)));
                cancel.setTooltip(Tooltip.create(TT_CANCEL));
                y += ROW;
                addRiskButton(commander, x, y, fullW);
            }
            case 1 -> {
                Button cancel = addRenderableWidget(new ExtendedButton(x, y, half, BTN_H, BTN_CANCEL,
                        btn -> sendSiege(commander, MessageCommanderSiege.CANCEL)));
                cancel.setTooltip(Tooltip.create(TT_CANCEL));
                addRiskButton(commander, x + half + 4, y, fullW - half - 4);
            }
            default -> {
                orderButton = addRenderableWidget(new ExtendedButton(x, y, half, BTN_H, BTN_SIEGE, btn -> orderMission(commander)));
                updateOrderButton();
                addRiskButton(commander, x + half + 4, y, fullW - half - 4);
            }
        }
        return y + ROW;
    }

    /**
     * The captain: [claim], then [Defend|Blockade / Stop][Risk], then [Hand over soldiers: on/off] - see CaptainMission.
     */
    private int buildCaptainClaimTab(CaptainEntity captain, int x, int y, int fullW, int half) {
        boolean running = captain.getMissionType() == (this.tab == Tab.DEFEND ? 1 : 2);
        if (running && selectedClaim == null) selectedClaim = findClaim(captain.getMissionClaimId());
        addClaimButton(x, y, fullW, running);
        y += ROW;

        if (running) {
            Button stop = addRenderableWidget(new ExtendedButton(x, y, half, BTN_H, BTN_CAPTAIN_STOP, btn ->
                    Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainMission(captain.getUUID(), MessageCaptainMission.STOP, null, 0))));
            stop.setTooltip(Tooltip.create(TT_CAPTAIN_STOP));
        } else {
            orderButton = addRenderableWidget(new ExtendedButton(x, y, half, BTN_H, this.tab == Tab.SIEGE ? BTN_CAPTAIN_SIEGE : BTN_CAPTAIN_DEFEND, btn -> {
                if (selectedClaim == null) return;
                byte action = this.tab == Tab.SIEGE ? MessageCaptainMission.SIEGE : MessageCaptainMission.DEFEND;
                Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainMission(captain.getUUID(), action, selectedClaim.getUUID(), 0));
            }));
            updateOrderButton();
        }

        CommanderRisk risk = CommanderRisk.fromIndex(captain.getMissionRisk());
        Button riskButton = addRenderableWidget(new ExtendedButton(x + half + 4, y, fullW - half - 4, BTN_H,
                Component.translatableWithFallback("gui.recruits.commander.text.risk", "Risk: %s", CommanderStatusLines.riskLabel(risk)), btn -> {
            CommanderRisk next = CommanderRisk.values()[(CommanderRisk.fromIndex(captain.getMissionRisk()).ordinal() + 1) % CommanderRisk.values().length];
            captain.setMissionRiskClient(next.ordinal()); // shown right away, the server sets it as well
            Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainMission(captain.getUUID(), MessageCaptainMission.RISK, null, next.ordinal()));
            buildWidgets();
        }));
        riskButton.setTooltip(Tooltip.create(Component.translatableWithFallback("gui.recruits.captain.tooltip.risk",
                "How much damage his ship may have before he starts no more fights: cautious 50 %%, normal 33 %%, risky 20 %% of the hull left.")));
        y += ROW;

        boolean handOver = captain.getMissionHandOver();
        Component label = handOver
                ? Component.translatableWithFallback("gui.recruits.captain.text.hand_over_on", "Hand over soldiers: On")
                : Component.translatableWithFallback("gui.recruits.captain.text.hand_over_off", "Hand over soldiers: Off");
        Button handOverButton = addRenderableWidget(new ExtendedButton(x, y, fullW, BTN_H, label, btn -> {
            boolean next = !captain.getMissionHandOver();
            captain.setMissionHandOverClient(next);
            Main.SIMPLE_CHANNEL.sendToServer(new MessageCaptainMission(captain.getUUID(), MessageCaptainMission.HAND_OVER, null, next ? 1 : 0));
            buildWidgets();
        }));
        handOverButton.setTooltip(Tooltip.create(TT_HAND_OVER));
        return y + ROW;
    }

    /** The order button is active once a claim is chosen that the commander may defend or besiege. */
    private void updateOrderButton() {
        // the server told which claim the running mission has: the row shows it
        if (claimButton != null && shownClaim != selectedClaim) {
            buildWidgets();
            return;
        }
        if (orderButton == null) return;
        if (selectedClaim == null) {
            orderButton.active = false;
            orderButton.setTooltip(Tooltip.create(TT_SELECT_CLAIM));
            return;
        }
        boolean allowed = getStatus(selectedClaim) == ClaimStatus.FREE;
        orderButton.active = allowed;
        boolean captain = leaderEntity instanceof CaptainEntity;
        Component tooltip = this.tab == Tab.SIEGE ? (captain ? TT_CAPTAIN_SIEGE : TT_SIEGE) : (captain ? TT_CAPTAIN_DEFEND : TT_DEFEND);
        orderButton.setTooltip(Tooltip.create(!allowed ? TT_NOT_AT_WAR : tooltip));
    }

    /** Defend or besiege the chosen claim; the server checks the rules again. */
    private void orderMission(CommanderEntity commander) {
        if (selectedClaim == null) return;
        byte type = this.tab == Tab.SIEGE ? MessageCommanderSetMission.SIEGE : MessageCommanderSetMission.DEFEND;
        Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderSetMission(commander.getUUID(), type, selectedClaim.getUUID(), commander.getRisk()));
    }

    private void addRiskButton(CommanderEntity commander, int x, int y, int w) {
        CommanderRisk risk = CommanderRisk.fromIndex(commander.getRisk());
        Button riskButton = addRenderableWidget(new ExtendedButton(x, y, w, BTN_H,
                Component.translatableWithFallback("gui.recruits.commander.text.risk", "Risk: %s", CommanderStatusLines.riskLabel(risk)), btn -> {
            CommanderRisk next = CommanderRisk.values()[(CommanderRisk.fromIndex(commander.getRisk()).ordinal() + 1) % CommanderRisk.values().length];
            commander.setRisk(next.ordinal()); // shown right away, the server sets it as well
            Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderSetMission(commander.getUUID(), MessageCommanderSetMission.RISK, null, next.ordinal()));
            buildWidgets();
        }));
        riskButton.setTooltip(Tooltip.create(CommanderStatusLines.riskTooltip(risk)));
    }

    private static void sendSiege(CommanderEntity commander, byte action) {
        Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderSiege(commander.getUUID(), action));
    }

    private void buildGroupRow(int x, int y, int fullW) {
        List<RecruitsGroup> groupOptions = new ArrayList<>();
        groupOptions.add(null);
        groupOptions.addAll(ClientManager.groups);

        // with a group: the release next to it, as the release of a soldier of the governor
        int releaseW = 60;
        int dropW = selectedGroup != null ? fullW - releaseW - 4 : fullW;
        if (selectedGroup != null) {
            RecruitsGroup group = selectedGroup;
            Button release = addRenderableWidget(new ExtendedButton(x + dropW + 4, y, releaseW, BTN_H, BTN_RELEASE_GROUP, btn -> {
                Main.SIMPLE_CHANNEL.sendToServer(new MessageRemoveAssignedGroupFromCompanion(player.getUUID(), leaderEntity.getUUID()));
                group.leaderUUID = null;
                selectedGroup = null;
                buildWidgets();
            }));
            release.setTooltip(Tooltip.create(TT_RELEASE_GROUP));
        }
        groupDropDown = new ScrollDropDownMenu<>(
                selectedGroup, x, y, dropW, BTN_H, groupOptions,
                g -> g == null ? "-- No Group --" : g.getName(),
                g -> {
                    RecruitsGroup previous = selectedGroup;
                    selectedGroup = g;
                    if (g != null) {
                        // the group he had before is free again, see MessageAssignGroupToCompanion
                        if (previous != null && previous != g) previous.leaderUUID = null;
                        Main.SIMPLE_CHANNEL.sendToServer(new MessageSetLeaderGroup(leaderEntity.getUUID(), g.getUUID()));
                        Main.SIMPLE_CHANNEL.sendToServer(new MessageAssignGroupToCompanion(player.getUUID(), leaderEntity.getUUID()));
                        g.leaderUUID = leaderEntity.getUUID();
                    } else if (previous != null) {
                        Main.SIMPLE_CHANNEL.sendToServer(new MessageRemoveAssignedGroupFromCompanion(player.getUUID(), leaderEntity.getUUID()));
                        previous.leaderUUID = null;
                    }
                    buildWidgets();
                });
        addWidget(groupDropDown);
    }

    ///////////////////////////////////UPDATES/////////////////////////////////////////

    /** What the widgets depend on that the leader can change while the screen is open. */
    private String buildKey() {
        String key = leaderEntity.getPatrollingState() + "";
        if (leaderEntity instanceof CaptainEntity captain) {
            key += "/" + captain.getHomeClaimId() + "/" + (captain.getHarbourPos() != null) + "/" + captain.getMissionType()
                    + "/" + captain.getMissionClaimId() + "/" + captain.getMissionRisk() + "/" + captain.getMissionHandOver();
        }
        if (leaderEntity instanceof CommanderEntity commander) {
            key += "/" + commander.isDefending() + "/" + commander.getSiegeState() + "/" + commander.getSiegeChance() + "/" + commander.getRisk();
        }
        return key;
    }

    @Override
    public void tick() {
        super.tick();
        // the order went through, the siege waits for the owner, ...: the buttons follow
        if (!this.buildKey().equals(this.builtFrom)) {
            this.patrolState = AbstractLeaderEntity.State.fromIndex(leaderEntity.getPatrollingState());
            buildWidgets();
        }
        if (++requestTicks >= 20) requestStatus();
    }

    private void requestStatus() {
        requestTicks = 0;
        if (leaderEntity instanceof CommanderEntity) {
            Main.SIMPLE_CHANNEL.sendToServer(new MessageCommanderRequestStatus(leaderEntity.getUUID()));
        }
    }

    /** New status from the server, see MessageToClientCommanderStatus. */
    public void updateStatus(UUID commander, CompoundTag status) {
        if (!leaderEntity.getUUID().equals(commander)) return;
        this.status = status;
        // the claim of the running mission is the chosen one in its list
        if (selectedClaim == null && (tab == Tab.DEFEND || tab == Tab.SIEGE) && !status.getString("Claim").isEmpty()) {
            String mission = status.getString("Mission");
            boolean fits = ("defend".equals(mission) && tab == Tab.DEFEND) || ("siege".equals(mission) && tab == Tab.SIEGE);
            if (fits) {
                for (RecruitsClaim claim : ClientManager.recruitsClaims) {
                    if (claim != null && !claim.isRemoved && claim.getName().equals(status.getString("Claim"))) {
                        selectedClaim = claim;
                        updateOrderButton();
                        break;
                    }
                }
            }
        }
    }

    ///////////////////////////////////INPUT/////////////////////////////////////////

    @Override
    public boolean mouseClicked(double mouseX, double mouseY, int button) {
        // an open dropdown takes the click, nothing below it gets it
        for (ScrollDropDownMenu<?> dropDown : dropDowns()) {
            if (dropDown.isMouseOver(mouseX, mouseY)) {
                dropDown.onMouseClick(mouseX, mouseY);
                return true;
            }
        }
        for (ScrollDropDownMenu<?> dropDown : dropDowns()) dropDown.onMouseClick(mouseX, mouseY); // closes them

        return super.mouseClicked(mouseX, mouseY, button);
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        for (ScrollDropDownMenu<?> dropDown : dropDowns()) dropDown.onMouseMove(mouseX, mouseY);
        super.mouseMoved(mouseX, mouseY);
    }

    private List<ScrollDropDownMenu<?>> dropDowns() {
        List<ScrollDropDownMenu<?>> list = new ArrayList<>();
        if (groupDropDown != null) list.add(groupDropDown);
        if (routeDropDown != null) list.add(routeDropDown);
        return list;
    }

    private void sendRouteToServer(RecruitsRoute route) {
        List<net.minecraft.core.BlockPos> positions = new ArrayList<>();
        List<Integer> waits = new ArrayList<>();
        if (route != null) {
            for (RecruitsRoute.Waypoint wp : route.getWaypoints()) {
                positions.add(wp.getPosition());
                int sec = 0;
                if (wp.getAction() != null && wp.getAction().getType() == RecruitsRoute.WaypointAction.Type.WAIT) {
                    sec = wp.getAction().getWaitSeconds();
                }
                waits.add(sec);
            }
        }
        Main.SIMPLE_CHANNEL.sendToServer(new MessagePatrolLeaderSetRoute(leaderEntity.getUUID(),
                route != null ? route.getId() : null, positions, waits));
    }

    ///////////////////////////////////RENDER/////////////////////////////////////////

    @Override
    public void renderBackground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        guiGraphics.blitNineSliced(TEXTURE, guiLeft, guiTop, xSize, ySize, 4, 4, TEXTURE_W, TEXTURE_H, 0, 0);
        // a line under the tabs (or the group) and one above the info
        int tabsBottom = guiTop + PAD + ROW + (hasTabs() ? ROW + 1 : -2);
        guiGraphics.fill(guiLeft + PAD, tabsBottom, guiLeft + xSize - PAD, tabsBottom + 1, SEPARATOR_COLOR);
        if (leaderEntity instanceof CommanderEntity) {
            guiGraphics.fill(guiLeft + PAD, infoTop - 2, guiLeft + xSize - PAD, infoTop - 1, SEPARATOR_COLOR);
        }
    }

    @Override
    public void renderForeground(GuiGraphics guiGraphics, int mouseX, int mouseY, float delta) {
        // the open dropdowns over everything
        for (ScrollDropDownMenu<?> dropDown : dropDowns()) dropDown.render(guiGraphics, mouseX, mouseY, delta);

        if (!(leaderEntity instanceof CommanderEntity)) return;
        int x = guiLeft + PAD;
        int y = infoTop + 2;
        int bottom = guiTop + ySize - PAD;
        int maxWidth = xSize - 2 * PAD;
        guiGraphics.drawString(font, INFO_TITLE, x, y, FONT_COLOR, false);
        y += LINE + 2;
        if (status == null) {
            guiGraphics.drawString(font, INFO_WAITING, x, y, FONT_COLOR, false);
            return;
        }
        for (Component line : CommanderStatusLines.lines(status)) {
            for (FormattedCharSequence part : font.split(line, maxWidth)) {
                if (y + LINE > bottom) return;
                guiGraphics.drawString(font, part, x, y, FONT_COLOR, false);
                y += LINE;
            }
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    ///////////////////////////////////CLAIM LIST/////////////////////////////////////////

    @Nullable
    private String team() {
        Team team = leaderEntity.getTeam();
        return team == null ? null : team.getName();
    }

    @Nullable
    private RecruitsDiplomacyManager.DiplomacyStatus relation(RecruitsClaim claim) {
        String team = team();
        if (team == null) return null;
        return ClientManager.diplomacyMap.getOrDefault(team, java.util.Map.of()).get(claim.getOwnerFactionStringID());
    }

    /** The claims of the defend and siege tab: own and allied ones to defend, the others to besiege. */
    private ClaimPickerScreen.Source missionSource() {
        return new ClaimPickerScreen.Source() {
            @Override
            public boolean showsClaim(RecruitsClaim claim, Player player) {
                return PatrolLeaderScreen.this.showsClaim(claim, player);
            }

            @Override
            public IClaimSelection.ClaimStatus getStatus(RecruitsClaim claim) {
                return PatrolLeaderScreen.this.getStatus(claim);
            }

            @Override
            public Component getStatusText(RecruitsClaim claim, IClaimSelection.ClaimStatus status) {
                return PatrolLeaderScreen.this.getStatusText(claim, status);
            }

            @Override
            public Component blockedTooltip() {
                return TT_NOT_AT_WAR;
            }
        };
    }

    /** The claims of the captain's faction; his home harbour is marked. The server checks for water in the claim. */
    private ClaimPickerScreen.Source harbourSource(CaptainEntity captain) {
        return new ClaimPickerScreen.Source() {
            @Override
            public boolean showsClaim(RecruitsClaim claim, Player player) {
                String team = team();
                return !claim.isAdmin && claim.getOwnerFaction() != null && team != null && team.equals(claim.getOwnerFactionStringID());
            }

            @Override
            public IClaimSelection.ClaimStatus getStatus(RecruitsClaim claim) {
                return claim.getUUID().equals(captain.getHomeClaimId()) ? IClaimSelection.ClaimStatus.CURRENT : IClaimSelection.ClaimStatus.FREE;
            }

            @Override
            public Component getStatusText(RecruitsClaim claim, IClaimSelection.ClaimStatus status) {
                int distance = distance(claim);
                return status == IClaimSelection.ClaimStatus.CURRENT
                        ? Component.translatableWithFallback("gui.recruits.captain.claim_list.home", "Home harbour - %s blocks away", distance)
                        : Component.translatableWithFallback("gui.recruits.commander.claim_list.distance", "%s blocks away", distance);
            }
        };
    }

    @Nullable
    private static RecruitsClaim findClaim(@Nullable UUID id) {
        if (id == null) return null;
        for (RecruitsClaim claim : ClientManager.recruitsClaims) {
            if (claim != null && !claim.isRemoved && id.equals(claim.getUUID())) return claim;
        }
        return null;
    }

    private boolean showsClaim(RecruitsClaim claim, Player player) {
        if (claim.isAdmin || claim.getOwnerFaction() == null) return false;
        String team = team();
        if (team == null) return false;
        boolean own = team.equals(claim.getOwnerFactionStringID());
        if (this.tab == Tab.DEFEND) return own || relation(claim) == RecruitsDiplomacyManager.DiplomacyStatus.ALLY;
        return !own;
    }

    private ClaimStatus getStatus(RecruitsClaim claim) {
        if (this.tab == Tab.DEFEND) return ClaimStatus.FREE;
        return relation(claim) == RecruitsDiplomacyManager.DiplomacyStatus.ENEMY ? ClaimStatus.FREE : ClaimStatus.TAKEN;
    }

    private Component getStatusText(RecruitsClaim claim, ClaimStatus status) {
        int distance = distance(claim);
        if (this.tab == Tab.DEFEND) {
            return Component.translatableWithFallback("gui.recruits.commander.claim_list.distance", "%s blocks away", distance);
        }
        return status == ClaimStatus.FREE
                ? Component.translatableWithFallback("gui.recruits.commander.claim_list.at_war", "At war - %s blocks away", distance)
                : Component.translatableWithFallback("gui.recruits.commander.claim_list.not_at_war", "Not at war - %s blocks away", distance);
    }

    /** From the commander to the nearest chunk of the claim, in blocks. */
    private int distance(RecruitsClaim claim) {
        double best = Double.MAX_VALUE;
        for (ChunkPos chunk : claim.getClaimedChunks()) {
            double dx = chunk.getMiddleBlockX() - leaderEntity.getX();
            double dz = chunk.getMiddleBlockZ() - leaderEntity.getZ();
            best = Math.min(best, dx * dx + dz * dz);
        }
        return best == Double.MAX_VALUE ? 0 : (int) Math.sqrt(best);
    }

    ///////////////////////////////////CAPTAIN/////////////////////////////////////////

    /** Order of the captain's priority button: the scoring first, then the fixed priorities. */
    private static final IHasTargetPriority.TargetPriority[] CAPTAIN_PRIORITIES = {
            IHasTargetPriority.TargetPriority.AUTO,
            IHasTargetPriority.TargetPriority.SHIPS,
            IHasTargetPriority.TargetPriority.CLOSEST,
            IHasTargetPriority.TargetPriority.SIEGE_WEAPONS,
            IHasTargetPriority.TargetPriority.INFANTRY,
            IHasTargetPriority.TargetPriority.CAVALRY
    };

    private static IHasTargetPriority.TargetPriority nextCaptainPriority(IHasTargetPriority.TargetPriority current) {
        for (int i = 0; i < CAPTAIN_PRIORITIES.length; i++) {
            if (CAPTAIN_PRIORITIES[i] == current) return CAPTAIN_PRIORITIES[(i + 1) % CAPTAIN_PRIORITIES.length];
        }
        return IHasTargetPriority.TargetPriority.AUTO;
    }

    private static Component prioName(IHasTargetPriority.TargetPriority prio) {
        return Component.translatable(switch (prio) {
            case CLOSEST -> "gui.recruits.inv.text.prioClosestEnemy";
            case INFANTRY -> "gui.recruits.inv.text.prioInfantry";
            case CAVALRY -> "gui.recruits.inv.text.prioCavalry";
            case SIEGE_WEAPONS -> "gui.recruits.inv.text.prioSiegeWeapons";
            case SHIPS -> "gui.recruits.inv.text.prioShips";
            case AUTO -> "gui.recruits.inv.text.prioAuto";
        });
    }

    private static Component prioTooltip(IHasTargetPriority.TargetPriority prio) {
        return Component.translatable(switch (prio) {
            case CLOSEST -> "gui.recruits.inv.tooltip.prioClosestEnemy";
            case INFANTRY -> "gui.recruits.inv.tooltip.prioInfantry";
            case CAVALRY -> "gui.recruits.inv.tooltip.prioCavalry";
            case SIEGE_WEAPONS -> "gui.recruits.inv.tooltip.prioSiegeWeapons";
            case SHIPS -> "gui.recruits.inv.tooltip.prioShips";
            case AUTO -> "gui.recruits.inv.tooltip.prioAuto";
        });
    }
}
