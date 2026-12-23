package ai.epic.possession.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorLifecycleState;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import ai.epic.possession.CommandCaller;
import ai.epic.possession.CoreContract;
import ai.epic.possession.FakeCore;
import ai.epic.possession.FakePossession;
import ai.epic.possession.FakeServerView;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.PossessionClient;
import ai.epic.possession.PossessionHistory;
import ai.epic.possession.PossessionOverview;
import ai.epic.possession.ServerView;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Proves the catalog of {@link PossessionTools} and its reads against a stand-in for Core: what is
 * offered with each access, what each read answers and refuses, that {@code status} says what
 * {@code /possess status} says, and that no read begins or ends a possession or keeps the loss of a
 * body from being announced. {@link ReleaseChangeTest} proves the one change. Answers are written and
 * read as JSON first, so the assertions see what a client sees.
 */
final class PossessionToolsTest {
    private static final Instant NOON = Instant.parse("2026-12-22T12:00:00Z");

    private final FakeCore core = new FakeCore();
    private final FakeServerView server = new FakeServerView();
    private final PossessionClient client = new PossessionClient(this.core.possession);
    private final PossessionHistory history = new PossessionHistory(this.core.possession, InstantSource.fixed(NOON));
    private final PossessionOverview overview = new PossessionOverview(this.core.api(), this.client, this.history);
    private final PossessCommands commands = new PossessCommands(this.core.api(), this.client, this.overview, this.history);
    private final ToolCatalog catalog = PossessionTools.catalog(
        "EpicAI-Possession", "1.2.3", this.core.api(), this.client, this.overview, this.history, this.server
    );

    private Object ask(final String operation, final Map<String, Object> input) throws Exception {
        final ToolCatalog.Call call = this.catalog.prepare(operation, input, ToolAccess.READ);
        assertEquals(ToolCatalog.Lane.SERVER, call.lane());
        final String wire = ToolJson.write(call.read());
        assertTrue(wire.length() < ToolMcp.MAX_READ, operation + " answers " + wire.length() + " characters");
        return ToolJson.read(wire);
    }

    /** Follows names and list positions into an answer. */
    private static Object at(final Object answer, final Object... path) {
        Object value = answer;
        for (final Object step : path) {
            if (step instanceof Integer index) {
                value = ((List<?>) value).get(index);
            } else {
                assertTrue(((Map<?, ?>) value).containsKey(step), step + " in " + value);
                value = ((Map<?, ?>) value).get(step);
            }
        }
        return value;
    }

    /** One field of every row of a list. */
    private static List<Object> each(final Object rows, final String field) {
        return ((List<?>) rows).stream().map(row -> at(row, field)).toList();
    }

    private static Object rule(final Object explained, final String code) {
        return ((List<?>) at(explained, "rules")).stream().filter(rule -> at(rule, "rule").equals(code)).findFirst().orElseThrow();
    }

    private static boolean notes(final Object answer, final String part) {
        return ((List<?>) at(answer, "notes")).stream().anyMatch(note -> note.toString().contains(part));
    }

    private void hear(final PossessionStatus status, final String code, final Instant when) {
        this.history.onCoreEvent(FakePossession.event(status.id(), code, when));
    }

    @Test
    void readAccessOffersThreeReadsAndFullAccessTheReleaseToo() {
        final Object looking = ToolJson.read(ToolJson.write(this.catalog.describe(ToolAccess.READ)));
        assertEquals(List.of("status", "possessable", "explain"), each(at(looking, "operations"), "name"));
        assertEquals(List.of("read", "read", "read"), each(at(looking, "operations"), "effect"));
        assertTrue(at(looking, "accessNote").toString().contains("ai-tools.access: full"));
        final ToolFailure forbidden = assertThrows(ToolFailure.class,
            () -> this.catalog.prepare("release", Map.of("player", "Ann"), ToolAccess.READ));
        assertEquals(ToolFailure.Code.FORBIDDEN, forbidden.code());

        final Object changing = ToolJson.read(ToolJson.write(this.catalog.describe(ToolAccess.FULL)));
        assertEquals(List.of("status", "possessable", "explain", "release"), each(at(changing, "operations"), "name"));
        assertEquals(List.of("read", "read", "read", "change"), each(at(changing, "operations"), "effect"));
        assertEquals(List.of("player"), at(changing, "operations", 3, "input", "required"));
        assertEquals(at(looking, "commands"), at(changing, "commands"));
    }

