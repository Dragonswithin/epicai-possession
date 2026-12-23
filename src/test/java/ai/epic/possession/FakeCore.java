package ai.epic.possession;

import ai.epic.core.api.ApiOutcome;
import ai.epic.core.api.ApiResult;
import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorActivity;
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
import ai.epic.core.api.actor.ReflexEpisode;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.capability.ActorCapabilitySet;
import ai.epic.core.api.capability.ActorConduct;
import ai.epic.core.api.capability.ActorDamageability;
import ai.epic.core.api.capability.ActorReflexes;
import ai.epic.core.api.capability.ActorRespiration;
import ai.epic.core.api.capability.ActorThreatResponse;
import ai.epic.core.api.capability.CapabilityAvailability;
import ai.epic.core.api.capability.CapabilityService;
import ai.epic.core.api.capability.HungerMode;
import ai.epic.core.api.capability.MobTargeting;
import ai.epic.core.api.mannequin.MannequinPresentation;
import ai.epic.core.api.mannequin.MannequinService;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;

/**
 * A stand-in for Core's {@link EpicAiCoreApi} in tests: the API version, the platform
 * capabilities, a registry of actors and a {@link FakePossession} service, served through
 * dynamic proxies so a test names only the calls the code under test makes. Any other call fails
 * the test with {@link UnsupportedOperationException}, and that includes every call that would
 * change an actor.
 *
 * <p>The registry reads its {@link Actor}s, whose fields a test changes to break one rule at a
 * time; an id it does not know is {@code actor_not_found}, and while {@link #initializing} is set
 * every answer is {@code registry_initializing}. It pages {@code actors().list} in insertion order,
 * as Core pages by stable id, counting the pages read. Like Core it announces a lost body on the
 * first {@code conduct} that finds it gone, unless a snapshot noted the loss before
 * ({@link #announcedUnbound}). Public for the tests in {@code ai.epic.possession.tools}.
 * Single-threaded test use only.</p>
 */
public final class FakeCore {
    /** The world most test actors and callers stand in. */
    public static final UUID OVERWORLD = UUID.fromString("00000000-0000-0000-0000-00000000000a");

    /** Core's possession service. */
    public final FakePossession possession = new FakePossession();
    /** The actors whose lost body was announced to every plugin, in order. */
    public final List<ActorId> announcedUnbound = new ArrayList<>();
    /** Whether the registry is still being restored after a server start. */
    public boolean initializing;
    private ApiVersion apiVersion = new ApiVersion(3, 0);
    private final Set<ActorCapability> platformCapabilities = EnumSet.noneOf(ActorCapability.class);
    private final List<Actor> actors = new ArrayList<>();
    private int pagesRead;
    private int activitiesRead;

    /**
     * One registered actor and what Core reports about it. As made, no rule keeps it from being
     * controlled except that it belongs to another plugin, {@code test}.
     */
    public static final class Actor {
        /** Its stable id. */
        public final ActorId id = new ActorId(UUID.randomUUID());
        /** The entity UUID of its body. */
        public final UUID body = UUID.randomUUID();
        /** The plugin that owns it. */
        public String owner = "test";
        /** The plugins its owner lets control it. */
        public Set<String> delegates = Set.of();
        /** Its lifecycle state while it has a body. */
        public ActorLifecycleState state = ActorLifecycleState.ACTIVE;
        /** Whether its body is loaded. */
        public boolean loaded = true;
        /** What its kind can do. */
        public Set<ActorCapability> supports = Set.of(ActorCapability.PLAYER_POSSESSION, ActorCapability.PLAYER_CONTROL);
        /** Whether its owner allows possession. */
        public boolean possessable = true;
        /** Whether it is in bed. */
        public boolean sleeping;
        /** The reflex that runs, if one does. */
        public Optional<ReflexEpisode> reflex = Optional.empty();
        /** The name its body shows. */
        public String name = "Ada";
        /** Where it was last. */
        public Optional<WorldPosition> position = Optional.of(at(OVERWORLD, 0.0, 0.0));
        private boolean notedLoaded = true;

