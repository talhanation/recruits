package com.talhanation.recruits.entities.ai.commander.battle;

/**
 * How bold a commander is: when he attacks and when he gives a battle up, by the ratio of strength R from
 * {@link ForceEstimator}. Between both he takes the battle but holds his line instead of attacking.
 */
public enum CommanderRisk {
    CAUTIOUS(1.5D, 0.9D),
    NORMAL(1.2D, 0.7D),
    RISKY(0.9D, 0.5D);

    /** From this ratio on he attacks. */
    public final double attackFrom;
    /** Below this ratio he withdraws. */
    public final double withdrawBelow;

    CommanderRisk(double attackFrom, double withdrawBelow) {
        this.attackFrom = attackFrom;
        this.withdrawBelow = withdrawBelow;
    }

    public static CommanderRisk fromIndex(int index) {
        CommanderRisk[] values = values();
        return index >= 0 && index < values.length ? values[index] : NORMAL;
    }
}