    @Test
    void describesTheCommandsThatChangeSomething() {
        final Object described = ToolJson.read(ToolJson.write(this.catalog.describe(ToolAccess.READ)));
        assertEquals("EpicAI-Possession", at(described, "plugin"));
        assertEquals("1.2.3", at(described, "version"));
        assertEquals(List.of("/possess", "/possess watch", "/possess <id>", "/possess watch <id>", "/possess release"),
            each(at(described, "commands"), "usage"));
        assertTrue(each(at(described, "commands"), "effect").stream()
            .allMatch(effect -> effect.toString().contains("Only a player can run it")));
    }

    @Test
    void statusSaysWhatThePossessCommandSays() throws Exception {
        this.core.advertise(ActorCapability.PLAYER_POSSESSION);
        final ServerView.OnlinePlayer watcher = this.server.join("Ann");
        final ServerView.OnlinePlayer fish = this.server.join("Bob");
        final ServerView.OnlinePlayer chooser = this.server.join("Cid");
        this.core.possession.possessing(watcher.id(), this.core.actor("Ada").id, CoreContract.PLUGIN_KEY,
            PossessionMode.OBSERVE, PossessionState.ACTIVE);
        this.core.possession.possessingMob(fish.id(), UUID.randomUUID(), "minecraft:cod", PossessionMode.CONTROL);
        this.core.possession.possessing(chooser.id(), new ActorId(new UUID(0L, 0L)), CoreContract.PLUGIN_KEY,
            PossessionMode.CONTROL, PossessionState.CHOOSING);

        final Object answer = this.ask("status", Map.of());
        final List<ServerView.OnlinePlayer> players = List.of(watcher, fish, chooser);
        assertEquals((long) players.size(), at(answer, "total"));
        for (int index = 0; index < players.size(); index++) {
            final List<String> printed = this.commands.execute(
                CommandCaller.player(players.get(index).id(), FakeCore.at(FakeCore.OVERWORLD, 0.0, 0.0), false), List.of("status")
            );
            assertEquals("possession core_api=" + at(answer, "core", "apiFound")
                + " player_possession=" + advertised(at(answer, "core", "playerPossessionAdvertised"))
                + " player_control=" + advertised(at(answer, "core", "playerControlAdvertised")), printed.getFirst());
            final Map<?, ?> row = (Map<?, ?>) at(answer, "possessions", index);
            assertEquals(players.get(index).name(), at(row, "player", "name"));
            assertEquals("possession current=" + row.get("id") + " " + target(row) + " mode=" + row.get("mode")
                + " state=" + row.get("state"), printed.get(1));
        }
    }

    private static String advertised(final Object value) {
        return Boolean.TRUE.equals(value) ? "advertised" : "not_advertised";
    }

    private static String target(final Map<?, ?> row) {
        if (row.containsKey("mob")) {
            return "mob=" + row.get("mob") + " entity=" + row.get("entity");
        }
        return row.containsKey("actor") ? "actor=" + row.get("actor") : "choosing";
    }

    @Test
    void statusNamesTheActorTheStarterAndTheTime() throws Exception {
        this.history.subscribed();
        final PossessionStatus status = this.core.possession.possessing(this.server.join("Ann").id(), this.core.actor("Ada").id,
            new PluginKey("epicai-core"), PossessionMode.CONTROL, PossessionState.ACTIVE);
        this.hear(status, "possession_started", NOON.plusSeconds(30));
        final Object answer = this.ask("status", Map.of());
        assertEquals("1.2.3", at(answer, "version"));
        assertEquals("3.0", at(answer, "core", "apiRequired"));
        final Object row = at(answer, "possessions", 0);
        assertEquals(status.playerId().toString(), at(row, "player", "id"));
        assertEquals("Ada", at(row, "actorName"));
        assertEquals("epicai-core", at(row, "startedBy"));
        assertEquals("2026-12-22T12:00:30Z", at(row, "since"));
        assertEquals(List.of(), at(answer, "notes"));
    }

