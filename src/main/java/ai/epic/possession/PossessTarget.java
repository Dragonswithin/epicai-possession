package ai.epic.possession;

import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.capability.ActorCapability;
import ai.epic.core.api.capability.CapabilityService;
import java.util.Optional;
import java.util.UUID;

/**
 * What the id in {@code /possess <id>} names. {@link PossessCommands} acts on it and the AI tools
 * explain it, so both must read an id the same way. Immutable.
 *
 * <p>Whether an actor has the id is asked as a capability, which every registered actor answers,
 * and not as a snapshot: on the server thread a snapshot takes note of a body that is gone without
 * Core announcing it, and the plugins waiting for that announcement would miss it.</p>
 *
 * @param id the UUID that was given
 * @param actor whether Core's registry knows it as an actor's id; any other id is taken as an
 *     entity's, which Core resolves to the actor whose body it is or to a vanilla mob
 */
public record PossessTarget(UUID id, boolean actor) {
    /**
     * Reads an id.
     *
     * @param capabilities Core's capability service
     * @param argument the text given as an id
     * @return what it names, or empty when it is not a UUID
     */
    public static Optional<PossessTarget> of(final CapabilityService capabilities, final String argument) {
        final UUID id;
        try {
            id = UUID.fromString(argument);
        } catch (final IllegalArgumentException notUuid) {
            return Optional.empty();
        }
        return Optional.of(new PossessTarget(id,
            capabilities.availability(new ActorId(id), ActorCapability.PLAYER_POSSESSION).value().isPresent()));
    }
}