        private ActorLifecycleState lifecycle() {
            return this.loaded ? this.state : ActorLifecycleState.UNBOUND;
        }
    }

    /** Creates a Core without actors, whose possession service knows who has a say over those it gets. */
    public FakeCore() {
        this.possession.authority = (plugin, actorId) -> this.actors.stream().anyMatch(actor -> actor.id.equals(actorId)
            && (actor.owner.equals(plugin.value()) || actor.delegates.contains(plugin.value())));
    }

    /** Sets the API version Core serves; 3.0 unless a test says otherwise. */
    public FakeCore apiVersion(final ApiVersion version) {
        this.apiVersion = version;
        return this;
    }

    /** Makes Core advertise a platform capability. */
    public FakeCore advertise(final ActorCapability capability) {
        this.platformCapabilities.add(capability);
        return this;
    }

    /** Registers an actor whose body shows this name. */
    public Actor actor(final String name) {
        final Actor actor = new Actor();
        actor.name = name;
        this.actors.add(actor);
        return actor;
    }

    /**
     * Registers an actor with a last known position, or none.
     *
     * @return its id
     */
    ActorId addActor(final Optional<WorldPosition> lastPosition) {
        final Actor actor = this.actor("Ada");
        actor.position = lastPosition;
        return actor.id;
    }

    int pagesRead() {
        return this.pagesRead;
    }

    /** How often an actor's activity was asked for, the one read that is dear to Core. */
    public int activitiesRead() {
        return this.activitiesRead;
    }

    /** A position in a world, at height 64. */
    public static WorldPosition at(final UUID worldId, final double x, final double z) {
        return new WorldPosition(worldId, "minecraft:test", x, 64.0, z, 0.0F, 0.0F);
    }