    @Test
    void statusSaysWhichTimesItCannotKnow() throws Exception {
        this.core.possession.possessing(this.server.join("Ann").id(), this.core.actor("Ada").id, CoreContract.PLUGIN_KEY,
            PossessionMode.CONTROL, PossessionState.ACTIVE);
        final Object answer = this.ask("status", Map.of());
        assertNull(at(answer, "possessions", 0, "since"));
        assertTrue(notes(answer, "since is null where"));
        assertTrue(notes(answer, "refused this plugin's event subscription"));
    }

    @Test
    void statusKeepsAPlayerWhoIsNotBackYet() throws Exception {
        final ServerView.OnlinePlayer player = this.server.join("Ann");
        final PossessionStatus status = this.core.possession.possessing(player.id(), this.core.actor("Ada").id,
            CoreContract.PLUGIN_KEY, PossessionMode.CONTROL, PossessionState.ACTIVE);
        this.hear(status, "possession_started", NOON);
        this.server.leave(player);
        this.core.possession.returnPending(status);
        final Object row = at(this.ask("status", Map.of()), "possessions", 0);
        assertNull(at(row, "player", "name"));
        assertEquals(player.id().toString(), at(row, "player", "id"));
        assertEquals("ending", at(row, "state"));
        assertEquals("return_pending_destination_unavailable", at(row, "detail"));
    }

    @Test
    void statusIsPagedByPlayerName() throws Exception {
        for (final String name : List.of("Cid", "Ann", "Bob")) {
            this.core.possession.possessingMob(this.server.join(name).id(), UUID.randomUUID(), "minecraft:cod", PossessionMode.CONTROL);
        }
        final Object first = this.ask("status", Map.of("limit", 2L));
        assertEquals(List.of("Ann", "Bob"), each(each(at(first, "possessions"), "player"), "name"));
        assertEquals(3L, at(first, "total"));
        assertEquals(2L, at(first, "nextOffset"));
        final Map<?, ?> second = (Map<?, ?>) this.ask("status", Map.of("limit", 2L, "offset", 2L));
        assertEquals(List.of("Cid"), each(each(at(second, "possessions"), "player"), "name"));
        assertFalse(second.containsKey("nextOffset"));
    }

    @Test
    void possessableListsWhatCanBeWatchedAndCountsWhatStopsTheRest() throws Exception {
        final FakeCore.Actor free = this.core.actor("Free");
        final FakeCore.Actor held = this.core.actor("Held");
        held.state = ActorLifecycleState.HELD;
        this.core.actor("Blocked").possessable = false;
        this.core.actor("Away").loaded = false;
        this.core.actor("Gone").loaded = false;
        final Object answer = this.ask("possessable", Map.of());
        assertEquals(5L, at(answer, "registered"));
        assertEquals(2L, at(answer, "total"));
        assertEquals(Map.of("possession_blocked", 1L, "actor_not_physical", 2L), at(answer, "notPossessable"));
        final Map<?, ?> first = (Map<?, ?>) at(answer, "actors", 0);
        assertEquals(ToolJson.object("actor", free.id.toString(), "name", "Free", "kind", "epicai-core:mannequin",
            "owner", "test:" + free.id, "world", "minecraft:test", "authority", "unknown", "watch", true, "control", true),
            first);
        assertEquals(false, at(answer, "actors", 1, "control"));
        assertEquals("actor_held", at(answer, "actors", 1, "controlRefusedBy"));
        assertEquals(32L, at(answer, "distance", "leftClickBlocks"));
        assertTrue(notes(answer, "possession.plugins"));
        assertFalse(notes(answer, "Core has more actors"));
    }

