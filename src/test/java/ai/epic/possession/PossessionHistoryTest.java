package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Proves what {@link PossessionHistory} remembers of Core's events and of refused commands, and what it forgets. */
final class PossessionHistoryTest {
    private static final Instant NOON = Instant.parse("2026-12-22T12:00:00Z");
    private static final PluginKey ANOTHER_PLUGIN = new PluginKey("epicai-core");

    private final FakePossession possession = new FakePossession();
    private final PossessionHistory history = new PossessionHistory(this.possession, InstantSource.fixed(NOON));

    private PossessionStatus possessing(final PluginKey submitter, final ActorId actorId, final PossessionState state) {
        return this.possession.possessing(UUID.randomUUID(), actorId, submitter, PossessionMode.CONTROL, state);
    }

    private void hear(final PossessionStatus status, final String code, final Instant at) {
        this.history.onCoreEvent(FakePossession.event(status.id(), code, at));
    }

    @Test
    void aStartIsKeptForEveryPluginUntilThePossessionIsOver() {
        final PossessionStatus mine = this.possessing(CoreContract.PLUGIN_KEY, new ActorId(UUID.randomUUID()), PossessionState.ACTIVE);
        final PossessionStatus theirs = this.possessing(ANOTHER_PLUGIN, new ActorId(UUID.randomUUID()), PossessionState.ACTIVE);
        this.hear(mine, "possession_choosing", NOON.plusSeconds(1));
        assertEquals(Map.of(mine.id(), Optional.of(NOON.plusSeconds(1))), this.history.open());
        this.hear(mine, "possession_started", NOON.plusSeconds(9));
        this.hear(theirs, "possession_started", NOON.plusSeconds(5));
        assertEquals(
            Map.of(mine.id(), Optional.of(NOON.plusSeconds(9)), theirs.id(), Optional.of(NOON.plusSeconds(5))),
            this.history.open()
        );
        this.hear(mine, "possession_ended_released", NOON.plusSeconds(20));
        this.hear(theirs, "possession_failed_player_offline", NOON.plusSeconds(20));
        assertEquals(Map.of(), this.history.open());
    }

    @Test
    void aPendingReturnKeepsThePossessionAndNeverInventsAStart() {
        final PossessionStatus known = this.possessing(CoreContract.PLUGIN_KEY, new ActorId(UUID.randomUUID()), PossessionState.ACTIVE);
        final PossessionStatus older = this.possessing(CoreContract.PLUGIN_KEY, new ActorId(UUID.randomUUID()), PossessionState.ACTIVE);
        this.hear(known, "possession_started", NOON);
        this.hear(known, "possession_return_pending_destination_unavailable", NOON.plusSeconds(3));
        this.hear(older, "possession_return_pending_destination_unavailable", NOON.plusSeconds(3));
        assertEquals(Map.of(known.id(), Optional.of(NOON), older.id(), Optional.empty()), this.history.open());
    }

    @Test
    void refusedClicksAndFailedStartsAreKeptForThisPluginOnly() {
        final PossessionStatus choosing = this.possessing(
            CoreContract.PLUGIN_KEY, new ActorId(new UUID(0L, 0L)), PossessionState.CHOOSING
        );
        this.hear(choosing, "possession_choice_refused_actor_already_possessed", NOON.plusSeconds(1));
        final ActorId actorId = new ActorId(UUID.randomUUID());
        final PossessionStatus failed = this.possessing(CoreContract.PLUGIN_KEY, actorId, PossessionState.FAILED);
        this.hear(failed, "possession_failed_actor_not_physical", NOON.plusSeconds(2));
        final PossessionStatus theirs = this.possessing(ANOTHER_PLUGIN, actorId, PossessionState.FAILED);
        this.hear(theirs, "possession_failed_actor_not_physical", NOON.plusSeconds(3));

        assertEquals(List.of(new PossessionHistory.Refusal(
            NOON.plusSeconds(1), choosing.playerId(), PossessionHistory.Step.CLICK, PossessionMode.CONTROL, Optional.empty(),
            "actor_already_possessed", Optional.empty()
        )), this.history.refusals(choosing.playerId()));
        assertEquals(List.of(new PossessionHistory.Refusal(
            NOON.plusSeconds(2), failed.playerId(), PossessionHistory.Step.START, PossessionMode.CONTROL,
            Optional.of(actorId.value()), "actor_not_physical", Optional.empty()
        )), this.history.refusals(failed.playerId()));
        assertEquals(List.of(), this.history.refusals(theirs.playerId()));
    }

    @Test
    void onlyTheLastRefusalsAreKeptAndTheNewestComesFirst() {
        final UUID early = UUID.randomUUID();
        final UUID late = UUID.randomUUID();
        this.history.refused(early, PossessionMode.OBSERVE, Optional.empty(), "player_dead", "dead");
        for (int index = 0; index < PossessionHistory.MAXIMUM_REFUSALS; index++) {
            this.history.refused(late, PossessionMode.OBSERVE, Optional.empty(), "code_" + index, "message");
        }
        assertEquals(List.of(), this.history.refusals(early));
        final List<PossessionHistory.Refusal> kept = this.history.refusals(late);
        assertEquals(PossessionHistory.MAXIMUM_REFUSALS, kept.size());
        assertEquals("code_" + (PossessionHistory.MAXIMUM_REFUSALS - 1), kept.getFirst().code());
        assertEquals("code_0", kept.getLast().code());
        assertEquals(NOON, kept.getFirst().at());
    }

    @Test
    void lostEndEventsCannotGrowItWithoutBound() {
        final PossessionId first = PossessionId.random();
        this.history.onCoreEvent(FakePossession.event(first, "possession_started", NOON));
        for (int index = 0; index < PossessionHistory.MAXIMUM_OPEN; index++) {
            this.history.onCoreEvent(FakePossession.event(PossessionId.random(), "possession_started", NOON));
        }
        assertEquals(PossessionHistory.MAXIMUM_OPEN, this.history.open().size());
        assertFalse(this.history.open().containsKey(first));
    }

    @Test
    void ignoresWhatNamesNoPossession() {
        final Optional<String> id = Optional.of(UUID.randomUUID().toString());
        for (final CoreEvent event : List.of(
            new CoreEvent(1L, CoreEventKind.CONTROL, Optional.empty(), id, "possession_started", 1L, NOON, Optional.empty(),
                CoreEvent.UNKNOWN_BOOT),
            new CoreEvent(1L, CoreEventKind.POSSESSION, Optional.empty(), Optional.of("not-a-uuid"), "possession_started", 1L, NOON,
                Optional.empty(), CoreEvent.UNKNOWN_BOOT),
            new CoreEvent(1L, CoreEventKind.POSSESSION, Optional.empty(), Optional.empty(), "possession_started", 1L, NOON,
                Optional.empty(), CoreEvent.UNKNOWN_BOOT),
            FakePossession.event(PossessionId.random(), "possession_seat_moved", NOON),
            FakePossession.event(PossessionId.random(), "possession_choice_refused_player_dead", NOON)
        )) {
            this.history.onCoreEvent(event);
        }
        assertEquals(Map.of(), this.history.open());
    }

    @Test
    void saysFromWhenItKnowsAnythingAndWhetherItHearsCore() {
        assertEquals(NOON, this.history.since());
        assertFalse(this.history.hearsCore());
        this.history.subscribed();
        assertTrue(this.history.hearsCore());
    }
}
