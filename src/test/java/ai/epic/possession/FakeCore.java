package ai.epic.possession;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorChunkResidencyPolicy;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorKind;
import ai.epic.core.api.actor.ActorLifecycleState;
import ai.epic.core.api.actor.ActorPage;
import ai.epic.core.api.actor.ActorPhysicalProfile;
import ai.epic.core.api.actor.ActorProviderKey;
import ai.epic.core.api.actor.ActorService;
import ai.epic.core.api.actor.ActorSnapshot;
import ai.epic.core.api.actor.ActorSummary;
import ai.epic.core.api.actor.OwnerKey;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.capability.ActorCapabilitySet;
import ai.epic.core.api.capability.ActorRespiration;
import ai.epic.core.api.capability.CapabilityService;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * A stand-in for Core's {@link EpicAiCoreApi} in tests: the API version, the platform
 * capabilities, a registry of actors and a {@link FakePossession} service, served through
 * dynamic proxies so a test names only the calls the code under test makes. Any other call fails
 * the test with {@link UnsupportedOperationException}.
 *
 * <p>The registry answers {@code actors().snapshot} for its actors (others are
 * {@code NOT_FOUND}) and pages {@code actors().list} in insertion order, as Core pages by stable
 * id, counting the pages read. Single-threaded test use only.</p>
 */
final class FakeCore {
    /** The world most test actors and callers stand in. */
    static final UUID OVERWORLD = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    final FakePossession possession = new FakePossession();
    private ApiVersion apiVersion = new ApiVersion(3, 0);
    private final Set<ActorCapability> platformCapabilities = EnumSet.noneOf(ActorCapability.class);
    private final List<ActorSummary> actors = new ArrayList<>();
    private int pagesRead;

    FakeCore apiVersion(final ApiVersion version) {
        this.apiVersion = version;
        return this;
    }

    FakeCore advertise(final ActorCapability capability) {
        this.platformCapabilities.add(capability);
        return this;
    }

    /**
     * Registers an actor with a last known position, or none.
     *
     * @return its id
     */
    ActorId addActor(final Optional<WorldPosition> lastPosition) {
        final ActorId actorId = new ActorId(UUID.randomUUID());
        this.actors.add(new ActorSummary(
            actorId, ActorKind.MANNEQUIN, new OwnerKey("test", actorId.toString()),
            ActorLifecycleState.ACTIVE, ActorChunkResidencyPolicy.PLAYER_LOADED_ONLY,
            lastPosition, Instant.EPOCH
        ));
        return actorId;
    }

    int pagesRead() {
        return this.pagesRead;
    }

    static WorldPosition at(final UUID worldId, final double x, final double z) {
        return new WorldPosition(worldId, "minecraft:test", x, 64.0, z, 0.0F, 0.0F);
    }

    EpicAiCoreApi api() {
        final ActorService actorService = proxy(ActorService.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "snapshot" -> this.snapshot((ActorId) arguments[0]);
                case "list" -> this.page(optional(arguments[0]), (Integer) arguments[1]);
                default -> throw new UnsupportedOperationException(method.getName());
            });
        final CapabilityService capabilityService = proxy(CapabilityService.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "platformCapabilities" -> Set.copyOf(this.platformCapabilities);
                default -> throw new UnsupportedOperationException(method.getName());
            });
        return proxy(EpicAiCoreApi.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "apiVersion" -> this.apiVersion;
                case "actors" -> actorService;
                case "capabilities" -> capabilityService;
                case "possession" -> this.possession;
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    private ApiResult<ActorSnapshot> snapshot(final ActorId actorId) {
        return this.actors.stream()
            .filter(summary -> summary.actorId().equals(actorId))
            .findFirst()
            .map(summary -> ApiResult.success(new ActorSnapshot(
                summary.actorId(), summary.kind(),
                new ActorProviderKey("test-provider", summary.actorId().toString()),
                summary.ownerKey(), Set.of(), summary.lifecycleState(), profile(),
                new ActorCapabilitySet(Set.of()), summary.chunkResidencyPolicy(),
                summary.lastPosition(), true, Instant.EPOCH
            )))
            .orElseGet(() -> ApiResult.failure(ApiOutcome.NOT_FOUND, "actor_not_found", "no such actor"));
    }

    private ApiResult<ActorPage> page(final Optional<ActorId> afterExclusive, final int maxResults) {
        this.pagesRead++;
        int start = 0;
        if (afterExclusive.isPresent()) {
            while (start < this.actors.size()
                && !this.actors.get(start).actorId().equals(afterExclusive.get())) {
                start++;
            }
            start++;
        }
        final int end = Math.min(this.actors.size(), start + maxResults);
        final List<ActorSummary> page = start >= end ? List.of() : List.copyOf(this.actors.subList(start, end));
        final Optional<ActorId> next = end < this.actors.size()
            ? Optional.of(this.actors.get(end - 1).actorId())
            : Optional.empty();
        return ApiResult.success(new ActorPage(page, next));
    }

    private static ActorPhysicalProfile profile() {
        return new ActorPhysicalProfile(
            1, 0.6, 1.8, 1.5, 1.62, 0.6, 0.1, 0.13, 0.02, 0.026, 0.003, 0.42, 3.0, true,
            new ActorCapabilitySet(Set.of()), ActorRespiration.AIR_BREATHING
        );
    }

    @SuppressWarnings("unchecked")
    private static Optional<ActorId> optional(final Object value) {
        return (Optional<ActorId>) value;
    }

    private static <T> T proxy(final Class<T> type, final InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler));
    }
}
