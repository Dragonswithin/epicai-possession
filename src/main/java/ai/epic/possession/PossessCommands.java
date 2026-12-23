package ai.epic.possession;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorSummary;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * What {@code /possess} means, free of Paper. {@code /possess} alone makes the player a choosing
 * ghost whose next left-click on an actor or mob takes control of it, and {@code /possess watch}
 * does the same to watch through its eyes. With an
 * id, {@code watch <id>} and {@code <id>} do so at once: an id is a Core actor id when Core's
 * registry knows it, and otherwise any entity's UUID, which Core resolves to the actor whose
 * body it is or to a vanilla mob. {@code status} reports what Core offers and the caller's
 * current possession, and {@code release} returns the player, also while choosing. A player who
 * already chooses or possesses is told so and pointed at {@code release}; Core is not asked.
 *
 * <p>Possession is Core's mechanism; this class turns the command into
 * {@link PossessionClient} calls and Core's answers into lines. Core accepts a possession and
 * reports when it starts or ends through events, which {@link PossessionNotices} relays, so a
 * reply here says only that the request went in or why it was refused. What {@code status} prints
 * comes from {@link PossessionOverview} and {@code release} ends through
 * {@link PossessionClient#release}, both of which the AI tools use too, and every refused possession
 * is left with {@link PossessionHistory}, so that it can be explained later. The Paper bootstrap
 * ({@code ai.epic.possession.paper.PossessCommandBridge}) turns the sender into a
 * {@link CommandCaller} and sends the returned lines; Paper itself asks for {@link #PERMISSION}
 * before that. Server thread only, as Core requires for beginning and ending a possession; the
 * registry reads behind tab completion may run anywhere.</p>
 */
public final class PossessCommands {
    /** What a player needs to run {@code /possess}; {@code plugin.yml} declares it for the command. */
    public static final String PERMISSION = "epicaipossession.possess";

    /** Lets a possession's keys change the world through the actor or mob (Core's {@code allowWorldActions}). */
    public static final String WORLD_PERMISSION = "epicaipossession.possess.world";

    /** The reply to arguments this command does not understand. */
    static final String USAGE = "Usage: /possess [watch] [id] | /possess release | /possess status";

    /** Actors farther than this from the player, in blocks, are not suggested. */
    static final double SUGGESTION_RADIUS_BLOCKS = 48.0;

    /** At most this many actor ids are suggested, nearest first. */
    static final int MAXIMUM_SUGGESTIONS = 10;

    /** Registry page size for the suggestion scan; Core accepts 1 to 200. */
    static final int SCAN_PAGE_SIZE = 100;

    /** The suggestion scan reads at most this many pages, so a large registry stays cheap. */
    static final int MAXIMUM_SCANNED_PAGES = 4;

    private final EpicAiCoreApi core;
    private final PossessionClient client;
    private final PossessionOverview overview;
    private final PossessionHistory history;

    /**
     * Creates the command over Core's API.
     *
     * @param core the API service Core registered
     * @param client this plugin's use of Core's possession service
     * @param overview what {@code status} reports
     * @param history where refusals are left
     */
    public PossessCommands(
        final EpicAiCoreApi core,
        final PossessionClient client,
        final PossessionOverview overview,
        final PossessionHistory history
    ) {
        this.core = Objects.requireNonNull(core, "core");
        this.client = Objects.requireNonNull(client, "client");
        this.overview = Objects.requireNonNull(overview, "overview");
        this.history = Objects.requireNonNull(history, "history");
    }

    /**
     * Runs one {@code /possess} command.
     *
     * @param caller who issued it
     * @param arguments the words after {@code /possess}
     * @return the lines to send back, never empty
     */
    public List<String> execute(final CommandCaller caller, final List<String> arguments) {
        final String keyword = arguments.isEmpty() ? "" : arguments.get(0).toLowerCase(Locale.ROOT);
        final boolean watch = keyword.equals("watch");
        if (arguments.size() > 2 || arguments.size() == 2 && !watch) {
            return List.of(USAGE);
        }
        if (keyword.equals("status") && arguments.size() == 1) {
            return this.status(caller);
        }
        if (caller.playerId().isEmpty()) {
            return List.of("Only a player can possess or release an actor.");
        }
        final UUID playerId = caller.playerId().get();
        if (keyword.equals("release") && arguments.size() == 1) {
            return List.of(this.release(playerId));
        }
        final PossessionMode mode = watch ? PossessionMode.OBSERVE : PossessionMode.CONTROL;
        final Optional<PossessionStatus> current = this.client.current(playerId);
        if (current.isPresent()) {
            final String line = already(current.get());
            this.history.refused(playerId, mode, Optional.empty(), RefusalRule.PLAYER_ALREADY_POSSESSING.code(), line);
            return List.of(line);
        }
        if (arguments.isEmpty() || watch && arguments.size() == 1) {
            return List.of(this.choose(playerId, mode, caller.mayChangeWorld()));
        }
        return this.possess(playerId, arguments.getLast(), mode, caller.mayChangeWorld());
    }

    /**
     * Suggests the next word: the keywords and, for a player, the ids of the nearest actors.
     *
     * @param caller who is typing
     * @param arguments the words typed so far, the last one possibly partial
     * @return matching suggestions
     */
    public List<String> complete(final CommandCaller caller, final List<String> arguments) {
        final List<String> options = new ArrayList<>();
        if (arguments.size() == 1) {
            options.addAll(List.of("status", "release", "watch"));
        } else if (arguments.size() != 2 || !arguments.get(0).equalsIgnoreCase("watch")) {
            return List.of();
        }
        caller.position().ifPresent(position -> options.addAll(this.nearbyActorIds(position)));
        final String prefix = arguments.getLast().toLowerCase(Locale.ROOT);
        return options.stream().filter(option -> option.startsWith(prefix)).toList();
    }

    private List<String> status(final CommandCaller caller) {
        final PossessionOverview.CoreSide offered = this.overview.core();
        final List<String> lines = new ArrayList<>();
        lines.add("possession core_api=" + CoreContract.text(offered.found())
            + " player_possession=" + advertised(offered.possessionAdvertised())
            + " player_control=" + advertised(offered.controlAdvertised()));
        caller.playerId().flatMap(this.overview::of).map(PossessionOverview.Held::status).ifPresent(current -> lines.add(
            "possession current=" + current.id().value() + " " + describe(current)
                + " mode=" + PossessionOverview.word(current.mode())
                + " state=" + PossessionOverview.word(current.state())
        ));
        return lines;
    }

    private String choose(final UUID playerId, final PossessionMode mode, final boolean allowWorldActions) {
        final PossessionClient.Begun begun = this.client.choose(playerId, mode, allowWorldActions);
        final ApiResult<PossessionId> result = begun.result();
        if (result.value().isEmpty()) {
            this.history.refused(playerId, mode, Optional.empty(), result.code(), result.message());
            return refused("Possession", result);
        }
        return "Choosing possession " + result.value().get().value() + " ("
            + (mode == PossessionMode.OBSERVE ? "watching" : "controlling")
            + "): left-click an actor or mob within " + PossessionClient.CHOOSE_REACH_BLOCKS
            + " blocks; /possess release stops."
            + (begun.hudDeclined() ? " Core offers no health bar or vitals line yet." : "");
    }

    private List<String> possess(
        final UUID playerId,
        final String argument,
        final PossessionMode mode,
        final boolean allowWorldActions
    ) {
        final Optional<PossessTarget> named = PossessTarget.of(this.core.capabilities(), argument);
        if (named.isEmpty()) {
            return List.of("'" + argument + "' is not an actor or entity id.", USAGE);
        }
        final PossessTarget target = named.get();
        final PossessionClient.Begun begun = target.actor()
            ? this.client.begin(playerId, new ActorId(target.id()), mode, allowWorldActions)
            : this.client.beginEntity(playerId, target.id(), mode, allowWorldActions);
        final ApiResult<PossessionId> result = begun.result();
        if (result.value().isEmpty()) {
            this.history.refused(playerId, mode, Optional.of(target.id()), result.code(), result.message());
            return List.of(refused("Possession", result));
        }
        return List.of("Starting possession " + result.value().get().value() + " of "
            + (target.actor() ? "actor " : "entity ") + target.id() + " ("
            + (mode == PossessionMode.OBSERVE ? "watching" : "controlling") + ")"
            + (begun.hudDeclined() ? "; Core offers no health bar or vitals line yet." : "."));
    }

    private String release(final UUID playerId) {
        return this.client.release(playerId)
            .map(released -> released.result().value().isPresent()
                ? "Releasing possession " + released.possession().id().value() + "."
                : refused("Release", released.result()))
            .orElse("You are not possessing an actor.");
    }

    /**
     * {@code choosing} before a target is picked, {@code mob=<type> entity=<uuid>} for a vanilla
     * mob, or {@code actor=<id>}.
     */
    private static String describe(final PossessionStatus status) {
        if (status.state() == PossessionState.CHOOSING) {
            return "choosing";
        }
        return status.mob()
            .map(mob -> "mob=" + mob.type() + " entity=" + mob.entityId())
            .orElse("actor=" + status.actorId());
    }

    /**
     * The reply to a possess while the player already has a possession, in place of Core's
     * {@code player_already_possessing}, which reads as if someone else held the target.
     */
    private static String already(final PossessionStatus status) {
        if (status.state() == PossessionState.CHOOSING) {
            return "You are already choosing: left-click an actor or mob within " + PossessionClient.CHOOSE_REACH_BLOCKS
                + " blocks, or /possess release to stop.";
        }
        return "You are already " + (status.mode() == PossessionMode.OBSERVE ? "watching " : "controlling ")
            + status.mob().map(mob -> mob.type()).orElse("actor " + status.actorId())
            + ". /possess release returns you first.";
    }

    private static String refused(final String what, final ApiResult<?> result) {
        return what + " refused: " + result.code() + " (" + result.message() + ").";
    }

    private static String advertised(final boolean advertised) {
        return advertised ? "advertised" : "not_advertised";
    }

    /**
     * Ids of the registered actors nearest a position, by their last known positions: same world,
     * within {@link #SUGGESTION_RADIUS_BLOCKS}, nearest first. Reads at most
     * {@link #MAXIMUM_SCANNED_PAGES} registry pages, so on a large registry an actor beyond them
     * is not suggested; it can still be typed.
     */
    private List<String> nearbyActorIds(final WorldPosition origin) {
        record Candidate(ActorId actorId, double distanceSquared) {
        }
        final double radiusSquared = SUGGESTION_RADIUS_BLOCKS * SUGGESTION_RADIUS_BLOCKS;
        final List<Candidate> candidates = new ArrayList<>();
        final ActorScan scan = ActorScan.of(this.core.actors(), SCAN_PAGE_SIZE, MAXIMUM_SCANNED_PAGES);
        for (final ActorSummary summary : scan.actors()) {
            summary.lastPosition()
                .filter(position -> position.worldId().equals(origin.worldId()))
                .map(origin::distanceSquared)
                .filter(distanceSquared -> distanceSquared <= radiusSquared)
                .ifPresent(distanceSquared -> candidates.add(new Candidate(summary.actorId(), distanceSquared)));
        }
        return candidates.stream()
            .sorted(Comparator.comparingDouble(Candidate::distanceSquared))
            .limit(MAXIMUM_SUGGESTIONS)
            .map(candidate -> candidate.actorId().toString())
            .toList();
    }
}
