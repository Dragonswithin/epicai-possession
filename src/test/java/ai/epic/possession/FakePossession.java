package ai.epic.possession;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.PluginKey;
import ai.epic.core.api.actor.ActorId;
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
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A stand-in for Core's {@link PossessionService} in tests. It records every begin, entity begin,
 * choose and end, answers all three starts from one queue of scripted results (accepting with a fresh id when
 * the queue is empty), keeps each player's current possession and every possession's retained
 * status, and accepts an end unless {@link #refuseEnd} is set. Single-threaded test use only.
 */
final class FakePossession implements PossessionService {
    final List<PossessionRequest> requests = new ArrayList<>();
    final List<EntityPossessionRequest> entityRequests = new ArrayList<>();
    final List<ChooseRequest> chooseRequests = new ArrayList<>();
    final List<PossessionId> ended = new ArrayList<>();
    final Deque<ApiResult<PossessionId>> beginResults = new ArrayDeque<>();
    final Map<UUID, PossessionStatus> current = new HashMap<>();
    final Map<PossessionId, PossessionStatus> retained = new HashMap<>();
    Optional<ApiResult<PossessionStatus>> refuseEnd = Optional.empty();

    /** Makes a player possess an actor, as the given plugin, in the given state. */
    PossessionStatus possessing(
        final UUID playerId,
        final ActorId actorId,
        final PluginKey submitter,
        final PossessionMode mode,
        final PossessionState state
    ) {
        final PossessionStatus status = new PossessionStatus(
            PossessionId.random(), playerId, actorId, submitter, mode, state,
            Optional.empty(), state.name().toLowerCase(java.util.Locale.ROOT), Instant.EPOCH, Optional.empty()
        );
        this.current.put(playerId, status);
        this.retained.put(status.id(), status);
        return status;
    }

    /** Makes a player possess a vanilla mob, as Core reports one: the entity UUID as actor id. */
    PossessionStatus possessingMob(
        final UUID playerId,
        final UUID entityId,
        final String type,
        final PossessionMode mode
    ) {
        final PossessionStatus status = new PossessionStatus(
            PossessionId.random(), playerId, new ActorId(entityId), CoreContract.PLUGIN_KEY, mode,
            PossessionState.ACTIVE, Optional.empty(), "active", Instant.EPOCH,
            Optional.of(new PossessedMob(entityId, type))
        );
        this.current.put(playerId, status);
        this.retained.put(status.id(), status);
        return status;
    }

    /** Ends a possession as Core does: state ENDED, the reason, and Core's detail code. */
    PossessionStatus ended(final PossessionStatus status, final PossessionEndReason reason, final String detail) {
        final PossessionStatus ended = new PossessionStatus(
            status.id(), status.playerId(), status.actorId(), status.submitter(), status.mode(),
            PossessionState.ENDED, Optional.of(reason), detail, Instant.EPOCH, Optional.empty()
        );
        this.current.remove(status.playerId());
        this.retained.put(status.id(), ended);
        return ended;
    }

    static <T> ApiResult<T> refusal(final ApiOutcome outcome, final String code) {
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
        if (this.refuseEnd.isPresent()) {
            return this.refuseEnd.get();
        }
        final PossessionStatus status = this.retained.get(possessionId);
        return status == null
            ? refusal(ApiOutcome.NOT_FOUND, "possession_not_found")
            : ApiResult.accepted(status);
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
}
