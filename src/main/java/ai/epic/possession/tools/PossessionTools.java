package ai.epic.possession.tools;

import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorSummary;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.possession.ActorScan;
import ai.epic.possession.CoreContract;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.PossessTarget;
import ai.epic.possession.PossessionClient;
import ai.epic.possession.PossessionHistory;
import ai.epic.possession.PossessionOverview;
import ai.epic.possession.RefusalCheck;
import ai.epic.possession.RefusalRule;
import ai.epic.possession.ServerView;
import ai.epic.possession.tools.ToolCatalog.Field;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.Function;

/**
 * What an AI assistant can do with this plugin: the reads {@code status}, {@code possessable} and
 * {@code explain} and the change {@code release}, as a {@link ToolCatalog} that {@link ToolSocket}
 * serves, with the commands that change something described beside them. The Paper entry class builds
 * it.
 *
 * <p>This class declares the operations and puts the answers of the reads together, with
 * {@link PossessionForms} for what they name. {@link PossessionOverview} answers what
 * {@code /possess status} answers, {@link RefusalCheck} judges the rules, {@link ActorScan} walks
 * Core's registry, and {@link PossessionHistory} holds what is over. An answer that had to leave
 * something out says so under {@code notes}.</p>
 *
 * <p>{@link ReleaseChange} plans and makes the one change. No operation starts, moves or chooses a
 * possession: controlling a body stays with a player who holds the command's permission. All run on
 * the server thread, which Core requires for live actors.</p>
 */
public final class PossessionTools {
    /** Actors per page of the registry walk; Core accepts at most 200. */
    static final int SCAN_PAGE_SIZE = 200;

    /** The registry walk reads at most this many pages, to hold up the server for a moment at most. */
    static final int MAXIMUM_SCANNED_PAGES = 5;

    private static final List<Field> PAGING = List.of(
        Field.integer("limit", "How many to list.", 1, 100, 25),
        Field.integer("offset", "How many to skip; nextOffset of the previous answer.", 0, 100_000, 0)
    );
    private static final String UNDO = " /possess release ends it and puts the player back as they were; what the actor"
        + " or mob did meanwhile stays.";
    private static final String WORLD = " With the permission " + PossessCommands.WORLD_PERMISSION
        + " the player can also break, place and use blocks through it.";
    private static final String PLAYERS_ONLY = " Only a player can run it, for themselves; the console is refused.";

    private final String version;
    private final EpicAiCoreApi core;
    private final PossessionOverview overview;
    private final PossessionHistory history;
    private final ServerView server;
    private final RefusalCheck check;
    private final PossessionForms forms;

    private PossessionTools(
        final String version,
        final EpicAiCoreApi core,
        final PossessionOverview overview,
        final PossessionHistory history,
        final ServerView server
    ) {
        this.version = version;
        this.core = core;
        this.overview = overview;
        this.history = history;
        this.server = server;
        this.check = new RefusalCheck(core, overview, server);
        this.forms = new PossessionForms(core, server, this.check);
    }

