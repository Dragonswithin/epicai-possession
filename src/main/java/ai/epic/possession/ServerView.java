package ai.epic.possession;

import ai.epic.core.api.WorldPosition;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * What only Paper knows about players and entities, for {@link RefusalCheck} and the AI tools
 * ({@code ai.epic.possession.tools.PossessionTools}). The Paper bootstrap implements it
 * ({@code ai.epic.possession.paper.PaperServerView}).
 *
 * <p>Every method looks up what is loaded or cached already. None loads a chunk or a player's file,
 * and none asks Mojang about a name. Server thread only.</p>
 */
public interface ServerView {
    /**
     * A player who is on the server.
     *
     * @param id the player's UUID
     * @param name the player's name
     * @param dead whether the player has died and not respawned
     * @param mayPossess whether the player holds {@link PossessCommands#PERMISSION}
     * @param eyes where the player's eyes are, from which a left-click is measured
     */
    record OnlinePlayer(UUID id, String name, boolean dead, boolean mayPossess, WorldPosition eyes) {
    }

    /**
     * A living or other entity that is loaded.
     *
     * @param type its entity type key, such as {@code minecraft:cow}
     * @param mob whether it is a mob, the only entities Core can possess besides its actors' bodies
     * @param riddenByPlayer whether a player sits on it
     * @param position where its feet are
     */
    record LoadedEntity(String type, boolean mob, boolean riddenByPlayer, WorldPosition position) {
    }

    /**
     * Everyone who is on the server.
     *
     * @return the players, in no particular order
     */
    List<OnlinePlayer> players();

    /**
     * One player who is on the server.
     *
     * @param nameOrId the player's name, in any case, or UUID
     * @return the player, or empty when nobody on the server has either
     */
    default Optional<OnlinePlayer> player(final String nameOrId) {
        return this.players().stream()
            .filter(player -> player.name().equalsIgnoreCase(nameOrId)
                || player.id().toString().equalsIgnoreCase(nameOrId))
            .findFirst();
    }

    /**
     * The UUID of a player the server remembers by name, online or not.
     *
     * @param name the name
     * @return the UUID, or empty when the server's own cache does not know the name
     */
    Optional<UUID> cachedPlayer(String name);

    /**
     * A loaded entity.
     *
     * @param id its UUID
     * @return it, or empty when no loaded entity has this UUID
     */
    Optional<LoadedEntity> entity(UUID id);

    /**
     * What tells whether the server keeps a loaded mob while no player is near it.
     *
     * @param id its UUID
     * @return its traits, or empty when no loaded mob has this UUID
     */
    Optional<MobTraits> traits(UUID id);
}
