package ai.epic.possession.paper;

import ai.epic.core.api.ApiResult;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.event.CoreEventKind;
import ai.epic.core.api.event.EventSubscription;
import ai.epic.possession.CoreContract;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.PossessionClient;
import ai.epic.possession.PossessionHistory;
import ai.epic.possession.PossessionNotices;
import ai.epic.possession.PossessionOverview;
import ai.epic.possession.tools.PossessionTools;
import ai.epic.possession.tools.ToolAccess;
import ai.epic.possession.tools.ToolCatalog;
import ai.epic.possession.tools.ToolSocket;
import java.io.IOException;
import java.time.InstantSource;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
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
 * {@link PossessCommandBridge}, and passes Core's possession events to {@link PossessionHistory}
 * and to {@link PossessionNotices}, giving the latter a messenger that reaches online players. A
 * missing service or an unsupported API disables the plugin instead of half-running; a refused
 * subscription only loses the notices and what the history would have heard, and is logged.</p>
 *
 * <p>Last it serves the AI tools ({@link PossessionTools}) through a private {@link ToolSocket} in
 * the data folder, if the server's owner allows any with {@code ai-tools.access} in
 * {@code config.yml} ({@link ToolAccess}). That is off as shipped and in a file without it. The file
 * is written on the first start that finds none. A socket that cannot open is a warning, and the
 * plugin runs on without it.</p>
 *
 * <p>Core owns every possession. On disable this class closes the socket first, then the
 * subscription, and asks Core to end the possessions this plugin started for online players
 * ({@link PossessionClient#endOwned}); Core restores those players. Server thread only.</p>
 */
public final class EpicAiPossessionPlugin extends JavaPlugin {
    private PossessionClient client;
    private EventSubscription notices;
    private ToolSocket tools;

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
        final PossessionHistory history = new PossessionHistory(core.possession(), InstantSource.system());
        final PossessionOverview overview = new PossessionOverview(core, this.client, history);
        final PluginCommand command = Objects.requireNonNull(
            this.getCommand("possess"), "plugin.yml declares possess"
        );
        final PossessCommandBridge bridge = new PossessCommandBridge(
            new PossessCommands(core, this.client, overview, history)
        );
        command.setExecutor(bridge);
        command.setTabCompleter(bridge);
        final PossessionNotices relay = new PossessionNotices(core.possession(), this::sendIfOnline);
        final ApiResult<EventSubscription> subscription = core.events().subscribe(
            CoreContract.PLUGIN_KEY,
            Set.of(CoreEventKind.POSSESSION),
            event -> {
                history.onCoreEvent(event);
                relay.onCoreEvent(event);
            }
        );
        this.notices = subscription.value().orElse(null);
        if (this.notices == null) {
            this.getLogger().warning("Possession notices are unavailable: " + subscription.code());
        } else {
            history.subscribed();
        }
        this.openTools(PossessionTools.catalog(
            this.getPluginMeta().getName(), this.getPluginMeta().getVersion(), core, this.client, overview, history,
            new PaperServerView(this.getServer())
        ));
    }

    /** Serves the AI tools as far as the owner allows them, and writes the configuration for that if there is none. */
    private void openTools(final ToolCatalog catalog) {
        this.saveDefaultConfig();
        final ToolAccess access = ToolAccess.of(this.getConfig().get("ai-tools.access"), this.getLogger());
        if (access == ToolAccess.OFF) {
            return;
        }
        try {
            this.tools = ToolSocket.open(this.getDataFolder().toPath(), catalog, access,
                task -> this.getServer().getScheduler().runTask(this, task), this.getLogger());
        } catch (final IOException unavailable) {
            this.getLogger().log(Level.WARNING, "The AI tools are unavailable; everything else runs", unavailable);
        }
    }

    @Override
    public void onDisable() {
        if (this.tools != null) {
            this.tools.close();
            this.tools = null;
        }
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
