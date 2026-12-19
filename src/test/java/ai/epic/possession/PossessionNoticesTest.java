package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;

import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.possession.PossessionEndReason;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Proves {@link PossessionNotices} tells the possession's player, and only for this plugin's possessions. */
final class PossessionNoticesTest {
    private final FakePossession possession = new FakePossession();
    private final List<Map.Entry<UUID, String>> sent = new ArrayList<>();
    private final PossessionNotices notices = new PossessionNotices(
        this.possession, (playerId, line) -> this.sent.add(Map.entry(playerId, line))
    );

    private static CoreEvent event(final CoreEventKind kind, final Optional<String> reference, final String code) {
        return new CoreEvent(1L, kind, Optional.empty(), reference, code, 1L, Instant.EPOCH, Optional.empty(),
            CoreEvent.UNKNOWN_BOOT);
    }

    private PossessionStatus mine(final UUID playerId, final ActorId actorId, final PossessionMode mode) {
        return this.possession.possessing(playerId, actorId, CoreContract.PLUGIN_KEY, mode, PossessionState.ACTIVE);
    }

    @Test
    void startEndAndFailureReachThePossessionsPlayer() {
        final UUID playerId = UUID.randomUUID();
        final ActorId actorId = new ActorId(UUID.randomUUID());
        final PossessionStatus status = this.mine(playerId, actorId, PossessionMode.OBSERVE);
        final Optional<String> reference = Optional.of(status.id().value().toString());
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, reference, "possession_started"));
        this.possession.ended(status, PossessionEndReason.RELEASED, "released");
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, reference, "possession_ended_released"));
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, reference, "possession_failed_save_failed"));
        assertEquals(List.of(
            Map.entry(playerId, "Watching actor " + actorId + ". /possess release returns you."),
            Map.entry(playerId, "Possession ended: released."),
            Map.entry(playerId, "Possession failed: save_failed.")
        ), this.sent);
    }

    @Test
    void anEndNamesCoresDetailWhenItSaysMoreThanTheReason() {
        final PossessionStatus status = this.mine(UUID.randomUUID(), new ActorId(UUID.randomUUID()), PossessionMode.CONTROL);
        this.possession.ended(status, PossessionEndReason.ACTOR_UNAVAILABLE, "control_actor_held");
        this.notices.onCoreEvent(event(
            CoreEventKind.POSSESSION, Optional.of(status.id().value().toString()), "possession_ended_actor_unavailable"
        ));
        assertEquals("Possession ended: actor unavailable (control_actor_held).", this.sent.getFirst().getValue());
    }

    @Test
    void controlIsAnnouncedAsControlling() {
        final ActorId actorId = new ActorId(UUID.randomUUID());
        final PossessionStatus status = this.mine(UUID.randomUUID(), actorId, PossessionMode.CONTROL);
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, Optional.of(status.id().value().toString()), "possession_started"));
        assertEquals("Controlling actor " + actorId + ". /possess release returns you.", this.sent.getFirst().getValue());
    }

    @Test
    void aRefusedClickIsNamedAndChoosingItselfIsQuiet() {
        final PossessionStatus status = this.mine(UUID.randomUUID(), new ActorId(new UUID(0L, 0L)), PossessionMode.CONTROL);
        final Optional<String> reference = Optional.of(status.id().value().toString());
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, reference, "possession_choosing"));
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, reference, "possession_choice_refused_possession_blocked"));
        assertEquals(List.of(Map.entry(status.playerId(), "That can't be possessed: possession_blocked.")), this.sent);
    }

    @Test
    void aMobIsAnnouncedByTypeAndEntity() {
        final UUID cod = UUID.randomUUID();
        final PossessionStatus status = this.possession.possessingMob(UUID.randomUUID(), cod, "minecraft:cod", PossessionMode.CONTROL);
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, Optional.of(status.id().value().toString()), "possession_started"));
        assertEquals("Controlling minecraft:cod " + cod + ". /possess release returns you.", this.sent.getFirst().getValue());
    }

    @Test
    void ignoresOtherPluginsOtherKindsAndUnreadableReferences() {
        final PossessionStatus theirs = this.possession.possessing(
            UUID.randomUUID(), new ActorId(UUID.randomUUID()), new PluginKey("epicai-core"),
            PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
        final Optional<String> mine = Optional.of(
            this.mine(UUID.randomUUID(), new ActorId(UUID.randomUUID()), PossessionMode.OBSERVE).id().value().toString()
        );
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, Optional.of(theirs.id().value().toString()), "possession_started"));
        this.notices.onCoreEvent(event(CoreEventKind.CONTROL, mine, "possession_started"));
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, Optional.of("not-a-uuid"), "possession_started"));
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, Optional.empty(), "possession_started"));
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, Optional.of(UUID.randomUUID().toString()), "possession_started"));
        this.notices.onCoreEvent(event(CoreEventKind.POSSESSION, mine, "possession_seat_moved"));
        assertEquals(List.of(), this.sent);
    }
}
