package ai.epic.possession;

import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventListener;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionService;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What Core tells once and does not keep: when each possession began, and why the last few requests
 * were refused. {@link PossessionOverview} reads the start times and the AI tools
 * ({@code ai.epic.possession.tools.PossessionTools}) show the refusals, always as something from
 * the past, since the rule behind one may read differently now.
 *
 * <p>It learns from two sides. {@link PossessCommands} reports each {@code /possess} it had to
 * refuse, and Core's possession events, which the Paper bootstrap passes on once Core accepted the
 * subscription ({@link #subscribed}), bring the starts, the ends, the refused left-clicks and the
 * possessions that never started. Start times are kept for every plugin's possessions, refusals
 * only for this plugin's.</p>
 *
 * <p>Memory only: it is empty again after a restart, and {@link #since} says from when it knows
 * anything. At most {@link #MAXIMUM_REFUSALS} refusals and {@link #MAXIMUM_OPEN} open possessions
 * are kept, the oldest going first. Server thread only, as for the commands and Core's events.</p>
 */
public final class PossessionHistory implements CoreEventListener {
    /** How many refusals are kept, for all players together. */
    public static final int MAXIMUM_REFUSALS = 20;

    /** Open possessions kept; far more than can run at once, so only lost end events could reach it. */
    static final int MAXIMUM_OPEN = 1000;

    private final PossessionService possession;
    private final InstantSource clock;
    private final Instant since;
    private final Map<PossessionId, Optional<Instant>> open = new LinkedHashMap<>();
    private final Deque<Refusal> refusals = new ArrayDeque<>();
    private boolean subscribed;

    /** Where a refusal came from. */
    public enum Step {
        /** The {@code /possess} command was refused, by Core or by this plugin. */
        COMMAND,
        /** A left-click while choosing was refused. */
        CLICK,
        /** Core accepted the possession, and it failed before it started. */
        START
    }

    /**
     * One refusal, as it was given at the time.
     *
     * @param at when
     * @param playerId who was refused
     * @param step where it came from
     * @param mode what the player asked for: watching or controlling
     * @param target the actor or entity asked for; empty when the request named none, when the player
     *     possessed something already, and for a left-click, whose target Core does not report
     * @param code Core's refusal code
     * @param message the sentence that came with it, or empty when Core gave only the code
     */
    public record Refusal(
        Instant at,
        UUID playerId,
        Step step,
        PossessionMode mode,
        Optional<UUID> target,
        String code,
        Optional<String> message
    ) {
    }

    /**
     * Starts with an empty memory.
     *
     * @param possession Core's possession service, for the player and mode behind an event
     * @param clock dates the refusals of the command
     */
    public PossessionHistory(final PossessionService possession, final InstantSource clock) {
        this.possession = Objects.requireNonNull(possession, "possession");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.since = clock.instant();
    }

    /** Notes that Core accepted the subscription that feeds {@link #onCoreEvent}. */
    public void subscribed() {
        this.subscribed = true;
    }

    /**
     * Whether Core's events reach this memory.
     *
     * @return false when Core refused the subscription, so that start times, refused clicks and failed
     *     starts are missing
     */
    public boolean hearsCore() {
        return this.subscribed;
    }

    /**
     * From when this memory knows anything: the last start of the plugin.
     *
     * @return the time
     */
    public Instant since() {
        return this.since;
    }

    /**
     * Remembers a {@code /possess} that was refused.
     *
     * @param playerId who asked
     * @param mode watching or controlling
     * @param target the actor or entity asked for, if the request named one
     * @param code the refusal code
     * @param message the sentence that came with it
     */
    void refused(
        final UUID playerId,
        final PossessionMode mode,
        final Optional<UUID> target,
        final String code,
        final String message
    ) {
        this.keep(new Refusal(this.clock.instant(), playerId, Step.COMMAND, mode, target, code, Optional.of(message)));
    }

    @Override
    public void onCoreEvent(final CoreEvent event) {
        PossessionEvent.of(event).ifPresent(this::remember);
    }

    private void remember(final PossessionEvent event) {
        final String code = event.code();
        if (code.equals(PossessionEvent.CHOOSING) || code.equals(PossessionEvent.STARTED)) {
            this.open.put(event.id(), Optional.of(event.at()));
        } else if (code.startsWith(PossessionEvent.RETURN_PENDING)) {
            this.open.putIfAbsent(event.id(), Optional.empty());
        } else if (code.startsWith(PossessionEvent.ENDED)) {
            this.open.remove(event.id());
        } else if (code.startsWith(PossessionEvent.FAILED)) {
            this.open.remove(event.id());
            this.refused(event, Step.START, code.substring(PossessionEvent.FAILED.length()));
        } else if (code.startsWith(PossessionEvent.CHOICE_REFUSED)) {
            this.refused(event, Step.CLICK, code.substring(PossessionEvent.CHOICE_REFUSED.length()));
        }
        while (this.open.size() > MAXIMUM_OPEN) {
            this.open.remove(this.open.keySet().iterator().next());
        }
    }

    private void refused(final PossessionEvent event, final Step step, final String code) {
        this.possession.status(event.id()).value()
            .filter(status -> status.submitter().equals(CoreContract.PLUGIN_KEY))
            .ifPresent(status -> this.keep(new Refusal(
                event.at(), status.playerId(), step, status.mode(), PossessionOverview.target(status), code,
                Optional.empty()
            )));
    }

    private void keep(final Refusal refusal) {
        this.refusals.addFirst(refusal);
        while (this.refusals.size() > MAXIMUM_REFUSALS) {
            this.refusals.removeLast();
        }
    }

    /**
     * The possessions that Core reported and did not report the end of, with the time each began:
     * when the player started to choose, and from the pick on when the possession itself started. The
     * time is empty when Core reported only that a player's return is pending.
     *
     * @return an unmodifiable view, oldest first
     */
    Map<PossessionId, Optional<Instant>> open() {
        return Collections.unmodifiableMap(this.open);
    }

    /**
     * The refusals one player got.
     *
     * @param playerId the player
     * @return those still remembered, newest first
     */
    public List<Refusal> refusals(final UUID playerId) {
        return this.refusals.stream().filter(refusal -> refusal.playerId().equals(playerId)).toList();
    }
}