    @Test
    void possessableSaysWhereThisPluginMayActAndJudgesControlForOnePageOnly() throws Exception {
        this.core.actor("Lent").delegates = Set.of("epicai-possession");
        for (int index = 0; index < 20; index++) {
            this.core.actor("Ada");
        }
        final Object answer = this.ask("possessable", Map.of("limit", 2L));
        assertEquals(List.of("granted", "unknown"), each(at(answer, "actors"), "authority"));
        assertEquals(21L, at(answer, "total"));
        assertEquals(2, this.core.activitiesRead());
    }

    @Test
    void possessableIsPagedAndAFullPageFitsTheRelay() throws Exception {
        for (int index = 0; index < 101; index++) {
            this.core.actor("A villager with quite a long name, number " + index);
        }
        final Object first = this.ask("possessable", Map.of("limit", 100L));
        assertEquals(100, ((List<?>) at(first, "actors")).size());
        assertEquals(100L, at(first, "nextOffset"));
        final Map<?, ?> last = (Map<?, ?>) this.ask("possessable", Map.of("limit", 100L, "offset", 100L));
        assertEquals(List.of("A villager with quite a long name, number 100"), each(at(last, "actors"), "name"));
        assertFalse(last.containsKey("nextOffset"));
    }

    @Test
    void possessableSaysWhenItDidNotJudgeEveryActor() throws Exception {
        final int judged = PossessionTools.SCAN_PAGE_SIZE * PossessionTools.MAXIMUM_SCANNED_PAGES;
        for (int index = 0; index <= judged; index++) {
            this.core.actor("Ada");
        }
        final Object answer = this.ask("possessable", Map.of("limit", 1L));
        assertEquals((long) judged, at(answer, "total"));
        assertTrue(notes(answer, "Core has more actors. Only the first " + judged));
    }

    @Test
    void possessableIsNotReadyWhileCoreRestoresItsActors() {
        this.core.actor("Ada");
        this.core.initializing = true;
        final ToolFailure failure = assertThrows(ToolFailure.class, () -> this.ask("possessable", Map.of()));
        assertEquals(ToolFailure.Code.NOT_READY, failure.code());
        assertTrue(failure.getMessage().contains("registry_initializing"));
    }

    @Test
    void explainNamesTheRuleTheValueAndTheWayOut() throws Exception {
        this.server.join("Ann");
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.sleeping = true;
        final Object answer = this.ask("explain", Map.of("player", "ann", "target", actor.id.toString()));
        assertEquals("Ann", at(answer, "player", "name"));
        assertEquals("Ada", at(answer, "target", "name"));
        assertEquals("/possess watch " + actor.id, at(answer, "watch", "command"));
        assertNull(at(answer, "watch", "refusedBy"));
        assertEquals("/possess " + actor.id, at(answer, "control", "command"));
        assertEquals("actor_sleeping", at(answer, "control", "refusedBy"));
        assertEquals(List.of("possession_store_unavailable", "player_return_pending", "not_authorized"),
            at(answer, "watch", "unknown"));
        assertEquals(ToolJson.object("rule", "actor_sleeping", "stops", List.of("control"), "result", "broken",
            "seen", "asleep", "satisfiedBy", "The actor wakes up."), rule(answer, "actor_sleeping"));
        assertEquals(List.of("watch", "control"), at(rule(answer, "player_dead"), "stops"));
    }

    @Test
    void explainMeasuresTheWayForALeftClick() throws Exception {
        this.server.join("Ann");
        final UUID cow = UUID.randomUUID();
        this.server.load(cow, new ServerView.LoadedEntity(
            "minecraft:cow", true, false, FakeCore.at(FakeCore.OVERWORLD, 48.0, 0.0)
        ));
        final Object answer = this.ask("explain", Map.of("player", "Ann", "target", cow.toString()));
        assertEquals(32L, at(answer, "distance", "leftClickBlocks"));
        assertEquals("48.0 blocks from the player's eyes to the target's feet", at(answer, "distance", "seen"));
        assertNull(at(answer, "control", "refusedBy"));
        assertEquals("not measured: no target was given", at(this.ask("explain", Map.of("player", "Ann")), "distance", "seen"));
    }

