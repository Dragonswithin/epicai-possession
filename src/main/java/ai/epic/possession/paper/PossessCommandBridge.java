package ai.epic.possession.paper;

import ai.epic.core.api.WorldPosition;
import ai.epic.possession.CommandCaller;
import ai.epic.possession.PossessCommands;
import java.util.List;
import java.util.Objects;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.command.Command;
import org.bukkit.command.CommandExecutor;
import org.bukkit.command.CommandSender;
import org.bukkit.command.TabCompleter;
import org.bukkit.entity.Player;

/**
 * Paper's side of {@code /possess}: turns the command sender into a {@link CommandCaller} (the
 * player's UUID, position as Core's {@link WorldPosition}, and whether they hold
 * {@value #WORLD_PERMISSION}), hands the arguments to {@link PossessCommands} and sends its lines
 * back. It holds no state and decides nothing.
 *
 * <p>Paper enforces the {@code epicaipossession.possess} permission from {@code plugin.yml}
 * before either method runs. Server thread only.</p>
 */
final class PossessCommandBridge implements CommandExecutor, TabCompleter {
    /** Lets a possession's keys change the world through the actor (Core's allowWorldActions). */
    static final String WORLD_PERMISSION = "epicaipossession.possess.world";

    private final PossessCommands commands;

    PossessCommandBridge(final PossessCommands commands) {
        this.commands = Objects.requireNonNull(commands, "commands");
    }

    @Override
    public boolean onCommand(
        final CommandSender sender,
        final Command command,
        final String label,
        final String[] arguments
    ) {
        for (final String line : this.commands.execute(caller(sender), List.of(arguments))) {
            sender.sendMessage(line);
        }
        return true;
    }

    @Override
    public List<String> onTabComplete(
        final CommandSender sender,
        final Command command,
        final String label,
        final String[] arguments
    ) {
        return this.commands.complete(caller(sender), List.of(arguments));
    }

    private static CommandCaller caller(final CommandSender sender) {
        if (!(sender instanceof Player player)) {
            return CommandCaller.nonPlayer();
        }
        final Location location = player.getLocation();
        final World world = location.getWorld();
        if (world == null) {
            return CommandCaller.nonPlayer();
        }
        return CommandCaller.player(player.getUniqueId(), new WorldPosition(
            world.getUID(), world.getKey().asString(),
            location.getX(), location.getY(), location.getZ(),
            location.getYaw(), location.getPitch()
        ), player.hasPermission(WORLD_PERMISSION));
    }
}
