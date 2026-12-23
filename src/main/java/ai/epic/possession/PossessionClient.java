package ai.epic.possession;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.possession.ChooseRequest;
import ai.epic.core.api.possession.EntityPossessionRequest;
import ai.epic.core.api.possession.PossessionHud;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionRequest;
import ai.epic.core.api.possession.PossessionService;
import ai.epic.core.api.possession.PossessionStatus;
import java.util.Collection;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;

/**
 * This plugin's use of Core's possession service ({@code EpicAiCoreApi.possession()}): it
 * begins a possession of a Core actor (API 2.62) or of any entity, a Core actor's body or a
 * vanilla mob (API 2.66), or lets the player choose one with a left-click (API 2.67), with the
 * requested HUD. It reads the possession a player is in and releases the player from it
 * ({@link #release}, for {@code /possess release} and the AI tools alike), and it ends every
 * possession this plugin started when the plugin stops.
 *
 * <p>Core owns the possession itself (the seat, the hiding, the isolation, saving and restoring
 * the player, and the HUD), so this class keeps no state; every request is submitted as
 * {@link CoreContract#PLUGIN_KEY}. Core accepts a {@code begin} and starts the possession later. An
 * {@code end} returns the player within the call where Core can confirm it, and otherwise leaves
 * the possession {@code ENDING} until it can. {@code POSSESSION} events report both, and
 * {@link PossessionNotices} relays them. Server thread only, as Core requires for both.</p>
 */
public final class PossessionClient {
    /**
     * The HUD this plugin asks for: the actor's health in a boss bar and its
     * other vitals in the action bar.
     */
    static final PossessionHud HUD = new PossessionHud(true, true);

    /**
     * How far a choosing player's left-click reaches from its eyes, in blocks, as Core documents for
     * {@link PossessionService#choose}. A solid block stops it sooner. Core offers no read of it.
     */
    public static final int CHOOSE_REACH_BLOCKS = 32;

    /** Core's refusal of a HUD it does not offer yet (before plan item F3). */
    static final String HUD_UNAVAILABLE = "possession_hud_unavailable";

    private final PossessionService possession;

    /**
     * The outcome of asking Core to begin a possession.
     *
     * @param result Core's answer to the request that was sent last
     * @param hudDeclined whether Core refused the HUD, so the possession was asked for without it
     */
    public record Begun(ApiResult<PossessionId> result, boolean hudDeclined) {
        /** Validates the result. */
        public Begun {
            Objects.requireNonNull(result, "result");
        }
    }

    /**
     * What came of a release.
     *
     * @param possession the possession the player was in, as Core reported it before
     * @param result Core's answer to ending it; one that another plugin started may be refused
     */
    public record Released(PossessionStatus possession, ApiResult<PossessionStatus> result) {
    }

    /**
     * Creates the client over Core's possession service.
     *
     * @param possession {@code EpicAiCoreApi.possession()}
     */
    public PossessionClient(final PossessionService possession) {
        this.possession = Objects.requireNonNull(possession, "possession");
    }

    /**
     * Asks Core to possess an actor for a player, with the HUD; when Core does not offer the HUD
     * yet, asks again once without it.
     *
     * @param playerId the player who possesses
     * @param actorId the actor
     * @param mode watching only, or controlling
     * @param allowWorldActions whether the possession's keys may change the world
     * @return Core's answer and whether the HUD was dropped
     */
    public Begun begin(
        final UUID playerId,
        final ActorId actorId,
        final PossessionMode mode,
        final boolean allowWorldActions
    ) {
        return withHudFallback(hud -> this.possession.begin(
            new PossessionRequest(CoreContract.PLUGIN_KEY, playerId, actorId, mode, hud, allowWorldActions)
        ));
    }

    /**
     * Asks Core to possess an entity for a player: a Core actor's body as that actor, or a
     * vanilla mob (API 2.66). The HUD is asked for and dropped once, as for {@link #begin}.
     *
     * @param playerId the player who possesses
     * @param entityId the entity's UUID
     * @param mode watching only, or controlling
     * @param allowWorldActions whether the possession's keys may change the world
     * @return Core's answer and whether the HUD was dropped
     */
    public Begun beginEntity(
        final UUID playerId,
        final UUID entityId,
        final PossessionMode mode,
        final boolean allowWorldActions
    ) {
        return withHudFallback(hud -> this.possession.beginEntity(
            new EntityPossessionRequest(CoreContract.PLUGIN_KEY, playerId, entityId, mode, hud, allowWorldActions)
        ));
    }

    /**
     * Asks Core to make the player a choosing ghost whose next left-click on an actor or mob
     * starts the possession (API 2.67). The HUD is asked for and dropped once, as for
     * {@link #begin}.
     *
     * @param playerId the player who chooses
     * @param mode watching only, or controlling, for the possession the click starts
     * @param allowWorldActions whether that possession's keys may change the world
     * @return Core's answer and whether the HUD was dropped
     */
    public Begun choose(final UUID playerId, final PossessionMode mode, final boolean allowWorldActions) {
        return withHudFallback(hud -> this.possession.choose(
            new ChooseRequest(CoreContract.PLUGIN_KEY, playerId, mode, hud, allowWorldActions)
        ));
    }

    private static Begun withHudFallback(final Function<PossessionHud, ApiResult<PossessionId>> request) {
        final ApiResult<PossessionId> withHud = request.apply(HUD);
        if (withHud.outcome() != ApiOutcome.UNSUPPORTED || !HUD_UNAVAILABLE.equals(withHud.code())) {
            return new Begun(withHud, false);
        }
        return new Begun(request.apply(PossessionHud.NONE), true);
    }

    /**
     * The player's current possession, whoever started it.
     *
     * @param playerId the player
     * @return its status, or empty when the player possesses nothing
     */
    public Optional<PossessionStatus> current(final UUID playerId) {
        return this.possession.byPlayer(playerId).value();
    }

    /**
     * A possession by its id, also once it is over, for as long as Core remembers it.
     *
     * @param possessionId the possession
     * @return its status, or empty when Core does not know it
     */
    public Optional<PossessionStatus> status(final PossessionId possessionId) {
        return this.possession.status(possessionId).value();
    }

    /**
     * Releases a player from what they possess, watch or choose now, whoever started it. Core puts the
     * player back.
     *
     * @param playerId the player
     * @return what came of it, or empty when the player is in no possession, so that Core was asked for
     *     nothing
     */
    public Optional<Released> release(final UUID playerId) {
        return this.current(playerId).map(status -> new Released(status, this.end(status.id())));
    }

    private ApiResult<PossessionStatus> end(final PossessionId possessionId) {
        return this.possession.end(CoreContract.PLUGIN_KEY, possessionId);
    }

    /**
     * Ends each of these players' possessions that this plugin started, as the plugin stops.
     *
     * @param playerIds the players to check, typically every online player
     * @return how many ends Core accepted
     */
    public int endOwned(final Collection<UUID> playerIds) {
        int ended = 0;
        for (final UUID playerId : playerIds) {
            final Optional<PossessionStatus> owned = this.current(playerId)
                .filter(status -> status.submitter().equals(CoreContract.PLUGIN_KEY));
            if (owned.isPresent() && this.end(owned.get().id()).value().isPresent()) {
                ended++;
            }
        }
        return ended;
    }
}
