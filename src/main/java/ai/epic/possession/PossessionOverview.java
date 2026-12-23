package ai.epic.possession;

import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * What this plugin reports about itself, read in one place so that {@code /possess status}
 * ({@link PossessCommands}) and the AI tools ({@code ai.epic.possession.tools.PossessionTools})
 * always agree: the Core API it found and needs, whether Core advertises player possession and
 * control, and which player possesses what since when.
 *
 * <p>Core owns every possession and offers no list of them. {@link #all} therefore asks about each
 * online player and adds the possessions that are over while their player is not confirmed back:
 * Core no longer names those by player, but {@link PossessionHistory} still knows them. Start times
 * come from the history too. Reads only and keeps nothing. Server thread only, as the history
 * is.</p>
 */
public final class PossessionOverview {
    /** What Core's status gives as the actor while the player has not chosen one. */
    private static final UUID NOTHING_CHOSEN = new UUID(0L, 0L);

    private final EpicAiCoreApi core;
    private final PossessionClient client;
    private final PossessionHistory history;

    /**
     * What Core offers this plugin.
     *
     * @param found the API version Core serves
     * @param required the version this plugin needs, {@link CoreContract#REQUIRED_API}
     * @param possessionAdvertised whether Core advertises player possession, without which nothing can
     *     be possessed
     * @param controlAdvertised whether Core advertises player control, without which actors can only be
     *     watched
     */
    public record CoreSide(
        ApiVersion found,
        ApiVersion required,
        boolean possessionAdvertised,
        boolean controlAdvertised
    ) {
    }

    /**
     * One possession and when it began.
     *
     * @param status Core's status of it
     * @param since when the player began to choose or, once something is picked, to possess; empty when
     *     Core has not reported that to this plugin
     */
    public record Held(PossessionStatus status, Optional<Instant> since) {
    }

    /**
     * Creates the overview.
     *
     * @param core the API service Core registered
     * @param client this plugin's use of Core's possession service
     * @param history the start times Core reported
     */
    public PossessionOverview(final EpicAiCoreApi core, final PossessionClient client, final PossessionHistory history) {
        this.core = Objects.requireNonNull(core, "core");
        this.client = Objects.requireNonNull(client, "client");
        this.history = Objects.requireNonNull(history, "history");
    }

    /**
     * What Core offers now.
     *
     * @return the versions and what Core advertises
     */
    public CoreSide core() {
        final Set<ActorCapability> platform = this.core.capabilities().platformCapabilities();
        return new CoreSide(
            this.core.apiVersion(), CoreContract.REQUIRED_API,
            platform.contains(ActorCapability.PLAYER_POSSESSION), platform.contains(ActorCapability.PLAYER_CONTROL)
        );
    }

    /**
     * The possession a player is in, whoever started it.
     *
     * @param playerId the player
     * @return it, or empty when the player possesses nothing
     */
    public Optional<Held> of(final UUID playerId) {
        return this.client.current(playerId)
            .map(status -> new Held(status, this.history.open().getOrDefault(status.id(), Optional.empty())));
    }

    /**
     * The possession a player has left without being confirmed back, which keeps the player from
     * possessing again.
     *
     * @param playerId the player
     * @return it, or empty when this plugin has heard of none; Core may still hold one from before the
     *     plugin started
     */
    public Optional<Held> returning(final UUID playerId) {
        return this.returning().stream().filter(held -> held.status().playerId().equals(playerId)).findFirst();
    }

    /**
     * Every possession this plugin can find, each once.
     *
     * @param onlinePlayers the players to ask about; the result follows their order
     * @return their possessions, then those of players who are not confirmed back
     */
    public List<Held> all(final Collection<UUID> onlinePlayers) {
        final Map<PossessionId, Held> found = new LinkedHashMap<>();
        onlinePlayers.forEach(playerId -> this.of(playerId).ifPresent(held -> found.put(held.status().id(), held)));
        this.returning().forEach(held -> found.putIfAbsent(held.status().id(), held));
        return List.copyOf(found.values());
    }

    private List<Held> returning() {
        return this.history.open().entrySet().stream()
            .flatMap(entry -> this.core.possession().status(entry.getKey()).value().stream()
                .filter(status -> status.state() == PossessionState.ENDING)
                .map(status -> new Held(status, entry.getValue())))
            .toList();
    }

    /**
     * What a possession has taken.
     *
     * @param status Core's status of the possession
     * @return the actor's id or the vanilla mob's entity UUID, or empty while nothing is chosen
     */
    public static Optional<UUID> target(final PossessionStatus status) {
        return Optional.of(status.actorId().value()).filter(id -> !id.equals(NOTHING_CHOSEN));
    }

    /**
     * How this plugin writes one of Core's enum values, such as a possession's mode or state.
     *
     * @param value the value
     * @return its lower-case name
     */
    public static String word(final Enum<?> value) {
        return value.name().toLowerCase(Locale.ROOT);
    }
}