    @Test
    void explainWithoutATargetIsAboutChoosingByLeftClick() throws Exception {
        this.server.join("Ann", true, true);
        final Object answer = this.ask("explain", Map.of("player", "Ann"));
        assertNull(at(answer, "target"));
        assertEquals("/possess watch", at(answer, "watch", "command"));
        assertEquals("player_dead", at(answer, "watch", "refusedBy"));
        assertEquals("unknown", at(rule(answer, "not_authorized"), "result"));
        assertTrue(notes(answer, "Give its id as target"));
    }

    @Test
    void explainTellsAnActorsBodyFromAMob() throws Exception {
        this.server.join("Ann");
        final FakeCore.Actor actor = this.core.actor("Ada");
        this.server.load(actor.body, "minecraft:mannequin", false);
        final Object body = this.ask("explain", Map.of("player", "Ann", "target", actor.body.toString()));
        assertEquals("minecraft:mannequin", at(body, "target", "type"));
        assertEquals(actor.id.toString(), at(body, "target", "bodyOf", "actor"));
        assertEquals("met", at(rule(body, "possession_blocked"), "result"));

        final UUID cow = UUID.randomUUID();
        this.server.load(cow, new ServerView.LoadedEntity("minecraft:cow", true, true, FakeServerView.ORIGIN));
        final Object mob = this.ask("explain", Map.of("player", "Ann", "target", cow.toString()));
        assertEquals("mob_ridden", at(mob, "watch", "refusedBy"));
        assertFalse(((Map<?, ?>) at(mob, "target")).containsKey("bodyOf"));

        final Object nothing = this.ask("explain", Map.of("player", "Ann", "target", UUID.randomUUID().toString()));
        assertEquals("entity_not_found", at(nothing, "control", "refusedBy"));
        assertNull(at(nothing, "target", "type"));
    }

    @Test
    void explainSaysThatItDoesNotLookUpWhoseBodyAnUnloadedEntityIs() throws Exception {
        this.server.join("Ann");
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.loaded = false;
        final Object unloaded = this.ask("explain", Map.of("player", "Ann", "target", actor.body.toString()));
        assertEquals("entity_not_found", at(unloaded, "control", "refusedBy"));
        assertFalse(((Map<?, ?>) at(unloaded, "target")).containsKey("bodyOf"));
        assertTrue(notes(unloaded, "give the actor's id as target"));
        assertFalse(notes(this.ask("explain", Map.of("player", "Ann", "target", actor.id.toString())), "give the actor's id"));
    }

    @Test
    void explainAnswersForAPlayerWhoIsNotOnline() throws Exception {
        final ServerView.OnlinePlayer player = this.server.join("Ann");
        this.server.leave(player);
        final Object byName = this.ask("explain", Map.of("player", "Ann"));
        assertEquals("player_offline", at(byName, "control", "refusedBy"));
        assertEquals(player.id().toString(), at(byName, "player", "id"));
        assertEquals("not_checked", at(rule(byName, "player_dead"), "result"));
        final Object byId = this.ask("explain", Map.of("player", player.id().toString()));
        assertNull(at(byId, "player", "name"));
        assertEquals(player.id().toString(), at(byId, "player", "id"));
        final Object stranger = this.ask("explain", Map.of("player", "Nobody"));
        assertNull(at(stranger, "player", "id"));
        assertTrue(notes(stranger, "does not know a player with this name"));
    }

    @Test
    void explainRefusesInputItCannotUse() {
        final ToolFailure target = assertThrows(ToolFailure.class,
            () -> this.ask("explain", Map.of("player", "Ann", "target", "bob")));
        assertEquals(ToolFailure.Code.INVALID_INPUT, target.code());
        assertTrue(target.getMessage().contains("UUID"));
        final ToolFailure player = assertThrows(ToolFailure.class, () -> this.ask("explain", Map.of()));
        assertEquals(ToolFailure.Code.INVALID_INPUT, player.code());
    }