    /**
     * Builds the catalog.
     *
     * @param plugin the plugin's name as in {@code plugin.yml}
     * @param version the running version
     * @param core the API service Core registered
     * @param client releases a player, as for {@code /possess release}
     * @param overview who possesses what, as {@code /possess status} reports it
     * @param history start times and past refusals
     * @param server what only Paper knows
     * @return the operations and the commands they leave to a person
     */
    public static ToolCatalog catalog(
        final String plugin,
        final String version,
        final EpicAiCoreApi core,
        final PossessionClient client,
        final PossessionOverview overview,
        final PossessionHistory history,
        final ServerView server
    ) {
        final PossessionTools tools = new PossessionTools(version, core, overview, history, server);
        return ToolCatalog.of(plugin, version, "Which player possesses or watches which EpicAI actor or mob, which actors"
                + " can be possessed, and what refuses it.")
            .read("status", "Possession status",
                "The Core API found and required, what Core advertises, and each possession: player, mode (observe is"
                    + " watching), state, actor or mob, the plugin that started it and since when. A possession in state"
                    + " ending waits until its player is confirmed back. Holds player names.",
                ToolCatalog.Lane.SERVER, PAGING, tools::status)
            .read("possessable", "Possessable actors",
                "Registered actors that no known rule keeps from being watched, with id, name, kind, owner and world, and"
                    + " whether they can be controlled too. Counts the others by the rule that stops them, and says how"
                    + " near a player has to be. The player's own rules are not judged here: use explain. Holds names of"
                    + " actors.",
                ToolCatalog.Lane.SERVER, PAGING, tools::possessable)
            .read("explain", "Why a possession is refused",
                "Judges, without starting anything, whether a player could watch or control a target now: every rule with"
                    + " the value seen and what would satisfy it. refusedBy is the first broken rule, or null when none"
                    + " is known to be broken; a rule under unknown can still refuse. pastRefusals lists what this player"
                    + " was told earlier. Holds player names and how far the player is from the target.",
                ToolCatalog.Lane.SERVER, List.of(
                    Field.text("player", "A player's name or UUID."),
                    Field.optionalText("target", "An actor's id or an entity's UUID, as for /possess <id>. Left out:"
                        + " choosing by left-click, as with /possess alone.")
                ), tools::explain)
            .change("release", "Release a player",
                "Returns a player from what they possess or watch, or from choosing, as /possess release does when they"
                    + " run it. Core puts them back where they stood, with what they had. Afterwards the state is ended,"
                    + " normally at once. The state ending means that Core has not confirmed the player back yet; status"
                    + " lists the possession until it has. Only the player can start another one. The plan is permanent"
                    + " for a mob that the server may remove once no player is near it. Holds player names.",
                List.of(Field.text("player", "The name or UUID of a player who possesses, watches or chooses now. status"
                    + " lists them.")),
                new ReleaseChange(client, overview, history, server, tools.check, tools.forms))
            .command("/possess", "Makes the player a hidden, flying ghost. Their next left-click on an actor or mob"
                + " within " + PossessionClient.CHOOSE_REACH_BLOCKS + " blocks takes control of it."
                + WORLD + UNDO + PLAYERS_ONLY)
            .command("/possess watch", "As /possess, but the left-click only starts watching through the eyes of the"
                + " actor or mob." + UNDO + PLAYERS_ONLY)
            .command("/possess <id>", "Takes control of the actor or entity with this id at once."
                + WORLD + UNDO + PLAYERS_ONLY)
            .command("/possess watch <id>", "Watches through the eyes of the actor or entity with this id at once."
                + UNDO + PLAYERS_ONLY)
            .command("/possess release", "Ends the player's own possession, or their choosing, and puts them back as they"
                + " were. Possessing again starts anew." + PLAYERS_ONLY)
            .build();
    }

    private Map<String, Object> status(final ToolCatalog.Input input) {
        final PossessionOverview.CoreSide offered = this.overview.core();
        final List<UUID> online = this.server.players().stream()
            .sorted(Comparator.comparing(ServerView.OnlinePlayer::name)).map(ServerView.OnlinePlayer::id).toList();
        final List<PossessionOverview.Held> possessions = this.overview.all(online);
        final Map<String, Object> answer = ToolJson.object(
            "version", this.version,
            "core", ToolJson.object(
                "apiFound", CoreContract.text(offered.found()),
                "apiRequired", CoreContract.text(offered.required()),
                "playerPossessionAdvertised", offered.possessionAdvertised(),
                "playerControlAdvertised", offered.controlAdvertised()
            )
        );
        page(answer, "possessions", possessions, input, held -> {
            final Map<String, Object> row = this.forms.possession(held.status());
            row.put("since", held.since().map(Instant::toString).orElse(null));
            return row;
        });
        final List<String> notes = new ArrayList<>();
        if (possessions.stream().anyMatch(held -> held.since().isEmpty())) {
            notes.add("since is null where Core reported no start to this plugin: the possession is still starting, or"
                + " began before this plugin did.");
        }
        answer.put("notes", this.withDeafness(notes));
        return answer;
    }

