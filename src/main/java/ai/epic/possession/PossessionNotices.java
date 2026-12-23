package ai.epic.possession;

import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.event.CoreEventListener;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionService;
import ai.epic.core.api.possession.PossessionStatus;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;

/**
 * Tells each player what happens to the possessions this plugin started. Core's
 * {@link CoreEventKind#POSSESSION} events ({@code possession_started},
 * {@code possession_ended_<reason>} and {@code possession_failed_<code>}, read as a
 * {@link PossessionEvent}) become one line to that possession's player through a
 * {@link PlayerMessenger}; an end names Core's detail code when it says more than the reason
 * (for example {@code control_actor_held} behind {@code ACTOR_UNAVAILABLE}). While choosing,
 * each refused left-click ({@code possession_choice_refused_<code>}) is named too; the start of
 * choosing ({@code possession_choosing}) needs no line, since the command's reply says it.
 *
 * <p>The Paper bootstrap passes it Core's events, subscribed as {@link CoreContract#PLUGIN_KEY},
 * until the plugin stops. It reads the possession's retained status to find the player and
 * ignores possessions another plugin or an operator started ({@link #concerns}). Core delivers
 * events on the server thread; the listener only reads and sends, and never blocks.</p>
 */
public final class PossessionNotices implements CoreEventListener {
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
        PossessionEvent.of(event).ifPresent(this::announce);
    }

    /**
     * Whether a possession's player is told what happens to it: only when this plugin started it.
     *
     * @param status the possession
     * @return whether they are, as long as Core's events reach this plugin
     */
    public static boolean concerns(final PossessionStatus status) {
        return status.submitter().equals(CoreContract.PLUGIN_KEY);
    }

    private void announce(final PossessionEvent event) {
        final Optional<PossessionStatus> status = this.possession.status(event.id()).value()
            .filter(PossessionNotices::concerns);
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
        if (code.equals(PossessionEvent.STARTED)) {
            return Optional.of((status.mode() == PossessionMode.OBSERVE ? "Watching" : "Controlling")
                + status.mob().map(mob -> " " + mob.type() + " " + mob.entityId()).orElse(" actor " + status.actorId())
                + ". /possess release returns you.");
        }
        if (code.startsWith(PossessionEvent.ENDED)) {
            final String reason = code.substring(PossessionEvent.ENDED.length());
            final String detail = status.detailCode();
            return Optional.of("Possession ended: " + reason.replace('_', ' ').toLowerCase(Locale.ROOT)
                + (detail.isBlank() || detail.equalsIgnoreCase(reason) ? "" : " (" + detail + ")") + ".");
        }
        if (code.startsWith(PossessionEvent.CHOICE_REFUSED)) {
            return Optional.of("That can't be possessed: "
                + code.substring(PossessionEvent.CHOICE_REFUSED.length()) + ".");
        }
        if (code.startsWith(PossessionEvent.FAILED)) {
            return Optional.of("Possession failed: " + code.substring(PossessionEvent.FAILED.length()) + ".");
        }
        return Optional.empty();
    }
}
