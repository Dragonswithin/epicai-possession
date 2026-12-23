package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionRequest;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.time.Instant;
import java.time.InstantSource;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Proves what {@code /possess} asks Core for and answers through {@link PossessCommands}:
 * status, watching and controlling, refusals and what {@link PossessionHistory} keeps of them, a
 * possess while already possessing, release and nearby-actor suggestions.
 */
final class PossessCommandsTest {
    private static final WorldPosition ORIGIN = FakeCore.at(FakeCore.OVERWORLD, 0.0, 0.0);
    private static final UUID PLAYER_ID = UUID.randomUUID();
    private static final CommandCaller PLAYER = CommandCaller.player(PLAYER_ID, ORIGIN, false);

    private static PossessCommands commands(final FakeCore core) {
        return commands(core, new PossessionHistory(core.possession, InstantSource.fixed(Instant.EPOCH)));
    }

    private static PossessCommands commands(final FakeCore core, final PossessionHistory history) {
        final PossessionClient client = new PossessionClient(core.possession);
        return new PossessCommands(core.api(), client, new PossessionOverview(core.api(), client, history), history);
    }

    @Test
    void statusReportsTheApiAndWhatCoreAdvertises() {
        assertEquals(
            List.of("possession core_api=3.0 player_possession=not_advertised player_control=not_advertised"),
            commands(new FakeCore()).execute(CommandCaller.nonPlayer(), List.of("status"))
        );
        assertEquals(
            List.of("possession core_api=3.0 player_possession=advertised player_control=advertised"),
            commands(new FakeCore().advertise(ActorCapability.PLAYER_POSSESSION).advertise(ActorCapability.PLAYER_CONTROL))
                .execute(PLAYER, List.of("STATUS"))
        );
    }

