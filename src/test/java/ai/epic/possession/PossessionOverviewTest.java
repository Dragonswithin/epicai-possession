package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Proves {@link PossessionOverview} finds every possession once, with its start where Core reported one. */
final class PossessionOverviewTest {
    private static final Instant NOON = Instant.parse("2026-12-22T12:00:00Z");

    private final FakeCore core = new FakeCore();
    private final PossessionHistory history = new PossessionHistory(this.core.possession, InstantSource.fixed(NOON));
    private final PossessionOverview overview = new PossessionOverview(
        this.core.api(), new PossessionClient(this.core.possession), this.history
    );

    private PossessionStatus possessing(final PluginKey submitter) {
        return this.core.possession.possessing(
            UUID.randomUUID(), new ActorId(UUID.randomUUID()), submitter, PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
    }

    @Test
    void reportsWhatCoreOffersAndWhatThisPluginNeeds() {
        this.core.apiVersion(new ApiVersion(3, 53)).advertise(ActorCapability.PLAYER_POSSESSION);
        assertEquals(
            new PossessionOverview.CoreSide(new ApiVersion(3, 53), CoreContract.REQUIRED_API, true, false),
            this.overview.core()
        );
    }

    @Test
    void namesTheOnlinePlayersPossessionsAndThoseWhosePlayerIsNotBack() {
        final PossessionStatus mine = this.possessing(CoreContract.PLUGIN_KEY);
        final PossessionStatus theirs = this.possessing(new PluginKey("epicai-core"));
        final PossessionStatus left = this.possessing(CoreContract.PLUGIN_KEY);
        this.history.onCoreEvent(FakePossession.event(mine.id(), "possession_started", NOON.plusSeconds(4)));
        this.history.onCoreEvent(FakePossession.event(left.id(), "possession_started", NOON.plusSeconds(6)));
        final PossessionStatus pending = this.core.possession.returnPending(left);

        assertEquals(List.of(
            new PossessionOverview.Held(theirs, Optional.empty()),
            new PossessionOverview.Held(mine, Optional.of(NOON.plusSeconds(4))),
            new PossessionOverview.Held(pending, Optional.of(NOON.plusSeconds(6)))
        ), this.overview.all(List.of(theirs.playerId(), UUID.randomUUID(), mine.playerId(), left.playerId())));
        assertEquals(Optional.of(new PossessionOverview.Held(pending, Optional.of(NOON.plusSeconds(6)))),
            this.overview.returning(left.playerId()));
        assertEquals(Optional.empty(), this.overview.returning(mine.playerId()));
        assertEquals(Optional.empty(), this.overview.of(left.playerId()));
    }

    @Test
    void aPossessionFoundByPlayerIsNotRepeatedWhileItEnds() {
        final PossessionStatus ending = this.core.possession.possessing(
            UUID.randomUUID(), new ActorId(UUID.randomUUID()), CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.ENDING
        );
        this.history.onCoreEvent(FakePossession.event(ending.id(), "possession_started", NOON));
        assertEquals(List.of(new PossessionOverview.Held(ending, Optional.of(NOON))),
            this.overview.all(List.of(ending.playerId())));
    }

    @Test
    void aTargetIsTheActorOrMobAndNothingWhileThePlayerChooses() {
        final UUID cod = UUID.randomUUID();
        assertEquals(Optional.of(cod), PossessionOverview.target(
            this.core.possession.possessingMob(UUID.randomUUID(), cod, "minecraft:cod", PossessionMode.CONTROL)
        ));
        final PossessionStatus watching = this.possessing(CoreContract.PLUGIN_KEY);
        assertEquals(Optional.of(watching.actorId().value()), PossessionOverview.target(watching));
        assertEquals(Optional.empty(), PossessionOverview.target(this.core.possession.possessing(
            UUID.randomUUID(), new ActorId(new UUID(0L, 0L)), CoreContract.PLUGIN_KEY, PossessionMode.CONTROL, PossessionState.CHOOSING
        )));
    }
}
