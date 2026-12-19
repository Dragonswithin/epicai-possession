package ai.epic.possession;

import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.event.CoreEventListener;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionService;
import ai.epic.core.api.possession.PossessionStatus;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Tells each player what happens to the possessions this plugin started. Core's
 * {@link CoreEventKind#POSSESSION} events ({@code possession_started},
 * {@code possession_ended_<reason>} and {@code possession_failed_<code>}, each referencing the
 * possession's UUID) become one line to that possession's player through a
 * {@link PlayerMessenger}; an end names Core's detail code when it says more than the reason
 * (for example {@code control_actor_held} behind {@code ACTOR_UNAVAILABLE}). While choosing,
 * each refused left-click ({@code possession_choice_refused_<code>}) is named too; the start of
 * choosing ({@code possession_choosing}) needs no line, since the command's reply says it.
 *
 * <p>The Paper bootstrap subscribes it as {@link CoreContract#PLUGIN_KEY} and closes the
 * subscription on disable. It reads the possession's retained status to find the player and
 * ignores possessions another plugin or an operator started. Core delivers events on the server
 * thread; the listener only reads and sends, and never blocks.</p>
 */
public final class PossessionNotices implements CoreEventListener {
    private static final String STARTED = "possession_started";
    private static final String ENDED = "possession_ended_";
    private static final String FAILED = "possession_failed_";
    private static final String CHOICE_REFUSED = "possession_choice_refused_";

    private final PossessionService possession;
    private final PlayerMessenger messenger;

    /**
     * Creates the listener.
     *
     * @param possession Core's possession service, for each event's possession status
     * @param messenger how a line reaches a player
     */
    public PossessionNotices(final PossessionService possession, final PlayerMessenger messenger) {
        this.possession = Objects.requireNonNull(possession, "possession");
        this.messenger = Objects.requireNonNull(messenger, "messenger");
    }

    @Override
    public void onCoreEvent(final CoreEvent event) {
        if (event.kind() != CoreEventKind.POSSESSION || event.stableReference().isEmpty()) {
            return;
        }
        final PossessionId possessionId;
        try {
            possessionId = new PossessionId(UUID.fromString(event.stableReference().get()));
        } catch (final IllegalArgumentException notUuid) {
            return;
        }
        final Optional<PossessionStatus> status = this.possession.status(possessionId).value()
            .filter(found -> found.submitter().equals(CoreContract.PLUGIN_KEY));
        status.flatMap(found -> notice(event.code(), found))
            .ifPresent(line -> this.messenger.send(status.get().playerId(), line));
    }

    /**
     * The line a player sees for one possession event code.
     *
     * @param code the event code
     * @param status the possession it concerns
     * @return the line, or empty for a code this plugin does not announce
     */
    static Optional<String> notice(final String code, final PossessionStatus status) {
        if (code.equals(STARTED)) {
            return Optional.of((status.mode() == PossessionMode.OBSERVE ? "Watching" : "Controlling")
                + status.mob().map(mob -> " " + mob.type() + " " + mob.entityId()).orElse(" actor " + status.actorId())
                + ". /possess release returns you.");
        }
        if (code.startsWith(ENDED)) {
            final String reason = code.substring(ENDED.length());
            final String detail = status.detailCode();
            return Optional.of("Possession ended: " + reason.replace('_', ' ').toLowerCase(Locale.ROOT)
                + (detail.isBlank() || detail.equalsIgnoreCase(reason) ? "" : " (" + detail + ")") + ".");
        }
        if (code.startsWith(CHOICE_REFUSED)) {
            return Optional.of("That can't be possessed: " + code.substring(CHOICE_REFUSED.length()) + ".");
        }
        if (code.startsWith(FAILED)) {
            return Optional.of("Possession failed: " + code.substring(FAILED.length()) + ".");
        }
        return Optional.empty();
    }
}
