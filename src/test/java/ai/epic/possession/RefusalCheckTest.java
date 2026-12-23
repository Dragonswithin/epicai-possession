package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorLifecycleState;
import ai.epic.core.api.actor.ReflexEpisode;
import ai.epic.core.api.actor.ReflexEpisodeKind;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import ai.epic.possession.RefusalCheck.Finding;
import ai.epic.possession.RefusalCheck.Result;
import java.time.Instant;
import java.time.InstantSource;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import org.junit.jupiter.api.Test;

/**
 * Proves {@link RefusalCheck}: each rule broken alone is found with the value it saw, rules for
 * control leave watching allowed, what Core does not publish stays unknown, the way to a target is
 * measured, whether this plugin may end a possession is judged as Core decides it, and judging asks
 * Core for nothing that begins or ends a possession or keeps the loss of a body from being announced.
 */
final class RefusalCheckTest {
    private final FakeCore core = new FakeCore();
    private final FakeServerView server = new FakeServerView();
    private final PossessionHistory history = new PossessionHistory(this.core.possession, InstantSource.fixed(Instant.EPOCH));
    private final RefusalCheck check = new RefusalCheck(
        this.core.api(),
        new PossessionOverview(this.core.api(), new PossessionClient(this.core.possession), this.history),
        this.server
    );

    private static Finding finding(final List<Finding> findings, final RefusalRule rule) {
        return findings.stream().filter(finding -> finding.rule() == rule).findFirst().orElseThrow();
    }

    /** Asserts that only this rule is broken, what it saw, and which modes it refuses. */
    private static void assertBrokenAlone(
        final List<Finding> findings,
        final RefusalRule rule,
        final String seen,
        final boolean watchingToo
    ) {
        assertEquals(List.of(rule),
            findings.stream().filter(finding -> finding.result() == Result.BROKEN).map(Finding::rule).toList());
        assertEquals(seen, finding(findings, rule).seen());
        assertEquals(Optional.of(rule), RefusalCheck.refusedBy(findings, PossessionMode.CONTROL));
        assertEquals(watchingToo ? Optional.of(rule) : Optional.empty(), RefusalCheck.refusedBy(findings, PossessionMode.OBSERVE));
    }

    private void assertActorRefused(
        final Consumer<FakeCore.Actor> change,
        final RefusalRule rule,
        final String seen,
        final boolean watchingToo
    ) {
        final FakeCore.Actor actor = this.core.actor("Ada");
        change.accept(actor);
        assertBrokenAlone(this.check.actor(actor.id, PossessionMode.CONTROL), rule, seen, watchingToo);
    }

    @Test
    void nothingKnownRefusesALivingPermittedPlayer() {
        final List<Finding> findings = this.check.player(Optional.of(this.server.join("Sam")));
        assertEquals(Optional.empty(), RefusalCheck.refusedBy(findings, PossessionMode.CONTROL));
        assertEquals(List.of(RefusalRule.STORE_UNAVAILABLE, RefusalRule.RETURN_PENDING),
            RefusalCheck.with(findings, Result.UNKNOWN, PossessionMode.OBSERVE));
    }

    @Test
    void eachPlayerRuleIsFoundAlone() {
        assertBrokenAlone(this.check.player(Optional.empty()), RefusalRule.PLAYER_OFFLINE,
            "no player on the server has this name or id", true);
        assertBrokenAlone(this.check.player(Optional.of(this.server.join("NoPermission", false, false))),
            RefusalRule.PERMISSION_MISSING, "does not have epicaipossession.possess", true);
        assertBrokenAlone(this.check.player(Optional.of(this.server.join("Dead", true, true))),
            RefusalRule.PLAYER_DEAD, "dead", true);
    }

    @Test
    void anotherPossessionOfThePlayerIsNamed() {
        final ServerView.OnlinePlayer player = this.server.join("Sam");
        this.core.possession.possessing(
            player.id(), new ActorId(new UUID(0L, 0L)), CoreContract.PLUGIN_KEY, PossessionMode.CONTROL, PossessionState.CHOOSING
        );
        assertBrokenAlone(this.check.player(Optional.of(player)), RefusalRule.PLAYER_ALREADY_POSSESSING,
            "chooses what to possess", true);
        final UUID cod = UUID.randomUUID();
        this.core.possession.possessingMob(player.id(), cod, "minecraft:cod", PossessionMode.OBSERVE);
        assertBrokenAlone(this.check.player(Optional.of(player)), RefusalRule.PLAYER_ALREADY_POSSESSING,
            "watches minecraft:cod " + cod, true);
    }

