package ai.epic.possession;

import ai.epic.core.api.WorldPosition;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * Who issued a {@code /possess} command, in Core API terms only: the Paper bootstrap translates
 * its command sender into this record so {@link PossessCommands} never sees a Paper type.
 *
 * @param playerId the issuing player's UUID, or empty for the console or another non-player sender
 * @param position the issuing player's current position, or empty when the sender has none
 * @param mayChangeWorld whether the sender holds {@code epicaipossession.possess.world}, which
 *     lets a possession's keys change the world through the actor (Core's
 *     {@code allowWorldActions})
 */
public record CommandCaller(Optional<UUID> playerId, Optional<WorldPosition> position, boolean mayChangeWorld) {
    /** Validates that only a player carries a position. */
    public CommandCaller {
        Objects.requireNonNull(playerId, "playerId");
        Objects.requireNonNull(position, "position");
        if (playerId.isEmpty() && position.isPresent()) {
            throw new IllegalArgumentException("only a player caller carries a position");
        }
    }

    /**
     * The console or any other sender that is not a player.
     *
     * @return a caller with neither player id nor position
     */
    public static CommandCaller nonPlayer() {
        return new CommandCaller(Optional.empty(), Optional.empty(), false);
    }

    /**
     * A player at a position.
     *
     * @param playerId the player's UUID
     * @param position where the player stands
     * @param mayChangeWorld whether the player may let a possession change the world
     * @return the caller
     */
    public static CommandCaller player(final UUID playerId, final WorldPosition position, final boolean mayChangeWorld) {
        return new CommandCaller(Optional.of(playerId), Optional.of(position), mayChangeWorld);
    }
}
