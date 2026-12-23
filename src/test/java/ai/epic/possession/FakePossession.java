package ai.epic.possession;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.event.CoreEvent;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.event.CoreEventListener;
import ai.epic.core.api.possession.ChooseRequest;
import ai.epic.core.api.possession.EntityPossessionRequest;
import ai.epic.core.api.possession.PossessedMob;
import ai.epic.core.api.possession.PossessionEndReason;
import ai.epic.core.api.possession.PossessionId;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionRequest;
import ai.epic.core.api.possession.PossessionService;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

/**
 * A stand-in for Core's {@link PossessionService} in tests. It records every begin, entity begin,
 * choose and end, answers all three starts from one queue of scripted results (accepting with a fresh id when
 * the queue is empty), and keeps each player's current possession and every possession's retained
 * status.
 *
 * <p>An end works as in Core: only for the plugin that started the possession or one with
 * {@link #authority} over the actor, within the call, and told to the {@link #listeners} before it
 * answers. {@link #returnFails} leaves the player unconfirmed, and {@link #scriptedEnd} answers
 * without ending anything. {@link #event} makes the event Core would publish about a possession.
 * Public for the tests in {@code ai.epic.possession.tools}. Single-threaded test use only.</p>
 */
public final class FakePossession implements PossessionService {
    final List<PossessionRequest> requests = new ArrayList<>();
    final List<EntityPossessionRequest> entityRequests = new ArrayList<>();
    final List<ChooseRequest> chooseRequests = new ArrayList<>();
    /** The possessions Core was asked to end, in order, whatever it answered. */
    public final List<PossessionId> ended = new ArrayList<>();
    /** Who hears of ends, as the subscribers to Core's events do. */
    public final List<CoreEventListener> listeners = new ArrayList<>();
    /** Whether a plugin owns an actor or may control it. {@link FakeCore} answers for its actors. */
    BiPredicate<PluginKey, ActorId> authority = (plugin, actorId) -> false;
    /** Whether Core fails to confirm players back when a possession ends. */
    public boolean returnFails;
    /** What the next requests to begin are answered, in order. */
    public final Deque<ApiResult<PossessionId>> beginResults = new ArrayDeque<>();
    final Map<UUID, PossessionStatus> current = new HashMap<>();
    final Map<PossessionId, PossessionStatus> retained = new HashMap<>();
    /** Answers every request to end instead, and ends nothing. */
    public Optional<Supplier<ApiResult<PossessionStatus>>> scriptedEnd = Optional.empty();

    /** Whether anything was asked of Core that begins or ends a possession. */
    public boolean untouched() {
        return this.requests.isEmpty() && this.entityRequests.isEmpty() && this.chooseRequests.isEmpty() && this.ended.isEmpty();
    }

    /** Core's event about a possession. */
    public static CoreEvent event(final PossessionId id, final String code, final Instant at) {
        return new CoreEvent(1L, CoreEventKind.POSSESSION, Optional.empty(), Optional.of(id.value().toString()), code, 1L, at,
            Optional.empty(), CoreEvent.UNKNOWN_BOOT);
    }

    /** Makes a player possess an actor, as the given plugin, in the given state. */
    public PossessionStatus possessing(
        final UUID playerId,
        final ActorId actorId,
        final PluginKey submitter,
        final PossessionMode mode,
        final PossessionState state
    ) {
        final PossessionStatus status = new PossessionStatus(
            PossessionId.random(), playerId, actorId, submitter, mode, state,
            Optional.empty(), state.name().toLowerCase(Locale.ROOT), Instant.EPOCH, Optional.empty()
        );
        this.current.put(playerId, status);
        this.retained.put(status.id(), status);
        return status;
    }

    /** Makes a player possess a vanilla mob, as Core reports one: the entity UUID as actor id. */
    public PossessionStatus possessingMob(
        final UUID playerId,
        final UUID entityId,
        final String type,
        final PossessionMode mode
    ) {
        return this.possessingMob(playerId, entityId, type, mode, PossessionState.ACTIVE);
    }

    /** As {@link #possessingMob(UUID, UUID, String, PossessionMode)}, in the given state. */
    public PossessionStatus possessingMob(
        final UUID playerId,
        final UUID entityId,
        final String type,
        final PossessionMode mode,
        final PossessionState state
    ) {
        final PossessionStatus status = new PossessionStatus(
            PossessionId.random(), playerId, new ActorId(entityId), CoreContract.PLUGIN_KEY, mode,
            state, Optional.empty(), state.name().toLowerCase(Locale.ROOT), Instant.EPOCH,
            Optional.of(new PossessedMob(entityId, type))
        );
        this.current.put(playerId, status);
        this.retained.put(status.id(), status);
        return status;
    }

