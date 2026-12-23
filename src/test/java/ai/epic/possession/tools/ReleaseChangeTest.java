package ai.epic.possession.tools;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.possession.PossessionEndReason;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import ai.epic.possession.CommandCaller;
import ai.epic.possession.CoreContract;
import ai.epic.possession.FakeCore;
import ai.epic.possession.FakePossession;
import ai.epic.possession.FakeServerView;
import ai.epic.possession.MobTraits;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.PossessionClient;
import ai.epic.possession.PossessionHistory;
import ai.epic.possession.PossessionNotices;
import ai.epic.possession.PossessionOverview;
import ai.epic.possession.ServerView;
import java.time.Duration;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Proves {@link ReleaseChange} through the catalog and {@link ToolPlans}, against stand-ins for Core and
 * Paper: what a plan says and that it touches nothing, what is there once it is applied, when it is
 * permanent, each refusal, a possession that moved on in between, and that {@code /possess release} does and
 * refuses the same.
 *
 * <p>The history and the notices hear Core as in the Paper bootstrap, so {@link #told} holds what players
 * read. Plans and answers are written and read as JSON first, so the assertions see what a client sees.</p>
 */
final class ReleaseChangeTest {
    private static final PluginKey OPERATOR = new PluginKey("epicai-core");
    private static final ActorId NOTHING_CHOSEN = new ActorId(new UUID(0L, 0L));
    private static final String PUT_BACK =
        " and is put back where they stood before, with the inventory, game mode, health and effects they had.";
    private static final String TOLD = " They are told in the chat that it ended.";
    private static final String ONLY_THEY =
        ". explain says whether a rule refuses it by then. No operation does it for them.";
    private static final String MAY_BE_LOST =
        " The server may remove this mob, with what it carries, once no player is near it. Nobody can possess it again then.";
    private static final MobTraits HORSE = new MobTraits("minecraft:horse", "animal", true, false);
    private static final MobTraits COD = new MobTraits("minecraft:cod", "water_ambient", true, false);

    private final FakeCore core = new FakeCore();
    private final FakePossession possession = this.core.possession;
    private final FakeServerView server = new FakeServerView();
    private final PossessionClient client = new PossessionClient(this.possession);
    private final PossessionHistory history = new PossessionHistory(this.possession, InstantSource.fixed(Instant.EPOCH));
    private final PossessionOverview overview = new PossessionOverview(this.core.api(), this.client, this.history);
    private final PossessCommands commands = new PossessCommands(this.core.api(), this.client, this.overview, this.history);
    private final ToolCatalog catalog = PossessionTools.catalog(
        "EpicAI-Possession", "1.2.3", this.core.api(), this.client, this.overview, this.history, this.server
    );
    private final List<String> log = new ArrayList<>();
    private final ToolPlans plans = new ToolPlans(Duration.ofMinutes(10), new Logger(null, null) {
        @Override
        public void log(final LogRecord entry) {
            ReleaseChangeTest.this.log.add(entry.getMessage());
        }
    });
    /** What this plugin wrote to players, as the player's id and the line. */
    private final List<String> told = new ArrayList<>();

    @BeforeEach
    void hearCore() {
        this.history.subscribed();
        this.possession.listeners.add(this.history);
        this.possession.listeners.add(new PossessionNotices(this.possession,
            (playerId, line) -> this.told.add(playerId + " " + line)));
    }

    private Map<?, ?> plan(final String player) throws Exception {
        return wire(this.plans.propose(this.call(player)));
    }

    /** Applies a plan with the agreement that it asks for. */
    private Map<?, ?> apply(final Map<?, ?> plan, final String player) throws Exception {
        return this.apply(plan, player, Boolean.TRUE.equals(plan.get("permanent")));
    }

    private Map<?, ?> apply(final Map<?, ?> plan, final String player, final boolean agreed) throws Exception {
        return wire(this.plans.apply((String) plan.get("plan"), this.call(player), agreed));
    }

    private ToolCatalog.Call call(final String player) throws ToolFailure {
        return this.catalog.prepare("release", Map.of("player", player), ToolAccess.FULL);
    }

    private static Map<?, ?> wire(final Map<String, Object> answer) {
        return (Map<?, ?>) ToolJson.read(ToolJson.write(answer));
    }

    private void refused(final ToolFailure.Code code, final String message, final String player) {
        final ToolFailure failure = assertThrows(ToolFailure.class, () -> this.plan(player));
        assertEquals(code, failure.code());
        assertEquals(message, failure.getMessage());
    }

    private String command(final UUID playerId) {
        return this.commands.execute(CommandCaller.player(playerId, FakeServerView.ORIGIN, false), List.of("release")).getFirst();
    }

    private PossessionStatus controls(final ServerView.OnlinePlayer player, final ActorId actorId) {
        return this.possession.possessing(player.id(), actorId, CoreContract.PLUGIN_KEY, PossessionMode.CONTROL,
            PossessionState.ACTIVE);
    }

    private PossessionStatus chooses(final UUID playerId, final PossessionMode mode, final PossessionState state) {
        return this.possession.possessing(playerId, NOTHING_CHOSEN, CoreContract.PLUGIN_KEY, mode, state);
    }

    /** Puts a player in control of a loaded mob, and returns the mob's UUID. */
    private UUID controls(final ServerView.OnlinePlayer player, final MobTraits mob) {
        final UUID id = UUID.randomUUID();
        this.server.traits(id, mob);
        this.possession.possessingMob(player.id(), id, mob.type(), PossessionMode.CONTROL);
        return id;
    }

    @Test
    void aPlanSaysWhoIsReturnedFromWhatAndTouchesNothing() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final ActorId ada = this.core.actor("Ada").id;
        final PossessionStatus status = this.controls(ann, ada);
        for (final String given : List.of("ann", ann.id().toString().toUpperCase(Locale.ROOT))) {
            final Map<?, ?> plan = this.plan(given);
            assertEquals("Ann stops controlling the actor Ada" + PUT_BACK + TOLD, plan.get("effect"));
            assertEquals(ToolJson.object("id", status.id().toString(),
                "player", ToolJson.object("name", "Ann", "id", ann.id().toString()), "mode", "control", "state", "active",
                "detail", "active", "actor", ada.toString(), "actorName", "Ada", "startedBy", "epicai-possession"
            ), plan.get("before"));
            assertEquals("Ann can possess again by running /possess " + ada + ONLY_THEY, plan.get("undo"));
            assertEquals(false, plan.get("permanent"));
        }
        assertTrue(this.possession.untouched());
        assertEquals(Optional.of(status), this.client.current(ann.id()));
        assertEquals(List.of(), this.told);
    }

    @Test
    void applyingItReturnsThePlayerWhoReadsThatItEnded() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final PossessionStatus status = this.controls(ann, this.core.actor("Ada").id);
        final Map<?, ?> plan = this.plan("Ann");
        final Map<?, ?> done = this.apply(plan, "Ann");
        assertEquals(plan.get("before"), done.get("before"));
        final Map<Object, Object> expected = new LinkedHashMap<>((Map<?, ?>) plan.get("before"));
        expected.put("state", "ended");
        expected.put("detail", "released");
        assertEquals(expected, done.get("after"));
        assertEquals(List.of(status.id()), this.possession.ended);
        assertTrue(this.client.current(ann.id()).isEmpty());
        assertEquals(List.of(ann.id() + " Possession ended: released."), this.told);
        assertEquals(1, this.log.size());
        this.refused(ToolFailure.Code.REFUSED,
            "Ann possesses, watches and chooses nothing now, so there is nothing to release.", "Ann");
    }

    @Test
    void namesWhatEachPossessionIsAndHowThePlayerGetsBackToIt() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final UUID horse = this.controls(ann, HORSE);
        this.says("controlling the mob minecraft:horse" + PUT_BACK, "/possess " + horse);
        this.possession.possessingMob(ann.id(), horse, HORSE.type(), PossessionMode.OBSERVE);
        this.says("watching the mob minecraft:horse" + PUT_BACK, "/possess watch " + horse);

        this.chooses(ann.id(), PossessionMode.CONTROL, PossessionState.CHOOSING);
        this.says("choosing what to possess" + PUT_BACK, "/possess");
        this.chooses(ann.id(), PossessionMode.OBSERVE, PossessionState.STARTING);
        this.says("choosing what to possess before it has begun, so nothing about them changes.", "/possess watch");

        final FakeCore.Actor lost = this.core.actor("Lost");
        lost.loaded = false;
        this.controls(ann, lost.id);
        this.says("controlling the actor " + lost.id + PUT_BACK, "/possess " + lost.id);
        assertEquals(List.of(lost.id), this.core.announcedUnbound);
    }

    private void says(final String what, final String command) throws Exception {
        final Map<?, ?> plan = this.plan("Ann");
        assertEquals("Ann stops " + what + TOLD, plan.get("effect"));
        assertEquals(false, plan.get("permanent"));
        assertEquals("Ann can possess again by running " + command + ONLY_THEY, plan.get("undo"));
    }

    @Test
    void aReleaseThatCanCostTheMobNeedsASecondAgreement() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final UUID cod = this.controls(ann, COD);
        final Map<?, ?> plan = this.plan("Ann");
        assertEquals("Ann stops controlling the mob minecraft:cod" + PUT_BACK + TOLD + MAY_BE_LOST, plan.get("effect"));
        assertEquals(cod.toString(), ((Map<?, ?>) plan.get("before")).get("entity"));
        assertEquals("Nothing can undo this.", plan.get("undo"));
        assertEquals(true, plan.get("permanent"));

        assertEquals(ToolFailure.Code.INVALID_INPUT,
            assertThrows(ToolFailure.class, () -> this.apply(plan, "Ann", false)).code());
        assertTrue(this.possession.untouched());
        assertEquals("ended", ((Map<?, ?>) this.apply(this.plan("Ann"), "Ann", true).get("after")).get("state"));
        assertEquals(List.of(ann.id() + " Possession ended: released."), this.told);
        assertTrue(this.log.getFirst().startsWith("An AI assistant changed something for good: release"));
    }

    @Test
    void isPermanentOnlyWhereTheMobMayBeGoneAfterwards() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final UUID cod = this.controls(ann, COD);
        final Map<?, ?> wild = this.plan("Ann");
        this.server.traits(cod, new MobTraits(COD.type(), COD.category(), true, true));
        this.applyRefused(ToolFailure.Code.CHANGED, wild);
        this.says("controlling the mob minecraft:cod" + PUT_BACK, "/possess " + cod);

        final UUID nowhere = UUID.randomUUID();
        this.possession.possessingMob(ann.id(), nowhere, HORSE.type(), PossessionMode.OBSERVE);
        assertEquals("Ann stops watching the mob minecraft:horse" + PUT_BACK + TOLD + MAY_BE_LOST, this.plan("Ann").get("effect"));

        this.possession.possessingMob(ann.id(), nowhere, COD.type(), PossessionMode.CONTROL, PossessionState.STARTING);
        this.says("controlling the mob minecraft:cod before it has begun, so nothing about them changes.", "/possess " + nowhere);
    }

    @Test
    void theWayBackNamesAPermissionThePlayerDoesNotHave() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann", false, false);
        this.chooses(ann.id(), PossessionMode.CONTROL, PossessionState.CHOOSING);
        assertEquals("Ann can possess again by running /possess, which needs the permission epicaipossession.possess that"
            + " they do not have now" + ONLY_THEY, this.plan("Ann").get("undo"));
    }

    @Test
    void promisesNoMessageWhereThePluginSendsNone() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final FakeCore.Actor lent = this.core.actor("Lent");
        lent.delegates = Set.of(CoreContract.PLUGIN_KEY.value());
        this.possession.possessing(ann.id(), lent.id, OPERATOR, PossessionMode.OBSERVE, PossessionState.ACTIVE);
        final Map<?, ?> plan = this.plan("Ann");
        assertEquals("Ann stops watching the actor Lent" + PUT_BACK + " This plugin sends them no message.", plan.get("effect"));
        assertEquals("ended", ((Map<?, ?>) this.apply(plan, "Ann").get("after")).get("state"));
        assertEquals(List.of(), this.told);

        final PossessionHistory deaf = new PossessionHistory(this.possession, InstantSource.fixed(Instant.EPOCH));
        this.controls(ann, lent.id);
        final Map<String, Object> planned = this.plans.propose(PossessionTools.catalog("EpicAI-Possession", "1.2.3",
                this.core.api(), this.client, new PossessionOverview(this.core.api(), this.client, deaf), deaf, this.server)
            .prepare("release", Map.of("player", "Ann"), ToolAccess.FULL));
        assertTrue(planned.get("effect").toString().endsWith(" This plugin sends them no message."));
    }

    @Test
    void refusesWhoIsNotOnTheServerAndWhoIsInNoPossession() {
        final String nobody = "No player on the server has this name or UUID. status lists who is in a possession.";
        this.refused(ToolFailure.Code.NOT_FOUND, nobody, "Ann");
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        this.refused(ToolFailure.Code.REFUSED,
            "Ann possesses, watches and chooses nothing now, so there is nothing to release.", "Ann");
        assertEquals("You are not possessing an actor.", this.command(ann.id()));
        this.server.leave(ann);
        this.refused(ToolFailure.Code.NOT_FOUND, nobody, "Ann");
        this.refused(ToolFailure.Code.NOT_FOUND, nobody, ann.id().toString());
        assertTrue(this.possession.untouched());
    }

    @Test
    void refusesWhatOnlyItsStarterMayEndAsTheCommandDoes() {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        for (final ActorId target : List.of(this.core.actor("Ada").id, NOTHING_CHOSEN)) {
            final PossessionStatus status = this.possession.possessing(ann.id(), target, OPERATOR, PossessionMode.CONTROL,
                target == NOTHING_CHOSEN ? PossessionState.CHOOSING : PossessionState.ACTIVE);
            this.refused(ToolFailure.Code.REFUSED, "epicai-core started the possession Ann is in, and Core lets only that"
                + " plugin end it, or one that owns the actor or was given control of it. /possess release is refused to"
                + " Ann too.", "Ann");
            assertFalse(this.possession.ended.contains(status.id()));
            assertEquals("Release refused: not_authorized (scripted refusal).", this.command(ann.id()));
            assertEquals(Optional.of(status), this.client.current(ann.id()));
        }
    }

    @Test
    void saysWhenCoreHasNotConfirmedThePlayerBackAndCallsThatNoSecondRelease() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final PossessionStatus status = this.controls(ann, this.core.actor("Ada").id);
        this.possession.returnFails = true;
        final Map<?, ?> after = (Map<?, ?>) this.apply(this.plan("Ann"), "Ann").get("after");
        assertEquals("ending", after.get("state"));
        assertEquals("return_pending_destination_unavailable", after.get("detail"));
        assertEquals(List.of(), this.told);

        final Map<?, ?> listed = wire(this.catalog.prepare("status", Map.of(), ToolAccess.FULL).read());
        final Map<Object, Object> row = new LinkedHashMap<>((Map<?, ?>) ((List<?>) listed.get("possessions")).getFirst());
        row.remove("since");
        assertEquals(after, row);
        this.refused(ToolFailure.Code.REFUSED, "Ann's possession is over already, and Core has not confirmed them back yet:"
            + " return_pending_destination_unavailable. Core puts the player back from the earlier possession, after the"
            + " respawn if they died; joining again can complete that. Deleting the saved copy instead would lose what the"
            + " player had.", "Ann");
        assertEquals("You are not possessing an actor.", this.command(ann.id()));
        assertEquals(List.of(status.id()), this.possession.ended);
    }

    @Test
    void aPlanIsNotAppliedToAPossessionThatMovedOn() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final ActorId ada = this.core.actor("Ada").id;
        final PossessionStatus choosing = this.chooses(ann.id(), PossessionMode.CONTROL, PossessionState.CHOOSING);
        final Map<?, ?> whileChoosing = this.plan("Ann");
        this.possession.picked(choosing, ada);
        this.applyRefused(ToolFailure.Code.CHANGED, whileChoosing);

        final Map<?, ?> first = this.plan("Ann");
        final PossessionStatus second = this.controls(ann, ada);
        assertEquals(first.get("effect"), this.plan("Ann").get("effect"));
        this.applyRefused(ToolFailure.Code.CHANGED, first);

        final Map<?, ?> tooLate = this.plan("Ann");
        assertEquals("Releasing possession " + second.id().value() + ".", this.command(ann.id()));
        this.applyRefused(ToolFailure.Code.REFUSED, tooLate);
        assertEquals(List.of(second.id()), this.possession.ended);

        this.controls(ann, ada);
        final Map<?, ?> gone = this.plan("Ann");
        this.server.leave(ann);
        this.applyRefused(ToolFailure.Code.NOT_FOUND, gone);
        assertEquals(List.of(second.id()), this.possession.ended);
        assertEquals(List.of(), this.log);
    }

    private void applyRefused(final ToolFailure.Code code, final Map<?, ?> plan) {
        assertEquals(code, assertThrows(ToolFailure.class, () -> this.apply(plan, "Ann")).code());
    }

    @Test
    void passesOnARefusalOfCores() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final PossessionStatus status = this.controls(ann, this.core.actor("Ada").id);
        final Map<?, ?> refusedByCore = this.plan("Ann");
        this.possession.scriptedEnd = Optional.of(() -> FakePossession.refusal(ApiOutcome.UNAVAILABLE, "core_is_stopping"));
        final ToolFailure refusal = assertThrows(ToolFailure.class, () -> this.apply(refusedByCore, "Ann"));
        assertEquals(ToolFailure.Code.REFUSED, refusal.code());
        assertEquals("Core refused the release: core_is_stopping (scripted refusal). Nothing was done.", refusal.getMessage());
        assertEquals("Release refused: core_is_stopping (scripted refusal).", this.command(ann.id()));
        assertEquals(Optional.of(status), this.client.current(ann.id()));
        assertEquals(List.of(), this.log);
    }

    @Test
    void neverReportsAPossessionThatGoesOnAsReleased() throws Exception {
        final ServerView.OnlinePlayer ann = this.server.join("Ann");
        final PossessionStatus choosing = this.chooses(ann.id(), PossessionMode.CONTROL, PossessionState.CHOOSING);
        final ActorId ada = this.core.actor("Ada").id;
        final List<Supplier<ApiResult<PossessionStatus>>> acceptedInVain = List.of(
            () -> ApiResult.accepted(choosing),
            () -> ApiResult.accepted(this.possession.picked(choosing, ada))
        );
        for (final Supplier<ApiResult<PossessionStatus>> answer : acceptedInVain) {
            final Map<?, ?> plan = this.plan("Ann");
            this.possession.scriptedEnd = Optional.of(answer);
            this.applyRefused(ToolFailure.Code.FAILED, plan);
        }
        assertEquals(2, this.log.size());
        assertTrue(this.log.stream().allMatch(line -> line.startsWith("A change by an AI assistant broke off: release")));
        assertEquals(List.of(), this.told);
    }

    @Test
    void theCommandDoesTheSame() throws Exception {
        final List<Function<UUID, PossessionStatus>> situations = List.of(
            id -> this.possession.possessing(id, this.core.actor("Ada").id, CoreContract.PLUGIN_KEY, PossessionMode.CONTROL,
                PossessionState.ACTIVE),
            id -> this.possession.possessingMob(id, UUID.randomUUID(), "minecraft:cod", PossessionMode.OBSERVE),
            id -> this.chooses(id, PossessionMode.CONTROL, PossessionState.CHOOSING),
            id -> this.chooses(id, PossessionMode.OBSERVE, PossessionState.STARTING)
        );
        for (final Function<UUID, PossessionStatus> situation : situations) {
            final ServerView.OnlinePlayer typing = this.server.join("Typing");
            final ServerView.OnlinePlayer named = this.server.join("Named");
            final PossessionStatus byCommand = situation.apply(typing.id());
            final PossessionStatus byTool = situation.apply(named.id());
            this.told.clear();
            assertEquals("Releasing possession " + byCommand.id().value() + ".", this.command(typing.id()));
            this.apply(this.plan("Named"), "Named");
            for (final PossessionStatus status : List.of(byCommand, byTool)) {
                final PossessionStatus over = this.client.status(status.id()).orElseThrow();
                assertEquals(PossessionState.ENDED, over.state());
                assertEquals(Optional.of(PossessionEndReason.RELEASED), over.endReason());
                assertTrue(this.client.current(status.playerId()).isEmpty());
            }
            assertEquals(List.of(typing.id() + " Possession ended: released.", named.id() + " Possession ended: released."),
                this.told);
            this.server.leave(typing);
            this.server.leave(named);
        }
    }
}
