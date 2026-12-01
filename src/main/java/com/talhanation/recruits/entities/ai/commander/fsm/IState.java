package com.talhanation.recruits.entities.ai.commander.fsm;

import javax.annotation.Nullable;

/**
 * One state of a {@link StateMachine}. A state that only has something to do every round can be written as a lambda.
 *
 * @param <C> what the state works on (the brain, the march)
 * @param <S> the enum of the states of its machine
 */
public interface IState<C, S extends Enum<S>> {

    /** Called once when the machine changes into this state. */
    default void onEnter(C ctx) {
    }

    /** One round. @return the state to change into, null to stay */
    @Nullable
    S tick(C ctx);

    /** Called once when the machine leaves this state. */
    default void onExit(C ctx) {
    }

    /** A change asked for by {@link #tick} waits until the state has lasted this long - against flipping back and forth. */
    default int minDwellTicks() {
        return 0;
    }
}
