package ai.epic.possession;

import ai.epic.core.api.WorldPosition;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * A stand-in for the Paper side of {@link ServerView} in tests: the players and entities a test put
 * there, all at {@link #ORIGIN} unless the test says otherwise, the {@link MobTraits} it gave a mob,
 * and the names the server remembers of players who left. Public for the tests in
 * {@code ai.epic.possession.tools}. Single-threaded test use only.
 */
public final class FakeServerView implements ServerView {
    /** Where players and entities are. */
    public static final WorldPosition ORIGIN = FakeCore.at(FakeCore.OVERWORLD, 0.0, 0.0);

    private final List<OnlinePlayer> players = new ArrayList<>();
    private final Map<UUID, LoadedEntity> entities = new HashMap<>();
    private final Map<UUID, MobTraits> traits = new HashMap<>();
    private final Map<String, UUID> remembered = new HashMap<>();

    /** Lets a living player with the command's permission join. */
    public OnlinePlayer join(final String name) {
        return this.join(name, false, true);
    }

    /** Lets a player join, dead or alive, with or without the command's permission. */
    public OnlinePlayer join(final String name, final boolean dead, final boolean mayPossess) {
        final OnlinePlayer player = new OnlinePlayer(UUID.randomUUID(), name, dead, mayPossess, ORIGIN);
        this.players.add(player);
        return player;
    }

    /** Makes a player leave; the server remembers the name. */
    public void leave(final OnlinePlayer player) {
        this.players.remove(player);
        this.remembered.put(player.name(), player.id());
    }

    /** Loads an entity that no player rides. */
    public void load(final UUID id, final String type, final boolean mob) {
        this.load(id, new LoadedEntity(type, mob, false, ORIGIN));
    }

    /** Loads an entity under a UUID. */
    public void load(final UUID id, final LoadedEntity entity) {
        this.entities.put(id, entity);
    }

    /** Gives a mob what tells whether the server keeps it, or replaces it. */
    public void traits(final UUID id, final MobTraits found) {
        this.traits.put(id, found);
    }

    @Override
    public List<OnlinePlayer> players() {
        return List.copyOf(this.players);
    }

    @Override
    public Optional<UUID> cachedPlayer(final String name) {
        return Optional.ofNullable(this.remembered.get(name));
    }

    @Override
    public Optional<LoadedEntity> entity(final UUID id) {
        return Optional.ofNullable(this.entities.get(id));
    }

    @Override
    public Optional<MobTraits> traits(final UUID id) {
        return Optional.ofNullable(this.traits.get(id));
    }
}