    @Test
    void explainKeepsWhatThePlayerWasToldEarlierApart() throws Exception {
        final ServerView.OnlinePlayer player = this.server.join("Ann");
        final FakeCore.Actor actor = this.core.actor("Ada");
        this.core.possession.beginResults.add(FakePossession.refusal(ApiOutcome.CONFLICT, "actor_prediction_active"));
        this.commands.execute(CommandCaller.player(player.id(), FakeCore.at(FakeCore.OVERWORLD, 0.0, 0.0), false),
            List.of(actor.id.toString()));
        final PossessionStatus choosing = this.core.possession.possessing(player.id(), new ActorId(new UUID(0L, 0L)),
            CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.CHOOSING);
        this.hear(choosing, "possession_choice_refused_mob_ridden", NOON.plusSeconds(5));

        final Object past = at(this.ask("explain", Map.of("player", "Ann")), "pastRefusals");
        assertTrue(at(past, "what").toString().startsWith("From the past"));
        assertEquals("2026-12-22T12:00:00Z", at(past, "since"));
        assertEquals(List.of(
            ToolJson.object("at", "2026-12-22T12:00:05Z", "step", "click", "asked", "watch", "target", null,
                "code", "mob_ridden", "message", null),
            ToolJson.object("at", "2026-12-22T12:00:00Z", "step", "command", "asked", "control", "target", actor.id.toString(),
                "code", "actor_prediction_active", "message", "scripted refusal")
        ), at(past, "refusals"));
        this.server.join("Bob");
        assertEquals(List.of(), at(this.ask("explain", Map.of("player", "Bob")), "pastRefusals", "refusals"));
    }

    @Test
    void noReadBeginsOrEndsAPossessionOrHidesALostBody() throws Exception {
        this.server.join("Ann");
        final FakeCore.Actor lost = this.core.actor("Lost");
        lost.loaded = false;
        final FakeCore.Actor possessed = this.core.actor("Possessed");
        possessed.loaded = false;
        this.core.possession.possessing(this.server.join("Bob").id(), possessed.id, CoreContract.PLUGIN_KEY,
            PossessionMode.OBSERVE, PossessionState.ACTIVE);
        this.ask("status", Map.of());
        assertEquals(List.of(possessed.id), this.core.announcedUnbound);
        this.ask("explain", Map.of("player", "Ann", "target", lost.body.toString()));
        assertEquals(List.of(possessed.id), this.core.announcedUnbound);
        this.ask("explain", Map.of("player", "Ann", "target", lost.id.toString()));
        assertEquals(List.of(possessed.id, lost.id), this.core.announcedUnbound);
        this.ask("possessable", Map.of());
        this.ask("explain", Map.of("player", "Ann"));
        assertTrue(this.core.possession.untouched());
        assertEquals(Set.of(possessed.id, lost.id), Set.copyOf(this.core.announcedUnbound));
    }

    @Test
    void theLongestExplanationFitsTheRelay() throws Exception {
        final ServerView.OnlinePlayer player = this.server.join("Ann");
        final FakeCore.Actor actor = this.core.actor("Ada");
        this.server.load(actor.body, "minecraft:mannequin", false);
        for (int index = 0; index < PossessionHistory.MAXIMUM_REFUSALS; index++) {
            this.core.possession.beginResults.add(FakePossession.refusal(ApiOutcome.CONFLICT, "actor_prediction_active"));
            this.commands.execute(CommandCaller.player(player.id(), FakeCore.at(FakeCore.OVERWORLD, 0.0, 0.0), false),
                List.of(actor.id.toString()));
        }
        final Object answer = this.ask("explain", Map.of("player", "Ann", "target", actor.body.toString()));
        assertEquals(PossessionHistory.MAXIMUM_REFUSALS, ((List<?>) at(answer, "pastRefusals", "refusals")).size());
        assertEquals(Optional.empty(), ((List<?>) at(answer, "rules")).stream()
            .filter(rule -> at(rule, "satisfiedBy").toString().isBlank()).findFirst());
    }
}
