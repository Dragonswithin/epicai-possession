package ai.epic.possession.paper;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.event.EventSubscription;
import ai.epic.possession.CoreContract;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.PossessionClient;
import ai.epic.possession.PossessionNotices;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.bukkit.command.PluginCommand;
import org.bukkit.entity.Player;
import org.bukkit.plugin.java.JavaPlugin;

/**
 * Paper entry point of EpicAI Possession. This package is the only place the plugin touches
 * Paper; everything it composes depends on
 * EpicAI-Core's public API alone.
 *
 * <p>On enable it loads {@link EpicAiCoreApi} from Paper's services manager (Core registers it
 * before this plugin enables: {@code depend: [EpicAI-Core]}, Core's Paper plugin name), applies
 * {@link CoreContract}, serves {@code /possess} by handing {@link PossessCommands} to a
 * {@link PossessCommandBridge},
 * and subscribes {@link PossessionNotices} to Core's possession events, giving it a messenger
 * that reaches online players. A missing service or an unsupported API disables the plugin
 * instead of half-running; a refused subscription only loses the notices and is logged.</p>
 *
 * <p>Core owns every possession. On disable this class closes the subscription and asks Core to
 * end the possessions this plugin started for online players
 * ({@link PossessionClient#endOwned}); Core restores those players. Server thread only.</p>
 */
public final class EpicAiPossessionPlugin extends JavaPlugin {
    private PossessionClient client;
    private EventSubscription notices;

    @Override
    public void onEnable() {
        final EpicAiCoreApi core = this.getServer().getServicesManager().load(EpicAiCoreApi.class);
        if (core == null) {
            this.disable("EpicAI-Core's API service is not registered");
            return;
        }
        final Optional<String> refusal = CoreContract.refusal(core);
        if (refusal.isPresent()) {
            this.disable(refusal.get());
            return;
        }
        this.client = new PossessionClient(core.possession());
        final PluginCommand command = Objects.requireNonNull(
            this.getCommand("possess"), "plugin.yml declares possess"
        );
        final PossessCommandBridge bridge = new PossessCommandBridge(new PossessCommands(core, this.client));
        command.setExecutor(bridge);
        command.setTabCompleter(bridge);
        final ApiResult<EventSubscription> subscription = core.events().subscribe(
            CoreContract.PLUGIN_KEY,
            Set.of(CoreEventKind.POSSESSION),
            new PossessionNotices(core.possession(), this::sendIfOnline)
        );
        this.notices = subscription.value().orElse(null);
        if (this.notices == null) {
            this.getLogger().warning("Possession notices are unavailable: " + subscription.code());
        }
    }

    @Override
    public void onDisable() {
        if (this.notices != null) {
            this.notices.close();
            this.notices = null;
        }
        if (this.client != null) {
            final int ended = this.client.endOwned(
                this.getServer().getOnlinePlayers().stream().map(Player::getUniqueId).toList()
            );
            if (ended > 0) {
                this.getLogger().info("Asked EpicAI-Core to end " + ended + " possession(s)");
            }
            this.client = null;
        }
    }

    private void sendIfOnline(final UUID playerId, final String line) {
        final Player player = this.getServer().getPlayer(playerId);
        if (player != null) {
            player.sendMessage(line);
        }
    }

    private void disable(final String reason) {
        this.getLogger().severe(reason + "; disabling");
        this.getServer().getPluginManager().disablePlugin(this);
    }
}
