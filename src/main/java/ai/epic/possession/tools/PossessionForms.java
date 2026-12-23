package ai.epic.possession.tools;

import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.WorldPosition;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorSnapshot;
import ai.epic.core.api.mannequin.MannequinPresentation;
import ai.epic.core.api.possession.PossessionStatus;
import ai.epic.possession.PossessionOverview;
import ai.epic.possession.RefusalCheck;
import ai.epic.possession.ServerView;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The JSON form of what the answers of the AI tools name: a player, an actor and a possession.
 * {@link PossessionTools} and {@link ReleaseChange} share it, so that a possession reads the same in
 * {@code status}, in a plan and after the change.
 *
 * <p>Asking for an actor's name or kind can be the first read that finds its body gone. Core announces
 * that only through a read of the conduct, which therefore goes first here ({@link RefusalCheck#snapshot}).
 * Reads only and keeps nothing. Server thread only.</p>
 */
final class PossessionForms {
    private final EpicAiCoreApi core;
    private final ServerView server;
    private final RefusalCheck check;

    /**
     * Creates the forms.
     *
     * @param core the API service Core registered
     * @param server names the players
     * @param check reads an actor without hiding that its body is gone
     */
    PossessionForms(final EpicAiCoreApi core, final ServerView server, final RefusalCheck check) {
        this.core = core;
        this.server = server;
        this.check = check;
    }

    /** A possession under its id, with nothing that moves by itself, so that a plan can rest on it. */
    Map<String, Object> possession(final PossessionStatus status) {
        final Map<String, Object> form = ToolJson.object(
            "id", status.id().toString(),
            "player", this.player(Optional.of(status.playerId()), null),
            "mode", PossessionOverview.word(status.mode()),
            "state", PossessionOverview.word(status.state()),
            "detail", status.detailCode()
        );
        PossessionOverview.target(status).map(UUID::toString).ifPresent(target -> {
            if (status.mob().isPresent()) {
                form.put("mob", status.mob().get().type());
                form.put("entity", target);
            } else {
                form.put("actor", target);
                form.put("actorName", this.name(status.actorId()));
            }
        });
        form.put("startedBy", status.submitter().value());
        return form;
    }

    /** A player by name and id; {@code otherwise} is the name of one who is not on the server, or null. */
    Map<String, Object> player(final Optional<UUID> playerId, final String otherwise) {
        return ToolJson.object(
            "name", this.server.players().stream().filter(player -> playerId.filter(player.id()::equals).isPresent())
                .map(ServerView.OnlinePlayer::name).findFirst().orElse(otherwise),
            "id", playerId.map(UUID::toString).orElse(null)
        );
    }

    /** An actor by its id, with null for everything Core does not know about it. */
    Map<String, Object> actor(final ActorId actorId) {
        final Optional<ActorSnapshot> known = this.check.snapshot(actorId).value();
        return this.actor(actorId, known.map(actor -> actor.kind().value()).orElse(null),
            known.map(actor -> actor.ownerKey().toString()).orElse(null),
            known.flatMap(ActorSnapshot::position).map(WorldPosition::worldKey));
    }

    /** An actor whose kind, owner and world the caller has read already. */
    Map<String, Object> actor(
        final ActorId actorId,
        final String kind,
        final String owner,
        final Optional<String> world
    ) {
        return ToolJson.object("actor", actorId.toString(), "name", this.name(actorId), "kind", kind, "owner", owner,
            "world", world.orElse(null));
    }

    /** The name an actor's body shows, or null while it has no loaded body to show one. */
    String name(final ActorId actorId) {
        if (this.core.actors().conduct(actorId).value().isEmpty()) {
            return null;
        }
        return this.core.mannequins().presentation(actorId).value().map(MannequinPresentation::displayName).orElse(null);
    }
}