    /** The API service as Core registers it. */
    public EpicAiCoreApi api() {
        final ActorService actorService = proxy(ActorService.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "snapshot" -> this.read((ActorId) arguments[0], FakeCore::snapshot);
                case "byProviderKey" -> this.byProviderKey((ActorProviderKey) arguments[0]);
                case "conduct" -> this.read((ActorId) arguments[0], this::conduct);
                case "activity" -> this.read((ActorId) arguments[0], this::activity);
                case "list" -> this.page(optional(arguments[0]), (Integer) arguments[1]);
                default -> throw new UnsupportedOperationException(method.getName());
            });
        final CapabilityService capabilityService = proxy(CapabilityService.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "platformCapabilities" -> Set.copyOf(this.platformCapabilities);
                case "availability" -> this.read((ActorId) arguments[0],
                    actor -> availability(actor, (ActorCapability) arguments[1]));
                default -> throw new UnsupportedOperationException(method.getName());
            });
        final MannequinService mannequinService = proxy(MannequinService.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "presentation" -> this.read((ActorId) arguments[0], FakeCore::presentation);
                default -> throw new UnsupportedOperationException(method.getName());
            });
        return proxy(EpicAiCoreApi.class, (proxy, method, arguments) ->
            switch (method.getName()) {
                case "apiVersion" -> this.apiVersion;
                case "actors" -> actorService;
                case "capabilities" -> capabilityService;
                case "mannequins" -> mannequinService;
                case "possession" -> this.possession;
                default -> throw new UnsupportedOperationException(method.getName());
            });
    }

    private <T> ApiResult<T> read(final ActorId actorId, final Function<Actor, ApiResult<T>> answer) {
        if (this.initializing) {
            return restoring();
        }
        return this.actors.stream().filter(actor -> actor.id.equals(actorId)).findFirst().map(answer)
            .orElseGet(() -> ApiResult.failure(ApiOutcome.NOT_FOUND, "actor_not_found", "no such actor"));
    }

    private static <T> ApiResult<T> restoring() {
        return ApiResult.failure(ApiOutcome.UNAVAILABLE, "registry_initializing", "the registry is being restored");
    }

    /** Like Core, takes note of whether the body is there without announcing a loss. */
    private static ApiResult<ActorSnapshot> snapshot(final Actor actor) {
        actor.notedLoaded = actor.loaded;
        return ApiResult.success(new ActorSnapshot(
            actor.id, ActorKind.MANNEQUIN, ActorProviderKey.paperMannequin(actor.body),
            new OwnerKey(actor.owner, actor.id.toString()), actor.delegates, actor.lifecycle(), profile(),
            new ActorCapabilitySet(actor.supports), ActorChunkResidencyPolicy.PLAYER_LOADED_ONLY,
            actor.position, actor.loaded, Instant.EPOCH
        ));
    }

    private ApiResult<ActorSnapshot> byProviderKey(final ActorProviderKey key) {
        return this.read(this.actors.stream().filter(actor -> ActorProviderKey.paperMannequin(actor.body).equals(key))
            .map(actor -> actor.id).findFirst().orElseGet(() -> new ActorId(UUID.randomUUID())), FakeCore::snapshot);
    }

    /** Like Core, announces a lost body if nothing has taken note of the loss yet. */
    private ApiResult<ActorConduct> conduct(final Actor actor) {
        if (!actor.loaded) {
            if (actor.notedLoaded) {
                actor.notedLoaded = false;
                this.announcedUnbound.add(actor.id);
            }
            return ApiResult.failure(ApiOutcome.UNAVAILABLE, "actor_unbound", "the actor has no body");
        }
        return ApiResult.success(new ActorConduct(
            false, ActorDamageability.ALL, ActorReflexes.ALL, ActorThreatResponse.DEFAULT, HungerMode.STATIC,
            actor.possessable, MobTargeting.IGNORED
        ));
    }

    private ApiResult<ActorActivity> activity(final Actor actor) {
        this.activitiesRead++;
        actor.notedLoaded = actor.loaded;
        return ApiResult.success(new ActorActivity(
            actor.id, Optional.empty(), Optional.empty(), Optional.empty(), Optional.empty(), actor.sleeping,
            Optional.empty(), false, actor.reflex, Optional.empty(), Optional.empty(), Optional.empty(), List.of(),
            Optional.empty(), 1L, Instant.EPOCH
        ));
    }

    private static ApiResult<CapabilityAvailability> availability(final Actor actor, final ActorCapability capability) {
        final boolean supported = actor.supports.contains(capability);
        final boolean available = supported && actor.notedLoaded;
        return ApiResult.success(new CapabilityAvailability(capability, supported, available,
            available ? "available" : supported ? "actor_unbound" : "unsupported", Instant.EPOCH));
    }

    private static ApiResult<MannequinPresentation> presentation(final Actor actor) {
        actor.notedLoaded = actor.loaded;
        return actor.loaded
            ? ApiResult.success(new MannequinPresentation(actor.name, Optional.empty(), Optional.empty(), Optional.empty(),
                true, Optional.empty(), Optional.empty(), Optional.empty()))
            : ApiResult.failure(ApiOutcome.UNAVAILABLE, "mannequin_unbound", "the actor has no body");
    }

    private ApiResult<ActorPage> page(final Optional<ActorId> afterExclusive, final int maxResults) {
        if (this.initializing) {
            return restoring();
        }
        this.pagesRead++;
        int start = 0;
        if (afterExclusive.isPresent()) {
            while (start < this.actors.size() && !this.actors.get(start).id.equals(afterExclusive.get())) {
                start++;
            }
            start++;
        }
        final int end = Math.min(this.actors.size(), start + maxResults);
        final List<ActorSummary> page = start >= end ? List.of()
            : this.actors.subList(start, end).stream().map(FakeCore::summary).toList();
        final Optional<ActorId> next = end < this.actors.size()
            ? Optional.of(this.actors.get(end - 1).id)
            : Optional.empty();
        return ApiResult.success(new ActorPage(page, next));
    }

    private static ActorSummary summary(final Actor actor) {
        return new ActorSummary(
            actor.id, ActorKind.MANNEQUIN, new OwnerKey(actor.owner, actor.id.toString()), actor.lifecycle(),
            ActorChunkResidencyPolicy.PLAYER_LOADED_ONLY, actor.position, Instant.EPOCH
        );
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
