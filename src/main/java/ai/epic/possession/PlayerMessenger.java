package ai.epic.possession;

import java.util.UUID;

/**
 * Sends one line of text to an online player. The Paper bootstrap implements it, so owners
 * free of Paper, such as {@link PossessionNotices}, can reach a player by UUID; a player who is
 * not online receives nothing. Server thread only.
 */
@FunctionalInterface
public interface PlayerMessenger {
    /**
     * Sends a line to a player if they are online.
     *
     * @param playerId the player
     * @param line the text
     */
    void send(UUID playerId, String line);
}
