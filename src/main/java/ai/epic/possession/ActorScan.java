package ai.epic.possession;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.actor.ActorId;
import ai.epic.core.api.actor.ActorPage;
import ai.epic.core.api.actor.ActorService;
import ai.epic.core.api.actor.ActorSummary;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

/**
 * A bounded walk through Core's actor registry, in its order by actor id. Tab completion in
 * {@link PossessCommands} and the AI tools' list of possessable actors both look at many actors at
 * once and set their own bound, so a large registry stays cheap. Reads summaries only and loads
 * nothing. Immutable.
 *
 * @param actors the actors read
 * @param complete whether they are the whole registry
 * @param failure Core's code when a page could not be read, such as {@code registry_initializing}
 */
public record ActorScan(List<ActorSummary> actors, boolean complete, Optional<String> failure) {
    /** Copies the list. */
    public ActorScan {
        actors = List.copyOf(actors);
    }

    /**
     * Reads the registry from its first actor on.
     *
     * @param registry Core's actor service
     * @param pageSize actors per page; Core accepts 1 to 200
     * @param maximumPages the most pages to read
     * @return what was read; after a failure, what came before it
     */
    public static ActorScan of(final ActorService registry, final int pageSize, final int maximumPages) {
        final List<ActorSummary> actors = new ArrayList<>();
        Optional<ActorId> after = Optional.empty();
        for (int page = 0; page < maximumPages; page++) {
            final ApiResult<ActorPage> read = registry.list(after, pageSize);
            if (read.value().isEmpty()) {
                return new ActorScan(actors, false, Optional.of(read.code()));
            }
            actors.addAll(read.value().get().actors());
            after = read.value().get().nextAfter();
            if (after.isEmpty()) {
                return new ActorScan(actors, true, Optional.empty());
            }
        }
        return new ActorScan(actors, false, Optional.empty());
    }
}
