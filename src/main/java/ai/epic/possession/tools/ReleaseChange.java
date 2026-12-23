package ai.epic.possession.tools;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.possession.PossessionMode;
import ai.epic.core.api.possession.PossessionState;
import ai.epic.core.api.possession.PossessionStatus;
import ai.epic.possession.MobTraits;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.PossessionClient;
import ai.epic.possession.PossessionHistory;
import ai.epic.possession.PossessionNotices;
import ai.epic.possession.PossessionOverview;
import ai.epic.possession.RefusalCheck;
import ai.epic.possession.RefusalRule;
import ai.epic.possession.ServerView;
import java.util.Map;
import java.util.Optional;

/**
 * The change {@code release} of {@link PossessionTools}: returns a player from what they possess, watch or
 * choose now. It is {@code /possess release} for a player whom somebody else names. Both go through
 * {@link PossessionClient#release}, whoever started the possession, and in both cases it is
 * {@link PossessionNotices} that tells the player.
 *
 * <p>{@link #plan} only looks. It refuses a player who is in no possession and one who is on the way back
 * already, and a possession that Core would not let this plugin end. The command learns that last one from
 * Core's reply; a plan has to know it beforehand, from {@link RefusalCheck#mayEnd}.</p>
 *
 * <p>Afterwards the player can take control again, so a release is an ordinary change, with one exception. The
 * server may remove a mob once no player is near it, and nobody can possess that mob again then. Such a
 * release is planned as permanent unless {@link MobTraits#stays} knows that the mob stays. The body of a
 * Core actor is saved with its chunk and is there again when a player comes back.</p>
 *
 * <p>Core returns the player within the call, or leaves the possession {@code ending} until it can confirm
 * the return, for example after a dead player's respawn. What is read back says which. Starting a
 * possession again is up to the player. Holds no state. Server thread only, as Core requires for the
 * end.</p>
 */
final class ReleaseChange implements ToolCatalog.Planner {
    /** What the effect adds where the release can cost the mob itself. */
    private static final String MAY_BE_LOST = " The server may remove this mob, with what it carries, once no player is"
        + " near it. Nobody can possess it again then.";

    private final PossessionClient client;
    private final PossessionOverview overview;
    private final PossessionHistory history;
    private final ServerView server;
    private final RefusalCheck check;
    private final PossessionForms forms;

    /**
     * Creates the change.
     *
     * @param client ends the possession, as for the command
     * @param overview knows who is not confirmed back yet
     * @param history knows whether Core's events, and with them the player's message, arrive
     * @param server finds the player, and shows whether the server keeps a mob
     * @param check judges whether Core lets this plugin end a possession
     * @param forms the JSON form of a possession
     */
    ReleaseChange(
        final PossessionClient client,
        final PossessionOverview overview,
        final PossessionHistory history,
        final ServerView server,
        final RefusalCheck check,
        final PossessionForms forms
    ) {
        this.client = client;
        this.overview = overview;
        this.history = history;
        this.server = server;
        this.check = check;
        this.forms = forms;
    }

    @Override
    public ToolCatalog.Change plan(final ToolCatalog.Input input) throws ToolFailure {
        final Optional<ServerView.OnlinePlayer> named = this.server.player(input.text("player"));
        if (named.isEmpty()) {
            throw new ToolFailure(ToolFailure.Code.NOT_FOUND,
                "No player on the server has this name or UUID. status lists who is in a possession.");
        }
        final ServerView.OnlinePlayer player = named.get();
        final Optional<PossessionStatus> found = this.client.current(player.id())
            .or(() -> this.overview.returning(player.id()).map(PossessionOverview.Held::status));
        if (found.isEmpty()) {
            throw refused(player.name() + " possesses, watches and chooses nothing now, so there is nothing to release.");
        }
        final PossessionStatus status = found.get();
        if (status.state() == PossessionState.ENDING) {
            throw refused(player.name() + "'s possession is over already, and Core has not confirmed them back yet: "
                + status.detailCode() + ". " + RefusalRule.RETURN_PENDING.satisfiedBy());
        }
        if (!this.check.mayEnd(status)) {
            throw refused(status.submitter().value() + " started the possession " + player.name() + " is in, and Core"
                + " lets only that plugin end it, or one that owns the actor or was given control of it."
                + " /possess release is refused to " + player.name() + " too.");
        }
        final String effect = this.effect(player, status);
        final Map<String, Object> before = this.forms.possession(status);
        return this.mayLoseTheMob(status)
            ? ToolCatalog.Change.permanent(effect + MAY_BE_LOST, before, () -> this.release(status))
            : new ToolCatalog.Change(effect, before, undo(player, status), () -> this.release(status));
    }

    /**
     * Whether the release can cost the mob the player is in. A possession that has not begun has not brought the
     * player to it yet, so ending that one takes nobody away.
     */
    private boolean mayLoseTheMob(final PossessionStatus status) {
        return status.state() != PossessionState.STARTING && status.mob().isPresent()
            && this.server.traits(status.mob().get().entityId()).filter(MobTraits::stays).isEmpty();
    }

    private static ToolFailure refused(final String why) {
        return new ToolFailure(ToolFailure.Code.REFUSED, why);
    }

    private String effect(final ServerView.OnlinePlayer player, final PossessionStatus status) {
        final String what = PossessionOverview.target(status).isEmpty() ? "choosing what to possess"
            : (status.mode() == PossessionMode.OBSERVE ? "watching " : "controlling ") + this.target(status);
        final String back = status.state() == PossessionState.STARTING
            ? " before it has begun, so nothing about them changes."
            : " and is put back where they stood before, with the inventory, game mode, health and effects they had.";
        final boolean told = PossessionNotices.concerns(status) && this.history.hearsCore();
        return player.name() + " stops " + what + back
            + (told ? " They are told in the chat that it ended." : " This plugin sends them no message.");
    }

    private String target(final PossessionStatus status) {
        return status.mob().map(mob -> "the mob " + mob.type()).orElseGet(() -> "the actor "
            + Optional.ofNullable(this.forms.name(status.actorId())).orElseGet(status.actorId()::toString));
    }

    /**
     * The command with which the player, and nobody else, gets back to where the release found them. It is judged
     * anew: once they are put back, for example, the target may not be loaded any more.
     */
    private static String undo(final ServerView.OnlinePlayer player, final PossessionStatus status) {
        final String command = "/possess" + (status.mode() == PossessionMode.OBSERVE ? " watch" : "")
            + PossessionOverview.target(status).map(id -> " " + id).orElse("");
        final String permission = player.mayPossess() ? ""
            : ", which needs the permission " + PossessCommands.PERMISSION + " that they do not have now";
        return player.name() + " can possess again by running " + command + permission
            + ". explain says whether a rule refuses it by then. No operation does it for them.";
    }

    /** Releases the player and reads from Core what became of the possession that was planned in the same tick. */
    private Map<String, Object> release(final PossessionStatus planned) throws ToolFailure {
        final ApiResult<PossessionStatus> answer = this.client.release(planned.playerId()).orElseThrow().result();
        if (answer.value().isEmpty()) {
            throw refused("Core refused the release: " + answer.code() + " (" + answer.message()
                + "). Nothing was done.");
        }
        return this.client.status(planned.id())
            .filter(now -> now.state() == PossessionState.ENDED || now.state() == PossessionState.ENDING)
            .map(this.forms::possession)
            .orElseThrow(() -> new IllegalStateException("Core does not report the possession as over"));
    }
}
