package ai.epic.possession;

import ai.epic.core.api.possession.PossessionMode;
import java.util.EnumSet;
import java.util.Set;

/**
 * Every rule that can refuse a possession, in the order in which {@code /possess <id>} meets them:
 * first the player's, then the target's, which is a Core actor or a vanilla mob. A rule has the
 * code of its refusal, the modes it stops and what would satisfy it. {@link RefusalCheck} evaluates
 * them.
 *
 * <p>The codes are Core's own, from the contract of {@code PossessionService}, so two rules can
 * share one. Only {@link #PERMISSION_MISSING} is named here, because Paper refuses the command
 * before this plugin sees it. {@code possession_save_unavailable} is no rule and has no entry: Core
 * could not store the player's copy, which shows only in its reply to a request.</p>
 */
public enum RefusalRule {
    /** The player is on the server. */
    PLAYER_OFFLINE("player_offline", "The player joins the server."),
    /** The player holds the command's permission. */
    PERMISSION_MISSING("permission_missing",
        "The player gets the permission " + PossessCommands.PERMISSION + ", which operators have by default."),
    /** The player possesses nothing yet. This plugin checks it itself before it asks Core. */
    PLAYER_ALREADY_POSSESSING("player_already_possessing", "The player runs /possess release."),
    /** The player is alive. */
    PLAYER_DEAD("player_dead", "The player respawns."),
    /** Core has read the player copies it saved for earlier possessions. */
    STORE_UNAVAILABLE("possession_store_unavailable",
        "Core finishes reading its saved player copies, which it does after a server start."),
    /** Core has put the player back from every earlier possession. */
    RETURN_PENDING("player_return_pending",
        "Core puts the player back from the earlier possession, after the respawn if they died; joining again can "
            + "complete that. Deleting the saved copy instead would lose what the player had."),

    /** Core's registry knows the actor. */
    ACTOR_NOT_FOUND("actor_not_found", "The id is that of a registered actor."),
    /** This plugin may possess the actor. */
    ACTOR_NOT_AUTHORIZED("not_authorized",
        "Core's config.yml names " + CoreContract.PLUGIN_KEY.value()
            + " in possession.plugins, or the plugin that owns the actor delegates control to it."),
    /** Nobody else possesses the actor. */
    ACTOR_ALREADY_POSSESSED("actor_already_possessed", "The other player runs /possess release."),
    /** The actor's kind can be possessed. */
    ACTOR_POSSESSION_UNSUPPORTED("possession_unsupported", "Another actor is chosen, of a kind that can be possessed."),
    /** The actor's kind can be controlled. */
    ACTOR_CONTROL_UNSUPPORTED("possession_unsupported", PossessionMode.CONTROL,
        "Another actor is chosen, of a kind that can be controlled."),
    /** No plugin or operator holds the actor in place. */
    ACTOR_HELD("actor_held", PossessionMode.CONTROL, "The plugin or operator that holds the actor lets it go."),
    /** The actor is not escaping, fleeing or fighting. */
    ACTOR_ESCAPING_HARM("actor_escaping_harm", PossessionMode.CONTROL,
        "The escape, flight or fight ends, which it does by itself."),
    /** Core runs no physics prediction with the actor. */
    ACTOR_PREDICTION_ACTIVE("actor_prediction_active", PossessionMode.CONTROL,
        "Core's physics prediction for the actor ends."),
    /** The actor is awake. */
    ACTOR_SLEEPING("actor_sleeping", PossessionMode.CONTROL, "The actor wakes up."),
    /** The actor has a loaded body. */
    ACTOR_NOT_PHYSICAL("actor_not_physical",
        "The actor has a loaded body again: a player comes near it, or its plugin gives it a new one."),
    /** The actor's owner allows possession, as it does unless it chose otherwise. */
    POSSESSION_BLOCKED("possession_blocked", "The plugin that owns the actor allows possession of it."),

    /** The entity is loaded. */
    ENTITY_NOT_FOUND("entity_not_found", "The id is right and the entity is loaded, as it is while a player is near it."),
    /** The entity is a mob. */
    ENTITY_NOT_A_MOB("entity_not_a_mob", "An actor or a mob is chosen."),
    /** Core lets this plugin possess mobs, which have no owner, and lets players choose by left-click. */
    PLUGIN_NOT_NAMED("not_authorized",
        "Core's config.yml names " + CoreContract.PLUGIN_KEY.value() + " in possession.plugins."),
    /** Nobody else possesses the mob. */
    MOB_ALREADY_POSSESSED("mob_already_possessed", "The other player runs /possess release."),
    /** No player sits on the mob. */
    MOB_RIDDEN("mob_ridden", "The rider gets off."),
    /** Core can drive this type of mob. */
    MOB_CONTROL_UNSUPPORTED("possession_unsupported", PossessionMode.CONTROL,
        "Another mob is chosen, of a type that Core can drive.");

    private final String code;
    private final Set<PossessionMode> stops;
    private final String satisfiedBy;

    RefusalRule(final String code, final String satisfiedBy) {
        this(code, EnumSet.allOf(PossessionMode.class), satisfiedBy);
    }

    RefusalRule(final String code, final PossessionMode only, final String satisfiedBy) {
        this(code, EnumSet.of(only), satisfiedBy);
    }

    RefusalRule(final String code, final Set<PossessionMode> stops, final String satisfiedBy) {
        this.code = code;
        this.stops = stops;
        this.satisfiedBy = satisfiedBy;
    }

    /**
     * The code of the refusal when the rule is broken.
     *
     * @return Core's code, or {@code permission_missing}
     */
    public String code() {
        return this.code;
    }

    /**
     * Whether a broken rule stops this mode. Some stop controlling only, and watching still works.
     *
     * @param mode watching or controlling
     * @return whether it does
     */
    public boolean stops(final PossessionMode mode) {
        return this.stops.contains(mode);
    }

    /**
     * What has to be true or happen for the rule to allow a possession.
     *
     * @return one or two sentences
     */
    public String satisfiedBy() {
        return this.satisfiedBy;
    }
}