    @Test
    void aReturnThatCoreCouldNotConfirmIsBrokenOnlyWhenItWasReported() {
        final ServerView.OnlinePlayer player = this.server.join("Sam");
        final PossessionStatus status = this.core.possession.possessing(
            player.id(), new ActorId(UUID.randomUUID()), CoreContract.PLUGIN_KEY, PossessionMode.CONTROL, PossessionState.ACTIVE
        );
        this.core.possession.returnPending(status);
        assertEquals(Result.UNKNOWN, finding(this.check.player(Optional.of(player)), RefusalRule.RETURN_PENDING).result());
        this.history.onCoreEvent(FakePossession.event(status.id(), "possession_return_pending_destination_unavailable", Instant.EPOCH));
        assertBrokenAlone(this.check.player(Optional.of(player)), RefusalRule.RETURN_PENDING,
            "possession " + status.id() + " reads return_pending_destination_unavailable", true);
    }

    @Test
    void anActorOfAnotherPluginLeavesOnlyAuthorityAndPredictionOpen() {
        final List<Finding> findings = this.check.actor(this.core.actor("Ada").id, PossessionMode.CONTROL);
        assertEquals(Optional.empty(), RefusalCheck.refusedBy(findings, PossessionMode.CONTROL));
        assertEquals(List.of(RefusalRule.ACTOR_NOT_AUTHORIZED),
            RefusalCheck.with(findings, Result.UNKNOWN, PossessionMode.OBSERVE));
        assertEquals(List.of(RefusalRule.ACTOR_NOT_AUTHORIZED, RefusalRule.ACTOR_PREDICTION_ACTIVE),
            RefusalCheck.with(findings, Result.UNKNOWN, PossessionMode.CONTROL));
    }

    @Test
    void ownershipAndDelegationSettleAuthority() {
        final FakeCore.Actor owned = this.core.actor("Owned");
        owned.owner = "epicai-possession";
        final FakeCore.Actor delegated = this.core.actor("Delegated");
        delegated.delegates = Set.of("epicai-possession");
        assertEquals(new Finding(RefusalRule.ACTOR_NOT_AUTHORIZED, Result.MET, "this plugin owns it"),
            finding(this.check.actor(owned.id, PossessionMode.CONTROL), RefusalRule.ACTOR_NOT_AUTHORIZED));
        assertEquals(new Finding(RefusalRule.ACTOR_NOT_AUTHORIZED, Result.MET, "its owner delegates control to this plugin"),
            finding(this.check.actor(delegated.id, PossessionMode.CONTROL), RefusalRule.ACTOR_NOT_AUTHORIZED));
    }

    @Test
    void theseActorRulesRefuseWatchingToo() {
        this.assertActorRefused(actor -> actor.supports = Set.of(ActorCapability.PLAYER_CONTROL),
            RefusalRule.ACTOR_POSSESSION_UNSUPPORTED, "player_possession not supported", true);
        this.assertActorRefused(actor -> actor.possessable = false,
            RefusalRule.POSSESSION_BLOCKED, "its owner blocks it", true);
        this.assertActorRefused(actor -> actor.loaded = false,
            RefusalRule.ACTOR_NOT_PHYSICAL, "no loaded body, state unbound", true);
    }

    @Test
    void theseActorRulesRefuseControlOnly() {
        this.assertActorRefused(actor -> actor.supports = Set.of(ActorCapability.PLAYER_POSSESSION),
            RefusalRule.ACTOR_CONTROL_UNSUPPORTED, "player_control not supported", false);
        this.assertActorRefused(actor -> actor.state = ActorLifecycleState.HELD,
            RefusalRule.ACTOR_HELD, "state held", false);
        this.assertActorRefused(actor -> actor.sleeping = true,
            RefusalRule.ACTOR_SLEEPING, "asleep", false);
        for (final ReflexEpisodeKind kind : Set.of(ReflexEpisodeKind.HARM_EGRESS, ReflexEpisodeKind.BREATHING_RECOVERY,
            ReflexEpisodeKind.THREAT_FLIGHT, ReflexEpisodeKind.GUARD_ENGAGEMENT)) {
            this.assertActorRefused(actor -> actor.reflex = Optional.of(new ReflexEpisode(kind, "minecraft:lava")),
                RefusalRule.ACTOR_ESCAPING_HARM, "reflex " + kind.eventWord() + " (minecraft:lava)", false);
        }
    }