    /** Lets a choosing player pick an actor: the same possession, now of that actor. */
    public PossessionStatus picked(final PossessionStatus choosing, final ActorId actorId) {
        final PossessionStatus status = new PossessionStatus(
            choosing.id(), choosing.playerId(), actorId, choosing.submitter(), choosing.mode(), PossessionState.ACTIVE,
            Optional.empty(), "active", Instant.EPOCH, Optional.empty()
        );
        this.current.put(status.playerId(), status);
        this.retained.put(status.id(), status);
        return status;
    }

    /** Ends a possession as Core does: state ENDED, the reason, and Core's detail code. */
    PossessionStatus ended(final PossessionStatus status, final PossessionEndReason reason, final String detail) {
        final PossessionStatus ended = new PossessionStatus(
            status.id(), status.playerId(), status.actorId(), status.submitter(), status.mode(),
            PossessionState.ENDED, Optional.of(reason), detail, Instant.EPOCH, status.mob()
        );
        this.current.remove(status.playerId());
        this.retained.put(status.id(), ended);
        return ended;
    }

    /** Ends a possession whose player Core could not confirm back: no longer found by player, and ENDING. */
    public PossessionStatus returnPending(final PossessionStatus status) {
        final PossessionStatus pending = new PossessionStatus(
            status.id(), status.playerId(), status.actorId(), status.submitter(), status.mode(), PossessionState.ENDING,
            Optional.empty(), "return_pending_destination_unavailable", Instant.EPOCH, status.mob()
        );
        this.current.remove(status.playerId());
        this.retained.put(status.id(), pending);
        return pending;
    }

    /** A refusal of Core's, with a scripted message. */
    public static <T> ApiResult<T> refusal(final ApiOutcome outcome, final String code) {
        return ApiResult.failure(outcome, code, "scripted refusal");
    }

    @Override
    public ApiResult<PossessionId> begin(final PossessionRequest request) {
        this.requests.add(request);
        final ApiResult<PossessionId> scripted = this.beginResults.poll();
        return scripted != null ? scripted : ApiResult.accepted(PossessionId.random());
    }

    @Override
    public ApiResult<PossessionId> beginEntity(final EntityPossessionRequest request) {
        this.entityRequests.add(request);
        final ApiResult<PossessionId> scripted = this.beginResults.poll();
        return scripted != null ? scripted : ApiResult.accepted(PossessionId.random());
    }

    @Override
    public ApiResult<PossessionId> choose(final ChooseRequest request) {
        this.chooseRequests.add(request);
        final ApiResult<PossessionId> scripted = this.beginResults.poll();
        return scripted != null ? scripted : ApiResult.accepted(PossessionId.random());
    }

    @Override
    public ApiResult<PossessionStatus> end(final PluginKey submitter, final PossessionId possessionId) {
        this.ended.add(possessionId);
        if (this.scriptedEnd.isPresent()) {
            return this.scriptedEnd.get().get();
        }
        final PossessionStatus status = this.retained.get(possessionId);
        if (status == null) {
            return refusal(ApiOutcome.NOT_FOUND, "possession_not_found");
        }
        if (this.current.get(status.playerId()) != status) {
            return ApiResult.success(status);
        }
        if (!status.submitter().equals(submitter) && !this.authority.test(submitter, status.actorId())) {
            return refusal(ApiOutcome.UNAUTHORIZED, "not_authorized");
        }
        final PossessionStatus over = this.returnFails ? this.returnPending(status)
            : this.ended(status, PossessionEndReason.RELEASED, "released");
        final CoreEvent event = event(possessionId,
            "possession_" + (this.returnFails ? "" : "ended_") + over.detailCode(), Instant.EPOCH);
        this.listeners.forEach(listener -> listener.onCoreEvent(event));
        return ApiResult.success(over);
    }

    @Override
    public ApiResult<PossessionStatus> status(final PossessionId possessionId) {
        final PossessionStatus status = this.retained.get(possessionId);
        return status == null ? refusal(ApiOutcome.NOT_FOUND, "possession_not_found") : ApiResult.success(status);
    }

    @Override
    public ApiResult<PossessionStatus> byPlayer(final UUID playerId) {
        final PossessionStatus status = this.current.get(playerId);
        return status == null ? refusal(ApiOutcome.NOT_FOUND, "not_possessing") : ApiResult.success(status);
    }

    @Override
    public ApiResult<PossessionStatus> byActor(final ActorId actorId) {
        return this.current.values().stream().filter(status -> status.actorId().equals(actorId)).findFirst()
            .map(ApiResult::success)
            .orElseGet(() -> refusal(ApiOutcome.NOT_FOUND, "not_possessed"));
    }

    @Override
    public ApiResult<PossessionStatus> byEntity(final UUID entityId) {
        return this.byActor(new ActorId(entityId));
    }
}