    @Test
    void statusShowsTheCallersCurrentPossession() {
        final FakeCore core = new FakeCore();
        final ActorId actorId = new ActorId(UUID.randomUUID());
        final PossessionStatus current = core.possession.possessing(
            PLAYER_ID, actorId, CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
        assertEquals(
            "possession current=" + current.id().value() + " actor=" + actorId + " mode=observe state=active",
            commands(core).execute(PLAYER, List.of("status")).get(1)
        );
    }

    @Test
    void anythingElseIsUsage() {
        final PossessCommands commands = commands(new FakeCore());
        for (final List<String> arguments : List.of(
            List.of("status", "extra"), List.of("release", "x"), List.of("bob", "x"), List.of("a", "b", "c")
        )) {
            assertEquals(List.of(PossessCommands.USAGE), commands.execute(PLAYER, arguments), arguments.toString());
        }
    }

    @Test
    void possessAloneChoosesForControlAndWatchAloneChoosesToWatch() {
        final FakeCore core = new FakeCore();
        final PossessionId choosing = PossessionId.random();
        core.possession.beginResults.add(ai.epic.core.api.ApiResult.accepted(choosing));
        final PossessCommands commands = commands(core);
        assertEquals(
            List.of("Choosing possession " + choosing.value()
                + " (controlling): left-click an actor or mob within 32 blocks; /possess release stops."),
            commands.execute(CommandCaller.player(PLAYER_ID, ORIGIN, true), List.of())
        );
        commands.execute(PLAYER, List.of("WATCH"));
        assertEquals(List.of(PossessionMode.CONTROL, PossessionMode.OBSERVE),
            core.possession.chooseRequests.stream().map(request -> request.mode()).toList());
        assertEquals(List.of(true, false),
            core.possession.chooseRequests.stream().map(request -> request.allowWorldActions()).toList());
        assertTrue(core.possession.chooseRequests.stream()
            .allMatch(request -> request.playerId().equals(PLAYER_ID) && request.hud().equals(PossessionClient.HUD)));
    }

    @Test
    void statusShowsAChoosingPossession() {
        final FakeCore core = new FakeCore();
        final PossessionStatus choosing = core.possession.possessing(
            PLAYER_ID, new ActorId(new UUID(0L, 0L)), CoreContract.PLUGIN_KEY, PossessionMode.CONTROL, PossessionState.CHOOSING
        );
        assertEquals(
            "possession current=" + choosing.id().value() + " choosing mode=control state=choosing",
            commands(core).execute(PLAYER, List.of("status")).get(1)
        );
    }

    @Test
    void onlyAPlayerCanPossessOrRelease() {
        final PossessCommands commands = commands(new FakeCore());
        final List<String> refusal = List.of("Only a player can possess or release an actor.");
        assertEquals(refusal, commands.execute(CommandCaller.nonPlayer(), List.of("release")));
        assertEquals(refusal, commands.execute(CommandCaller.nonPlayer(), List.of()));
        assertEquals(refusal, commands.execute(CommandCaller.nonPlayer(), List.of("watch", UUID.randomUUID().toString())));
    }

    @Test
    void watchAsksCoreToObserveWithTheHud() {
        final FakeCore core = new FakeCore();
        final ActorId actorId = core.addActor(Optional.of(ORIGIN));
        final PossessionId possessionId = PossessionId.random();
        core.possession.beginResults.add(ai.epic.core.api.ApiResult.accepted(possessionId));
        final List<String> lines = commands(core).execute(
            CommandCaller.player(PLAYER_ID, ORIGIN, true), List.of("watch", actorId.toString())
        );
        assertEquals(List.of("Starting possession " + possessionId.value() + " of actor " + actorId + " (watching)."), lines);
        final PossessionRequest request = core.possession.requests.getFirst();
        assertEquals(new PossessionRequest(
            CoreContract.PLUGIN_KEY, PLAYER_ID, actorId, PossessionMode.OBSERVE, PossessionClient.HUD, true
        ), request);
    }

    @Test
    void anActorIdAloneAsksForControlAndRelaysCoresRefusal() {
        final FakeCore core = new FakeCore();
        final ActorId actorId = core.addActor(Optional.of(ORIGIN));
        core.possession.beginResults.add(FakePossession.refusal(ApiOutcome.UNSUPPORTED, "possession_mode_unsupported"));
        assertEquals(
            List.of("Possession refused: possession_mode_unsupported (scripted refusal)."),
            commands(core).execute(PLAYER, List.of(actorId.toString()))
        );
        assertEquals(PossessionMode.CONTROL, core.possession.requests.getFirst().mode());
        assertFalse(core.possession.requests.getFirst().allowWorldActions());
    }

    @Test
    void aWithheldHudIsNamedInTheReply() {
        final FakeCore core = new FakeCore();
        core.possession.beginResults.add(FakePossession.refusal(ApiOutcome.UNSUPPORTED, PossessionClient.HUD_UNAVAILABLE));
        final List<String> lines = commands(core).execute(PLAYER, List.of("watch", UUID.randomUUID().toString()));
        assertTrue(lines.getFirst().endsWith("(watching); Core offers no health bar or vitals line yet."), lines.toString());
    }

    @Test
    void anIdThatIsNotAUuidIsRefusedWithoutAskingCore() {
        final FakeCore core = new FakeCore();
        assertEquals(
            List.of("'bob' is not an actor or entity id.", PossessCommands.USAGE),
            commands(core).execute(PLAYER, List.of("watch", "bob"))
        );
        assertTrue(core.possession.requests.isEmpty());
        assertTrue(core.possession.entityRequests.isEmpty());
    }

    @Test
    void aKnownActorIdIsPossessedAsAnActorAndAnyOtherUuidAsAnEntity() {
        final FakeCore core = new FakeCore();
        final ActorId actorId = core.addActor(Optional.of(ORIGIN));
        final UUID cod = UUID.randomUUID();
        final PossessionId first = PossessionId.random();
        final PossessionId second = PossessionId.random();
        core.possession.beginResults.add(ai.epic.core.api.ApiResult.accepted(first));
        core.possession.beginResults.add(ai.epic.core.api.ApiResult.accepted(second));
        final PossessCommands commands = commands(core);
        assertEquals(
            List.of("Starting possession " + first.value() + " of actor " + actorId + " (watching)."),
            commands.execute(PLAYER, List.of("watch", actorId.toString()))
        );
        assertEquals(
            List.of("Starting possession " + second.value() + " of entity " + cod + " (controlling)."),
            commands.execute(PLAYER, List.of(cod.toString()))
        );
        assertEquals(actorId, core.possession.requests.getFirst().actorId());
        assertEquals(cod, core.possession.entityRequests.getFirst().entityId());
        assertEquals(PossessionMode.CONTROL, core.possession.entityRequests.getFirst().mode());
    }

    @Test
    void statusNamesAPossessedMobByTypeAndEntity() {
        final FakeCore core = new FakeCore();
        final UUID cod = UUID.randomUUID();
        final PossessionStatus current = core.possession.possessingMob(PLAYER_ID, cod, "minecraft:cod", PossessionMode.CONTROL);
        assertEquals(
            "possession current=" + current.id().value() + " mob=minecraft:cod entity=" + cod + " mode=control state=active",
            commands(core).execute(PLAYER, List.of("status")).get(1)
        );
    }

    @Test
    void aPlayerWhoAlreadyPossessesIsToldHowToLeaveWithoutAskingCore() {
        final FakeCore core = new FakeCore();
        final PossessCommands commands = commands(core);
        core.possession.possessing(
            PLAYER_ID, new ActorId(new UUID(0L, 0L)), CoreContract.PLUGIN_KEY, PossessionMode.CONTROL, PossessionState.CHOOSING
        );
        assertEquals(
            List.of("You are already choosing: left-click an actor or mob within 32 blocks, or /possess release to stop."),
            commands.execute(PLAYER, List.of())
        );
        core.possession.possessingMob(PLAYER_ID, UUID.randomUUID(), "minecraft:sheep", PossessionMode.CONTROL);
        assertEquals(
            List.of("You are already controlling minecraft:sheep. /possess release returns you first."),
            commands.execute(PLAYER, List.of("watch"))
        );
        final ActorId actorId = new ActorId(UUID.randomUUID());
        core.possession.possessing(PLAYER_ID, actorId, CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.ACTIVE);
        assertEquals(
            List.of("You are already watching actor " + actorId + ". /possess release returns you first."),
            commands.execute(PLAYER, List.of(UUID.randomUUID().toString()))
        );
        assertTrue(core.possession.chooseRequests.isEmpty());
        assertTrue(core.possession.requests.isEmpty());
        assertTrue(core.possession.entityRequests.isEmpty());
    }

    @Test
    void everyRefusedPossessionIsLeftWithTheHistory() {
        final FakeCore core = new FakeCore();
        final PossessionHistory history = new PossessionHistory(core.possession, InstantSource.fixed(Instant.EPOCH));
        final PossessCommands commands = commands(core, history);
        final ActorId actorId = core.addActor(Optional.of(ORIGIN));
        final UUID cod = UUID.randomUUID();
        for (final String code : List.of("player_dead", "possession_blocked", "mob_ridden")) {
            core.possession.beginResults.add(FakePossession.refusal(ApiOutcome.CONFLICT, code));
        }
        commands.execute(PLAYER, List.of("watch"));
        commands.execute(PLAYER, List.of("watch", actorId.toString()));
        commands.execute(PLAYER, List.of(cod.toString()));
        core.possession.possessingMob(PLAYER_ID, cod, "minecraft:cod", PossessionMode.CONTROL);
        final String already = commands.execute(PLAYER, List.of()).getFirst();
        assertEquals(List.of(
            refusal(PossessionMode.CONTROL, Optional.empty(), "player_already_possessing", already),
            refusal(PossessionMode.CONTROL, Optional.of(cod), "mob_ridden", "scripted refusal"),
            refusal(PossessionMode.OBSERVE, Optional.of(actorId.value()), "possession_blocked", "scripted refusal"),
            refusal(PossessionMode.OBSERVE, Optional.empty(), "player_dead", "scripted refusal")
        ), history.refusals(PLAYER_ID));
    }

    private static PossessionHistory.Refusal refusal(
        final PossessionMode mode,
        final Optional<UUID> target,
        final String code,
        final String message
    ) {
        return new PossessionHistory.Refusal(
            Instant.EPOCH, PLAYER_ID, PossessionHistory.Step.COMMAND, mode, target, code, Optional.of(message)
        );
    }

    @Test
    void whatWasAcceptedOrMistypedIsNoRefusal() {
        final FakeCore core = new FakeCore();
        final PossessionHistory history = new PossessionHistory(core.possession, InstantSource.fixed(Instant.EPOCH));
        final PossessCommands commands = commands(core, history);
        for (final List<String> arguments : List.of(
            List.<String>of(), List.of("watch", UUID.randomUUID().toString()), List.of("status"), List.of("bob"),
            List.of("a", "b"), List.of("release")
        )) {
            commands.execute(PLAYER, arguments);
        }
        assertEquals(List.of(), history.refusals(PLAYER_ID));
    }

    @Test
    void releaseEndsTheCurrentPossessionOrSaysThereIsNone() {
        final FakeCore core = new FakeCore();
        final PossessCommands commands = commands(core);
        assertEquals(List.of("You are not possessing an actor."), commands.execute(PLAYER, List.of("release")));
        final PossessionStatus current = core.possession.possessing(
            PLAYER_ID, new ActorId(UUID.randomUUID()), CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
        assertEquals(List.of("Releasing possession " + current.id().value() + "."), commands.execute(PLAYER, List.of("release")));
        assertEquals(List.of(current.id()), core.possession.ended);
        assertEquals(List.of("You are not possessing an actor."), commands.execute(PLAYER, List.of("release")));
        core.possession.possessing(PLAYER_ID, new ActorId(UUID.randomUUID()), new PluginKey("epicai-core"),
            PossessionMode.OBSERVE, PossessionState.ACTIVE);
        assertEquals(
            List.of("Release refused: not_authorized (scripted refusal)."),
            commands.execute(PLAYER, List.of("release"))
        );
    }

    @Test
    void suggestsKeywordsThenTheNearestActorsInTheCallersWorld() {
        final FakeCore core = new FakeCore();
        final ActorId far = core.addActor(Optional.of(FakeCore.at(FakeCore.OVERWORLD, 40.0, 0.0)));
        final ActorId near = core.addActor(Optional.of(FakeCore.at(FakeCore.OVERWORLD, 3.0, 4.0)));
        core.addActor(Optional.of(FakeCore.at(FakeCore.OVERWORLD, 100.0, 0.0)));
        core.addActor(Optional.of(FakeCore.at(UUID.randomUUID(), 1.0, 0.0)));
        core.addActor(Optional.empty());
        final PossessCommands commands = commands(core);
        assertEquals(
            List.of("status", "release", "watch", near.toString(), far.toString()),
            commands.complete(PLAYER, List.of(""))
        );
        assertEquals(List.of(near.toString(), far.toString()), commands.complete(PLAYER, List.of("watch", "")));
        assertEquals(List.of("status"), commands.complete(PLAYER, List.of("st")));
        assertEquals(List.of("status", "release", "watch"), commands.complete(CommandCaller.nonPlayer(), List.of("")));
        assertEquals(List.of(), commands.complete(PLAYER, List.of("status", "")));
    }

    @Test
    void suggestionsAreBoundedInCountAndInRegistryPagesRead() {
        final FakeCore core = new FakeCore();
        final List<ActorId> byDistance = new ArrayList<>();
        final int actorCount = PossessCommands.SCAN_PAGE_SIZE * (PossessCommands.MAXIMUM_SCANNED_PAGES + 1);
        for (int index = 0; index < actorCount; index++) {
            byDistance.add(core.addActor(Optional.of(FakeCore.at(FakeCore.OVERWORLD, index * 0.01, 0.0))));
        }
        final List<String> suggestions = commands(core).complete(PLAYER, List.of("watch", ""));
        assertEquals(PossessCommands.MAXIMUM_SCANNED_PAGES, core.pagesRead());
        assertEquals(PossessCommands.MAXIMUM_SUGGESTIONS, suggestions.size());
        assertEquals(byDistance.getFirst().toString(), suggestions.getFirst());
    }

    @Test
    void anotherPluginsKeyIsNotThisPlugins() {
        assertFalse(new PluginKey("epicai-villagers").equals(CoreContract.PLUGIN_KEY));
    }
}
