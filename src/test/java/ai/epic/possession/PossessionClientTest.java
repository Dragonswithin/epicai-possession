package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.possession.PossessionHud;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Proves {@link PossessionClient}'s HUD fallback and that it ends only its own possessions. */
final class PossessionClientTest {
    private static final ActorId ACTOR = new ActorId(UUID.randomUUID());

    @Test
    void asksAgainWithoutTheHudOnlyWhenCoreWithholdsIt() {
        final FakePossession possession = new FakePossession();
        possession.beginResults.add(FakePossession.refusal(ApiOutcome.UNSUPPORTED, PossessionClient.HUD_UNAVAILABLE));
        final PossessionClient.Begun begun = new PossessionClient(possession)
            .begin(UUID.randomUUID(), ACTOR, PossessionMode.OBSERVE, false);
        assertTrue(begun.hudDeclined());
        assertTrue(begun.result().value().isPresent());
        assertEquals(List.of(PossessionClient.HUD, PossessionHud.NONE),
            possession.requests.stream().map(request -> request.hud()).toList());
    }

    @Test
    void anEntityBeginFallsBackWithoutTheHudToo() {
        final FakePossession possession = new FakePossession();
        possession.beginResults.add(FakePossession.refusal(ApiOutcome.UNSUPPORTED, PossessionClient.HUD_UNAVAILABLE));
        final UUID wolf = UUID.randomUUID();
        final PossessionClient.Begun begun = new PossessionClient(possession)
            .beginEntity(UUID.randomUUID(), wolf, PossessionMode.OBSERVE, true);
        assertTrue(begun.hudDeclined());
        assertEquals(List.of(PossessionClient.HUD, PossessionHud.NONE),
            possession.entityRequests.stream().map(request -> request.hud()).toList());
        assertTrue(possession.entityRequests.stream().allMatch(request -> request.entityId().equals(wolf)
            && request.allowWorldActions() && request.submitter().equals(CoreContract.PLUGIN_KEY)));
    }

    @Test
    void anyOtherRefusalIsFinal() {
        final FakePossession possession = new FakePossession();
        possession.beginResults.add(FakePossession.refusal(ApiOutcome.CONFLICT, "actor_already_possessed"));
        final PossessionClient.Begun begun = new PossessionClient(possession)
            .begin(UUID.randomUUID(), ACTOR, PossessionMode.OBSERVE, false);
        assertFalse(begun.hudDeclined());
        assertEquals("actor_already_possessed", begun.result().code());
        assertEquals(1, possession.requests.size());
    }

    @Test
    void endOwnedEndsOnlyThisPluginsPossessions() {
        final FakePossession possession = new FakePossession();
        final UUID mine = UUID.randomUUID();
        final UUID theirs = UUID.randomUUID();
        final UUID idle = UUID.randomUUID();
        final PossessionStatus owned = possession.possessing(
            mine, ACTOR, CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
        possession.possessing(
            theirs, new ActorId(UUID.randomUUID()), new PluginKey("epicai-core"), PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
        assertEquals(1, new PossessionClient(possession).endOwned(List.of(mine, theirs, idle)));
        assertEquals(List.of(owned.id()), possession.ended);
    }
}