    @Test
    void eatingToRecoverRefusesNothing() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.reflex = Optional.of(new ReflexEpisode(ReflexEpisodeKind.FOOD_RECOVERY, "minecraft:bread"));
        final List<Finding> findings = this.check.actor(actor.id, PossessionMode.CONTROL);
        assertEquals(Optional.empty(), RefusalCheck.refusedBy(findings, PossessionMode.CONTROL));
        assertEquals("reflex food_recovery (minecraft:bread)", finding(findings, RefusalRule.ACTOR_ESCAPING_HARM).seen());
    }

    @Test
    void anActorSomebodyPossessesNamesThePlayer() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        this.core.possession.possessing(
            this.server.join("Eve").id(), actor.id, CoreContract.PLUGIN_KEY, PossessionMode.OBSERVE, PossessionState.ACTIVE
        );
        assertBrokenAlone(this.check.actor(actor.id, PossessionMode.CONTROL), RefusalRule.ACTOR_ALREADY_POSSESSED,
            "player Eve watches it", true);
    }

    @Test
    void judgingOnlyWatchingLeavesOutTheRulesForControlAndTheirCost() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.sleeping = true;
        final List<Finding> watching = this.check.actor(actor.id, PossessionMode.OBSERVE);
        assertEquals(0, this.core.activitiesRead());
        assertEquals(this.check.actor(actor.id, PossessionMode.CONTROL).stream()
            .filter(finding -> finding.rule().stops(PossessionMode.OBSERVE)).toList(), watching);
        assertTrue(this.check.actor(new ActorId(UUID.randomUUID()), PossessionMode.OBSERVE).stream()
            .allMatch(finding -> finding.rule().stops(PossessionMode.OBSERVE)));
    }

    @Test
    void theWayToATargetIsMeasuredFromTheEyes() {
        final Optional<ServerView.OnlinePlayer> player = Optional.of(this.server.join("Sam"));
        final FakeCore.Actor actor = this.core.actor("Ada");
        final Optional<PossessTarget> target = Optional.of(new PossessTarget(actor.id.value(), true));
        assertEquals("not measured: the player is not on the server", this.check.reach(Optional.empty(), target));
        assertEquals("not measured: no target was given", this.check.reach(player, Optional.empty()));
        assertEquals("not measured: the target is not loaded", this.check.reach(player, target));
        this.server.load(actor.body, new ServerView.LoadedEntity(
            "minecraft:mannequin", false, false, FakeCore.at(FakeCore.OVERWORLD, 30.0, 40.0)
        ));
        assertEquals("50.0 blocks from the player's eyes to the target's feet", this.check.reach(player, target));
        final UUID cow = UUID.randomUUID();
        this.server.load(cow, new ServerView.LoadedEntity(
            "minecraft:cow", true, false, FakeCore.at(UUID.randomUUID(), 0.0, 0.0)
        ));
        assertEquals("the target is in another world, minecraft:test",
            this.check.reach(player, Optional.of(new PossessTarget(cow, false))));
    }

    @Test
    void anUnknownActorStopsTheOtherRules() {
        final List<Finding> findings = this.check.actor(new ActorId(UUID.randomUUID()), PossessionMode.CONTROL);
        assertBrokenAlone(findings, RefusalRule.ACTOR_NOT_FOUND, "Core answers actor_not_found", true);
        assertTrue(findings.stream().skip(1).allMatch(finding -> finding.result() == Result.NOT_CHECKED
            && finding.seen().equals("nothing to look at: actor_not_found")));
        assertEquals(RefusalRule.POSSESSION_BLOCKED, findings.getLast().rule());
    }

    @Test
    void aLostBodyIsAnnouncedAndNotSwallowed() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.loaded = false;
        this.check.actor(actor.id, PossessionMode.CONTROL);
        assertEquals(List.of(actor.id), this.core.announcedUnbound);
        this.check.actor(actor.id, PossessionMode.CONTROL);
        assertEquals(List.of(actor.id), this.core.announcedUnbound);
    }

    @Test
    void lookingForAnActorsBodySwallowsNoAnnouncementEither() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.loaded = false;
        assertEquals(Optional.empty(), this.check.bodyOf(actor.body));
        assertEquals(List.of(), this.core.announcedUnbound);
        assertEquals("not measured: the target is not loaded", this.check.reach(
            Optional.of(this.server.join("Sam")), Optional.of(new PossessTarget(actor.id.value(), true))));
        assertEquals(List.of(actor.id), this.core.announcedUnbound);
    }

    @Test
    void anActorsBodyIsJudgedAsTheActor() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        actor.sleeping = true;
        this.server.load(actor.body, "minecraft:mannequin", false);
        final List<Finding> findings = this.check.entity(actor.body);
        assertBrokenAlone(findings, RefusalRule.ACTOR_SLEEPING, "asleep", false);
        assertEquals(new Finding(RefusalRule.ENTITY_NOT_FOUND, Result.MET, "a loaded minecraft:mannequin"), findings.getFirst());
        assertEquals(this.check.actor(actor.id, PossessionMode.CONTROL), findings.subList(1, findings.size()));
    }

    @Test
    void aMobLeavesAuthorityAndItsTypeOpen() {
        final UUID cow = UUID.randomUUID();
        this.server.load(cow, "minecraft:cow", true);
        final List<Finding> findings = this.check.entity(cow);
        assertEquals(Optional.empty(), RefusalCheck.refusedBy(findings, PossessionMode.CONTROL));
        assertEquals(List.of(RefusalRule.PLUGIN_NOT_NAMED), RefusalCheck.with(findings, Result.UNKNOWN, PossessionMode.OBSERVE));
        assertEquals(List.of(RefusalRule.PLUGIN_NOT_NAMED, RefusalRule.MOB_CONTROL_UNSUPPORTED),
            RefusalCheck.with(findings, Result.UNKNOWN, PossessionMode.CONTROL));
    }

    @Test
    void eachMobRuleIsFoundAlone() {
        final UUID nowhere = UUID.randomUUID();
        assertBrokenAlone(this.check.entity(nowhere), RefusalRule.ENTITY_NOT_FOUND,
            "no loaded entity has this id, and as an actor's id Core answers actor_not_found", true);
        final UUID boat = UUID.randomUUID();
        this.server.load(boat, "minecraft:oak_boat", false);
        assertBrokenAlone(this.check.entity(boat), RefusalRule.ENTITY_NOT_A_MOB, "minecraft:oak_boat is not a mob", true);
        final UUID horse = UUID.randomUUID();
        this.server.load(horse, new ServerView.LoadedEntity("minecraft:horse", true, true, FakeServerView.ORIGIN));
        assertBrokenAlone(this.check.entity(horse), RefusalRule.MOB_RIDDEN, "a player rides it", true);
        final UUID cod = UUID.randomUUID();
        this.server.load(cod, "minecraft:cod", true);
        final UUID stranger = UUID.randomUUID();
        this.core.possession.possessingMob(stranger, cod, "minecraft:cod", PossessionMode.CONTROL);
        assertBrokenAlone(this.check.entity(cod), RefusalRule.MOB_ALREADY_POSSESSED, "player " + stranger + " controls it", true);
    }

    @Test
    void aRegistryThatIsBeingRestoredIsNamed() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        this.core.initializing = true;
        assertEquals("Core answers registry_initializing",
            this.check.actor(actor.id, PossessionMode.CONTROL).getFirst().seen());
        assertEquals("no loaded entity has this id, and as an actor's id Core answers registry_initializing",
            this.check.entity(actor.id.value()).getFirst().seen());
    }

    @Test
    void whetherThisPluginMayEndAPossessionIsWhatCoreDecides() {
        final PluginKey operator = new PluginKey("epicai-core");
        final FakeCore.Actor owned = this.core.actor("Owned");
        owned.owner = CoreContract.PLUGIN_KEY.value();
        final FakeCore.Actor lent = this.core.actor("Lent");
        lent.delegates = Set.of(CoreContract.PLUGIN_KEY.value());
        final ActorId foreign = this.core.actor("Foreign").id;
        final ActorId mob = new ActorId(UUID.randomUUID());
        final ActorId nothingChosen = new ActorId(new UUID(0L, 0L));
        for (final ActorId actorId : List.of(owned.id, lent.id, foreign, mob, nothingChosen)) {
            for (final PluginKey starter : List.of(CoreContract.PLUGIN_KEY, operator)) {
                final PossessionStatus status = this.core.possession.possessing(
                    UUID.randomUUID(), actorId, starter, PossessionMode.OBSERVE, PossessionState.ACTIVE);
                final boolean judged = this.check.mayEnd(status);
                assertTrue(this.core.possession.ended.isEmpty() || !this.core.possession.ended.contains(status.id()));
                assertEquals(starter.equals(CoreContract.PLUGIN_KEY) || actorId.equals(owned.id) || actorId.equals(lent.id), judged);
                assertEquals(judged, this.core.possession.end(CoreContract.PLUGIN_KEY, status.id()).value().isPresent());
            }
        }
    }

    @Test
    void judgingBeginsAndEndsNothing() {
        final FakeCore.Actor actor = this.core.actor("Ada");
        this.server.load(actor.body, "minecraft:mannequin", false);
        this.check.player(Optional.of(this.server.join("Sam")));
        this.check.actor(actor.id, PossessionMode.CONTROL);
        this.check.entity(actor.body);
        this.check.leftClick();
        assertTrue(this.core.possession.untouched());
    }

    @Test
    void everyRuleSaysWhatWouldSatisfyIt() {
        for (final RefusalRule rule : RefusalRule.values()) {
            assertFalse(rule.satisfiedBy().isBlank(), rule.name());
            assertTrue(rule.stops(PossessionMode.CONTROL), rule.name());
            assertTrue(rule.code().matches("[a-z_]+"), rule.code());
        }
    }
}
