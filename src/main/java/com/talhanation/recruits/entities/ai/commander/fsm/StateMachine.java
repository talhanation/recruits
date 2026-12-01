package com.talhanation.recruits.entities.ai.commander.fsm;

import javax.annotation.Nullable;
import java.util.EnumMap;
import java.util.function.BiConsumer;

/**
 * A small state machine: exactly one state is current, it is asked every round what comes next, and a change always
 * runs {@link IState#onExit} of the old and {@link IState#onEnter} of the new state. There is at most one change
 * per round.
 *
 * @param <C> what the states work on
 * @param <S> the enum of the states
 */
public final class StateMachine<C, S extends Enum<S>> {
    private final EnumMap<S, IState<C, S>> states;
    private final C ctx;
    private S current;
    private int ticksInState;
    /** Told of every change (old, new), e.g. to report it in the chat. Not of {@link #set}. */
    @Nullable
    private BiConsumer<S, S> listener;

    public StateMachine(Class<S> type, C ctx, S initial) {
        this.states = new EnumMap<>(type);
        this.ctx = ctx;
        this.current = initial;
    }

    public StateMachine<C, S> add(S key, IState<C, S> state) {
        this.states.put(key, state);
        return this;
    }

    public StateMachine<C, S> onChange(@Nullable BiConsumer<S, S> listener) {
        this.listener = listener;
        return this;
    }

    /** One round. @param elapsed game ticks since the last round */
    public void tick(int elapsed) {
        this.ticksInState += elapsed;
        IState<C, S> state = this.states.get(this.current);
        if (state == null) return;

        S next = state.tick(this.ctx);
        if (next != null && next != this.current && this.ticksInState >= state.minDwellTicks()) this.change(next);
    }

    /** Changes right now, whatever the current state thinks. For orders and emergencies. */
    public void force(S next) {
        if (next != this.current) this.change(next);
    }

    /** Takes over a state without leaving the old or entering the new one, e.g. after loading. */
    public void set(S state) {
        this.current = state;
        this.ticksInState = 0;
    }

    private void change(S next) {
        IState<C, S> old = this.states.get(this.current);
        if (old != null) old.onExit(this.ctx);
        S previous = this.current;
        this.current = next;
        this.ticksInState = 0;
        if (this.listener != null) this.listener.accept(previous, next);
        IState<C, S> entered = this.states.get(next);
        if (entered != null) entered.onEnter(this.ctx);
    }

    public S get() {
        return this.current;
    }

    public boolean is(S state) {
        return this.current == state;
    }

    /** Game ticks since the current state was entered. */
    public int ticksInState() {
        return this.ticksInState;
    }
}