    private Map<String, Object> possessable(final ToolCatalog.Input input) throws ToolFailure {
        final ActorScan scan = ActorScan.of(this.core.actors(), SCAN_PAGE_SIZE, MAXIMUM_SCANNED_PAGES);
        if (scan.failure().isPresent()) {
            throw new ToolFailure(ToolFailure.Code.NOT_READY, "Core cannot list its actors now: " + scan.failure().get()
                + ". Ask again once the server has finished starting.");
        }
        final List<ActorSummary> watchable = new ArrayList<>();
        final Map<String, Integer> stopped = new TreeMap<>();
        for (final ActorSummary actor : scan.actors()) {
            RefusalCheck.refusedBy(this.check.actor(actor.actorId(), PossessionMode.OBSERVE), PossessionMode.OBSERVE)
                .ifPresentOrElse(rule -> stopped.merge(rule.code(), 1, Integer::sum), () -> watchable.add(actor));
        }
        final Map<String, Object> answer = ToolJson.object("registered", scan.actors().size());
        page(answer, "actors", watchable, input, this::watchable);
        answer.put("notPossessable", stopped);
        answer.put("distance", distance());
        final List<String> notes = new ArrayList<>();
        if (!scan.complete()) {
            notes.add("Core has more actors. Only the first " + scan.actors().size()
                + " by id were judged, so registered, total and notPossessable are too low.");
        }
        notes.add("Where authority is unknown, Core refuses with not_authorized unless possession.plugins in its"
            + " config.yml names " + CoreContract.PLUGIN_KEY.value() + ". Core does not publish that setting.");
        notes.add("Vanilla mobs can be possessed too, by left-click or by entity id. They are not listed; use explain"
            + " for one.");
        answer.put("notes", notes);
        return answer;
    }

    /** One row of {@code possessable}. The rules for control are judged here, for the rows of one page only. */
    private Map<String, Object> watchable(final ActorSummary actor) {
        final List<RefusalCheck.Finding> findings = this.check.actor(actor.actorId(), PossessionMode.CONTROL);
        final Optional<RefusalRule> control = RefusalCheck.refusedBy(findings, PossessionMode.CONTROL);
        final Map<String, Object> row = this.forms.actor(actor.actorId(), actor.kind().value(),
            actor.ownerKey().toString(), actor.lastPosition().map(WorldPosition::worldKey));
        row.put("authority", RefusalCheck.with(findings, RefusalCheck.Result.UNKNOWN, PossessionMode.OBSERVE)
            .contains(RefusalRule.ACTOR_NOT_AUTHORIZED) ? "unknown" : "granted");
        row.put("watch", true);
        row.put("control", control.isEmpty());
        control.ifPresent(rule -> row.put("controlRefusedBy", rule.code()));
        return row;
    }

    /** How near a player has to be. No refusal names it: Core ignores a click that reaches nothing. */
    private static Map<String, Object> distance() {
        return ToolJson.object(
            "byId", "No limit, but the target must be loaded.",
            "leftClickBlocks", PossessionClient.CHOOSE_REACH_BLOCKS,
            "leftClick", "Measured from the player's eyes, and stopped by a solid block. A click that reaches nothing is"
                + " ignored without a word, not refused."
        );
    }

    private Map<String, Object> explain(final ToolCatalog.Input input) throws ToolFailure {
        final String asked = input.text("player");
        final Optional<ServerView.OnlinePlayer> online = this.server.player(asked);
        final Optional<UUID> written = uuid(asked);
        final Optional<UUID> playerId = online.map(ServerView.OnlinePlayer::id)
            .or(() -> written).or(() -> this.server.cachedPlayer(asked));
        final Optional<PossessTarget> target = this.named(input.text("target"));

        final List<RefusalCheck.Finding> findings = new ArrayList<>(this.check.player(online));
        findings.addAll(target
            .map(named -> named.actor() ? this.check.actor(new ActorId(named.id()), PossessionMode.CONTROL)
                : this.check.entity(named.id()))
            .orElseGet(this.check::leftClick));
        final String suffix = target.map(named -> " " + named.id()).orElse("");
        final Map<String, Object> distance = distance();
        distance.put("seen", this.check.reach(online, target));
        final Map<String, Object> answer = ToolJson.object(
            "player", this.forms.player(playerId, written.isPresent() ? null : asked),
            "target", target.map(this::target).orElse(null),
            "watch", outlook("/possess watch" + suffix, findings, PossessionMode.OBSERVE),
            "control", outlook("/possess" + suffix, findings, PossessionMode.CONTROL),
            "rules", findings.stream().map(PossessionTools::rule).toList(),
            "distance", distance,
            "pastRefusals", this.pastRefusals(playerId)
        );
        final List<String> notes = new ArrayList<>();
        if (target.isEmpty()) {
            notes.add("Whatever the player clicks has rules of its own. Give its id as target to see them.");
        } else if (!target.get().actor() && this.server.entity(target.get().id()).isEmpty()) {
            notes.add("Whether an entity that is not loaded is an actor's body is not looked up, since asking Core could"
                + " keep other plugins from hearing that the body is gone. If it is one, give the actor's id as target.");
        }
        if (playerId.isEmpty()) {
            notes.add("This server does not know a player with this name, so past refusals cannot be looked up.");
        }
        answer.put("notes", this.withDeafness(notes));
        return answer;
    }

