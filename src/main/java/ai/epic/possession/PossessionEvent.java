package ai.epic.possession;

import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.possession.PossessionId;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;

/**
 * One of Core's {@link CoreEventKind#POSSESSION} events in the terms this plugin uses: which
 * possession it concerns, what happened and when. The constants are the codes Core publishes; one
 * that ends in an underscore is followed by a reason or a refusal code. {@link PossessionNotices}
 * tells the player about them and {@link PossessionHistory} remembers them. Immutable.
 *
 * @param id the possession the event references
 * @param code Core's event code
 * @param at when it happened
 */
record PossessionEvent(PossessionId id, String code, Instant at) {
    /** The player is saved, flies hidden and chooses what to possess. */
    static final String CHOOSING = "possession_choosing";
    /** The player is behind the actor's or mob's eyes. */
    static final String STARTED = "possession_started";
    /** A left-click while choosing was refused, and the player keeps choosing. */
    static final String CHOICE_REFUSED = "possession_choice_refused_";
    /** An accepted possession never started. */
    static final String FAILED = "possession_failed_";
    /** The possession is over, but Core could not confirm that the player is back as before. */
    static final String RETURN_PENDING = "possession_return_pending_";
    /** The possession is over and the player is back. */
    static final String ENDED = "possession_ended_";

    /**
     * Reads one of Core's events.
     *
     * @param event the event as Core delivers it
     * @return the possession event, or empty for another kind or a reference that names no possession
     */
    static Optional<PossessionEvent> of(final CoreEvent event) {
        if (event.kind() != CoreEventKind.POSSESSION || event.stableReference().isEmpty()) {
            return Optional.empty();
        }
        try {
            final PossessionId id = new PossessionId(UUID.fromString(event.stableReference().get()));
            return Optional.of(new PossessionEvent(id, event.code(), event.occurredAt()));
        } catch (final IllegalArgumentException notUuid) {
            return Optional.empty();
        }
    }
}
