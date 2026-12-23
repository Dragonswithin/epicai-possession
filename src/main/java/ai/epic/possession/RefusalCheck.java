package ai.epic.possession;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorActivity;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorLifecycleState;
import ai.epic.core.api.actor.ActorProviderKey;
import ai.epic.core.api.actor.ActorSnapshot;
import ai.epic.core.api.actor.ReflexEpisodeKind;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.capability.ActorConduct;
import ai.epic.core.api.capability.CapabilityAvailability;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionStatus;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Says what would refuse a possession now, without asking Core to begin one. Core decides, and its
 * reply to a request is the only full answer; this class evaluates the same rules
 * ({@link RefusalRule}) as far as Core's public reads and {@link ServerView} show them, for the AI
 * tools ({@code ai.epic.possession.tools.PossessionTools}). {@link #mayEnd} says beforehand whether
 * Core would refuse this plugin the end of a possession.
 *
 * <p>Every rule yields a {@link Finding} with the value that was seen. What Core does not publish
 * is {@link Result#UNKNOWN}, never met: whether its {@code possession.plugins} names this plugin,
 * its store of saved players, a physics prediction, and which mobs it can drive. One rule is close
 * but not exact: an open flight, fight or escape is read from the reflex Core reports for the actor,
 * while Core refuses control as long as that reflex holds the body. How far a left-click reaches is
 * no rule here, because Core ignores a click that hits nothing instead of refusing it;
 * {@link #reach} says how far away a target is.</p>
 *
 * <p>Reads only, loads nothing and keeps nothing. Server thread only, as {@code activity} and the
 * live body require.</p>
 */
public final class RefusalCheck {
    private static final String UNPUBLISHED = "Core does not publish it";

    /** The reflexes that keep the body from a controller. Eating to recover is one that does not. */
    private static final Set<ReflexEpisodeKind> ESCAPES = Set.of(
        ReflexEpisodeKind.HARM_EGRESS, ReflexEpisodeKind.BREATHING_RECOVERY,
        ReflexEpisodeKind.THREAT_FLIGHT, ReflexEpisodeKind.GUARD_ENGAGEMENT
    );

    private final EpicAiCoreApi core;
    private final PossessionOverview overview;
    private final ServerView server;

    /** What a rule says now. */
    public enum Result {
        /** It allows the possession. */
        MET,
        /** It refuses the possession. */
        BROKEN,
        /** Nothing this plugin can read tells. */
        UNKNOWN,
        /** An earlier rule is broken, so there is nothing to look at. */
        NOT_CHECKED
    }

    /**
     * One rule, evaluated.
     *
     * @param rule the rule
     * @param result what it says
     * @param seen the value it saw, or why it saw none
     */
    public record Finding(RefusalRule rule, Result result, String seen) {
    }

    /**
     * Creates the check.
     *
     * @param core the API service Core registered
     * @param overview who possesses what
     * @param server what only Paper knows
     */
    public RefusalCheck(final EpicAiCoreApi core, final PossessionOverview overview, final ServerView server) {
        this.core = Objects.requireNonNull(core, "core");
        this.overview = Objects.requireNonNull(overview, "overview");
        this.server = Objects.requireNonNull(server, "server");
    }

    /**
     * Evaluates the rules about the player.
     *
     * @param asked the player, or empty when the one asked about is not on the server
     * @return one finding for each rule, in order
     */
    public List<Finding> player(final Optional<ServerView.OnlinePlayer> asked) {
        if (asked.isEmpty()) {
            return stopped(RefusalRule.PLAYER_OFFLINE, "no player on the server has this name or id",
                RefusalRule.PERMISSION_MISSING, RefusalRule.RETURN_PENDING);
        }
        final ServerView.OnlinePlayer player = asked.get();
        final Optional<PossessionStatus> current = this.overview.of(player.id())
            .map(PossessionOverview.Held::status);
        final Optional<PossessionStatus> returning = this.overview.returning(player.id())
            .map(PossessionOverview.Held::status);
        return List.of(
            new Finding(RefusalRule.PLAYER_OFFLINE, Result.MET, "on the server"),
            judge(RefusalRule.PERMISSION_MISSING, player.mayPossess(),
                (player.mayPossess() ? "has " : "does not have ") + PossessCommands.PERMISSION),
            judge(RefusalRule.PLAYER_ALREADY_POSSESSING, current.isEmpty(),
                current.map(RefusalCheck::describe).orElse("possesses nothing")),
            judge(RefusalRule.PLAYER_DEAD, !player.dead(), player.dead() ? "dead" : "alive"),
            unknown(RefusalRule.STORE_UNAVAILABLE, UNPUBLISHED),
            returning
                .map(status -> judge(RefusalRule.RETURN_PENDING, false,
                    "possession " + status.id() + " reads " + status.detailCode()))
                .orElseGet(() -> unknown(RefusalRule.RETURN_PENDING,
                    "none reported since this plugin started; Core does not publish older ones"))
        );
    }

    /**
     * Evaluates the rules about a Core actor that stop one mode. Every rule stops controlling. The few that
     * stop watching too are cheap to read; the others make Core look through its running requests, so a
     * caller with many actors asks for {@link PossessionMode#OBSERVE} first.
     *
     * @param actorId the actor
     * @param mode watching or controlling
     * @return one finding for each rule that stops the mode, in order
     */
    public List<Finding> actor(final ActorId actorId, final PossessionMode mode) {
        final List<Finding> findings = this.actorRules(actorId, mode);
        return findings.stream().filter(finding -> finding.rule().stops(mode)).toList();
    }

    private List<Finding> actorRules(final ActorId actorId, final PossessionMode mode) {
        // The conduct comes before the snapshot, for the reason the method snapshot gives.
        final ApiResult<ActorConduct> conduct = this.core.actors().conduct(actorId);
        final ApiResult<ActorSnapshot> registered = this.core.actors().snapshot(actorId);
        if (registered.value().isEmpty()) {
            return stopped(RefusalRule.ACTOR_NOT_FOUND, "Core answers " + registered.code(),
                RefusalRule.ACTOR_NOT_AUTHORIZED, RefusalRule.POSSESSION_BLOCKED);
        }
        final ActorSnapshot actor = registered.value().get();
        final List<Finding> findings = new ArrayList<>();
        findings.add(new Finding(RefusalRule.ACTOR_NOT_FOUND, Result.MET, "registered"));
        findings.add(authority(actor));
        findings.add(this.free(RefusalRule.ACTOR_ALREADY_POSSESSED, this.core.possession().byActor(actorId)));
        findings.add(this.capability(RefusalRule.ACTOR_POSSESSION_UNSUPPORTED, actorId,
            ActorCapability.PLAYER_POSSESSION));
        if (mode == PossessionMode.CONTROL) {
            findings.addAll(this.controlRules(actor));
        }
        findings.add(judge(RefusalRule.ACTOR_NOT_PHYSICAL, actor.bindingAvailable(),
            (actor.bindingAvailable() ? "body loaded, " : "no loaded body, ") + state(actor)));
        findings.add(conduct.value()
            .map(owner -> judge(RefusalRule.POSSESSION_BLOCKED, owner.possessable(),
                owner.possessable() ? "its owner allows it" : "its owner blocks it"))
            .orElseGet(() -> actor.bindingAvailable() ? unread(RefusalRule.POSSESSION_BLOCKED, conduct)
                : new Finding(RefusalRule.POSSESSION_BLOCKED, Result.NOT_CHECKED,
                    "kept with the body, which is not loaded")));
        return findings;
    }

    /** The rules that stop controlling an actor and leave watching it allowed. */
    private List<Finding> controlRules(final ActorSnapshot actor) {
        final ApiResult<ActorActivity> activity = this.core.actors().activity(actor.actorId());
        return List.of(
            this.capability(RefusalRule.ACTOR_CONTROL_UNSUPPORTED, actor.actorId(), ActorCapability.PLAYER_CONTROL),
            judge(RefusalRule.ACTOR_HELD, actor.lifecycleState() != ActorLifecycleState.HELD, state(actor)),
            escaping(activity),
            unknown(RefusalRule.ACTOR_PREDICTION_ACTIVE, UNPUBLISHED),
            activity.value()
                .map(now -> judge(RefusalRule.ACTOR_SLEEPING, !now.sleeping(), now.sleeping() ? "asleep" : "not asleep"))
                .orElseGet(() -> unread(RefusalRule.ACTOR_SLEEPING, activity))
        );
    }

    private static String state(final ActorSnapshot actor) {
        return "state " + PossessionOverview.word(actor.lifecycleState());
    }

    /**
     * Evaluates the rules about an entity: those of the actor whose body it is, or those of a vanilla
     * mob.
     *
     * @param entityId the entity's UUID
     * @return one finding for each rule, in order
     */
    public List<Finding> entity(final UUID entityId) {
        final Optional<ServerView.LoadedEntity> loaded = this.server.entity(entityId);
        if (loaded.isEmpty()) {
            final String registry = this.core.capabilities()
                .availability(new ActorId(entityId), ActorCapability.PLAYER_POSSESSION).code();
            return stopped(RefusalRule.ENTITY_NOT_FOUND,
                "no loaded entity has this id, and as an actor's id Core answers " + registry,
                RefusalRule.ENTITY_NOT_A_MOB, RefusalRule.MOB_CONTROL_UNSUPPORTED);
        }
        final ServerView.LoadedEntity entity = loaded.get();
        final List<Finding> findings = new ArrayList<>();
        findings.add(new Finding(RefusalRule.ENTITY_NOT_FOUND, Result.MET, "a loaded " + entity.type()));
        final Optional<ActorId> body = this.bodyOf(entityId);
        if (body.isPresent()) {
            findings.addAll(this.actor(body.get(), PossessionMode.CONTROL));
            return List.copyOf(findings);
        }
        if (!entity.mob()) {
            findings.addAll(stopped(RefusalRule.ENTITY_NOT_A_MOB, entity.type() + " is not a mob",
                RefusalRule.PLUGIN_NOT_NAMED, RefusalRule.MOB_CONTROL_UNSUPPORTED));
            return List.copyOf(findings);
        }
        findings.add(new Finding(RefusalRule.ENTITY_NOT_A_MOB, Result.MET, entity.type() + " is a mob"));
        findings.addAll(this.leftClick());
        findings.add(this.free(RefusalRule.MOB_ALREADY_POSSESSED, this.core.possession().byEntity(entityId)));
        findings.add(judge(RefusalRule.MOB_RIDDEN, !entity.riddenByPlayer(),
            entity.riddenByPlayer() ? "a player rides it" : "no player rides it"));
        findings.add(unknown(RefusalRule.MOB_CONTROL_UNSUPPORTED, UNPUBLISHED));
        return List.copyOf(findings);
    }

    /**
     * Evaluates what choosing by left-click needs besides the player's rules. The target's rules apply
     * to whatever is clicked.
     *
     * @return one finding
     */
    public List<Finding> leftClick() {
        return List.of(unknown(RefusalRule.PLUGIN_NOT_NAMED, UNPUBLISHED));
    }

    /**
     * The actor whose body a loaded entity is. Core's lookup by body ends in a snapshot, so an entity that is
     * not loaded is not looked up: if its actor just lost it, nobody would be told ({@link #snapshot}).
     *
     * @param entityId the entity's UUID
     * @return the actor, or empty for any other entity and for every one that is not loaded
     */
    public Optional<ActorId> bodyOf(final UUID entityId) {
        return this.server.entity(entityId)
            .flatMap(loaded -> this.core.actors().byProviderKey(ActorProviderKey.paperMannequin(entityId)).value())
            .map(ActorSnapshot::actorId);
    }

    /**
     * Core's snapshot of an actor, taken so that a lost body is still announced. Core announces one on the
     * first read that finds it gone, but a snapshot only takes note of the loss, and then the announcement
     * never comes. Reading the conduct does announce it, so that goes first.
     *
     * @param actorId the actor
     * @return Core's answer
     */
    public ApiResult<ActorSnapshot> snapshot(final ActorId actorId) {
        this.core.actors().conduct(actorId);
        return this.core.actors().snapshot(actorId);
    }

    /**
     * How far a player is from a target, to compare with {@link PossessionClient#CHOOSE_REACH_BLOCKS}.
     *
     * @param player the player, or empty when not on the server
     * @param target what the player would click, if it is known
     * @return the distance in words, or why there is none
     */
    public String reach(final Optional<ServerView.OnlinePlayer> player, final Optional<PossessTarget> target) {
        if (player.isEmpty()) {
            return "not measured: the player is not on the server";
        }
        if (target.isEmpty()) {
            return "not measured: no target was given";
        }
        final Optional<WorldPosition> feet = this.entityOf(target.get()).flatMap(this.server::entity)
            .map(ServerView.LoadedEntity::position);
        if (feet.isEmpty()) {
            return "not measured: the target is not loaded";
        }
        final WorldPosition eyes = player.get().eyes();
        if (!eyes.worldId().equals(feet.get().worldId())) {
            return "the target is in another world, " + feet.get().worldKey();
        }
        return String.format(Locale.ROOT, "%.1f blocks from the player's eyes to the target's feet",
            Math.sqrt(eyes.distanceSquared(feet.get())));
    }

    /** The entity a target is: itself, or an actor's body, which Core names in the actor's provider key. */
    private Optional<UUID> entityOf(final PossessTarget target) {
        if (!target.actor()) {
            return Optional.of(target.id());
        }
        return this.snapshot(new ActorId(target.id())).value().map(ActorSnapshot::providerKey)
            .filter(key -> key.namespace().equals(ActorProviderKey.PAPER_MANNEQUIN_NAMESPACE))
            .map(key -> UUID.fromString(key.value()));
    }

    /**
     * The refusal a request would meet first.
     *
     * @param findings the evaluated rules, in order
     * @param mode watching or controlling
     * @return the first broken rule that stops this mode, or empty when none is known to
     */
    public static Optional<RefusalRule> refusedBy(final List<Finding> findings, final PossessionMode mode) {
        return with(findings, Result.BROKEN, mode).stream().findFirst();
    }

    /**
     * The rules that have one result and stop one mode.
     *
     * @param findings the evaluated rules, in order
     * @param result the result to look for
     * @param mode watching or controlling
     * @return the rules, in the same order
     */
    public static List<RefusalRule> with(final List<Finding> findings, final Result result, final PossessionMode mode) {
        return findings.stream()
            .filter(finding -> finding.result() == result && finding.rule().stops(mode))
            .map(Finding::rule)
            .toList();
    }

    /**
     * Whether Core lets this plugin end a possession: one that it started, or one of an actor that it owns
     * or that is delegated to it. Unlike for a start, being named in Core's {@code possession.plugins} does
     * not count. A mob has no owner, and nor has a player who still chooses, so there only the start does.
     *
     * @param status the possession
     * @return whether it does
     */
    public boolean mayEnd(final PossessionStatus status) {
        return status.submitter().equals(CoreContract.PLUGIN_KEY)
            || this.snapshot(status.actorId()).value()
                .filter(actor -> authority(actor).result() == Result.MET).isPresent();
    }

    private static Finding authority(final ActorSnapshot actor) {
        final String self = CoreContract.PLUGIN_KEY.value();
        if (actor.ownerKey().namespace().equals(self)) {
            return new Finding(RefusalRule.ACTOR_NOT_AUTHORIZED, Result.MET, "this plugin owns it");
        }
        if (actor.delegatedControllers().contains(self)) {
            return new Finding(RefusalRule.ACTOR_NOT_AUTHORIZED, Result.MET,
                "its owner delegates control to this plugin");
        }
        return unknown(RefusalRule.ACTOR_NOT_AUTHORIZED, actor.ownerKey().namespace()
            + " owns it and has not delegated control to this plugin; Core does not publish possession.plugins");
    }

    private Finding free(final RefusalRule rule, final ApiResult<PossessionStatus> possessor) {
        return possessor.value()
            .map(status -> judge(rule, false, "player " + this.name(status.playerId()) + " "
                + (status.mode() == PossessionMode.OBSERVE ? "watches" : "controls") + " it"))
            .orElseGet(() -> judge(rule, true, "nobody possesses it"));
    }

    private Finding capability(final RefusalRule rule, final ActorId actorId, final ActorCapability capability) {
        final boolean supported = this.core.capabilities().availability(actorId, capability).value()
            .map(CapabilityAvailability::supported).orElse(false);
        return judge(rule, supported,
            PossessionOverview.word(capability) + (supported ? " supported" : " not supported"));
    }

    private static Finding escaping(final ApiResult<ActorActivity> activity) {
        if (activity.value().isEmpty()) {
            return unread(RefusalRule.ACTOR_ESCAPING_HARM, activity);
        }
        return activity.value().get().reflex()
            .map(reflex -> judge(RefusalRule.ACTOR_ESCAPING_HARM, !ESCAPES.contains(reflex.kind()),
                "reflex " + reflex.kind().eventWord() + " (" + reflex.reference() + ")"))
            .orElseGet(() -> judge(RefusalRule.ACTOR_ESCAPING_HARM, true, "no reflex"));
    }

    private String name(final UUID playerId) {
        return this.server.players().stream().filter(player -> player.id().equals(playerId))
            .map(ServerView.OnlinePlayer::name).findFirst().orElseGet(playerId::toString);
    }

    private static String describe(final PossessionStatus status) {
        return PossessionOverview.target(status)
            .map(target -> (status.mode() == PossessionMode.OBSERVE ? "watches " : "controls ")
                + status.mob().map(mob -> mob.type() + " " + target).orElse("actor " + target))
            .orElse("chooses what to possess");
    }

    private static Finding judge(final RefusalRule rule, final boolean met, final String seen) {
        return new Finding(rule, met ? Result.MET : Result.BROKEN, seen);
    }

    private static Finding unknown(final RefusalRule rule, final String why) {
        return new Finding(rule, Result.UNKNOWN, why);
    }

    private static Finding unread(final RefusalRule rule, final ApiResult<?> refused) {
        return unknown(rule, "Core answers " + refused.code());
    }

    /** A broken rule that leaves the rules from {@code first} to {@code last} with nothing to look at. */
    private static List<Finding> stopped(
        final RefusalRule broken,
        final String seen,
        final RefusalRule first,
        final RefusalRule last
    ) {
        final List<Finding> findings = new ArrayList<>();
        findings.add(judge(broken, false, seen));
        EnumSet.range(first, last).forEach(rule ->
            findings.add(new Finding(rule, Result.NOT_CHECKED, "nothing to look at: " + broken.code())));
        return List.copyOf(findings);
    }
}