    /** What the caller gave as target, or empty when it gave none. */
    private Optional<PossessTarget> named(final String target) throws ToolFailure {
        if (target == null) {
            return Optional.empty();
        }
        final Optional<PossessTarget> named = PossessTarget.of(this.core.capabilities(), target);
        if (named.isEmpty()) {
            throw new ToolFailure(ToolFailure.Code.INVALID_INPUT,
                "target must be the id of an actor or entity, which is a UUID; possessable lists actors");
        }
        return named;
    }

    /** What would happen to one command, judged by every rule that stops its mode. */
    private static Map<String, Object> outlook(
        final String command,
        final List<RefusalCheck.Finding> findings,
        final PossessionMode mode
    ) {
        return ToolJson.object(
            "command", command,
            "refusedBy", RefusalCheck.refusedBy(findings, mode).map(RefusalRule::code).orElse(null),
            "unknown", RefusalCheck.with(findings, RefusalCheck.Result.UNKNOWN, mode).stream()
                .map(RefusalRule::code).toList()
        );
    }

    private static Map<String, Object> rule(final RefusalCheck.Finding finding) {
        return ToolJson.object(
            "rule", finding.rule().code(),
            "stops", finding.rule().stops(PossessionMode.OBSERVE) ? List.of("watch", "control") : List.of("control"),
            "result", PossessionOverview.word(finding.result()),
            "seen", finding.seen(),
            "satisfiedBy", finding.rule().satisfiedBy()
        );
    }

    private Map<String, Object> pastRefusals(final Optional<UUID> playerId) {
        return ToolJson.object(
            "what", "From the past, newest first, not judged again: a rule can read differently now. Kept in memory since"
                + " the plugin started, at most " + PossessionHistory.MAXIMUM_REFUSALS + " for all players together.",
            "since", this.history.since().toString(),
            "refusals", playerId.map(this.history::refusals).orElse(List.of()).stream().map(refusal -> ToolJson.object(
                "at", refusal.at().toString(),
                "step", PossessionOverview.word(refusal.step()),
                "asked", refusal.mode() == PossessionMode.OBSERVE ? "watch" : "control",
                "target", refusal.target().map(UUID::toString).orElse(null),
                "code", refusal.code(),
                "message", refusal.message().orElse(null)
            )).toList()
        );
    }

    /** What the target of {@code explain} is, as far as it can be seen. */
    private Map<String, Object> target(final PossessTarget named) {
        if (named.actor()) {
            return this.forms.actor(new ActorId(named.id()));
        }
        final Map<String, Object> entity = ToolJson.object(
            "entity", named.id().toString(),
            "type", this.server.entity(named.id()).map(ServerView.LoadedEntity::type).orElse(null)
        );
        this.check.bodyOf(named.id()).ifPresent(actorId -> entity.put("bodyOf", this.forms.actor(actorId)));
        return entity;
    }

    /** Adds what is missing when Core refused the event subscription. */
    private List<String> withDeafness(final List<String> notes) {
        if (!this.history.hearsCore()) {
            notes.add("Core refused this plugin's event subscription at startup, so start times, refused left-clicks,"
                + " possessions that failed to start and players who are not confirmed back yet are missing. The server"
                + " log has the reason.");
        }
        return notes;
    }

    private static Optional<UUID> uuid(final String text) {
        try {
            return Optional.of(UUID.fromString(text));
        } catch (final IllegalArgumentException name) {
            return Optional.empty();
        }
    }

    private static <T> void page(
        final Map<String, Object> answer,
        final String name,
        final List<T> all,
        final ToolCatalog.Input input,
        final Function<T, Map<String, Object>> row
    ) {
        final int from = Math.min(all.size(), input.integer("offset"));
        final int to = Math.min(all.size(), from + input.integer("limit"));
        answer.put("total", all.size());
        answer.put(name, all.subList(from, to).stream().map(row).toList());
        if (to < all.size()) {
            answer.put("nextOffset", to);
        }
    }
}
