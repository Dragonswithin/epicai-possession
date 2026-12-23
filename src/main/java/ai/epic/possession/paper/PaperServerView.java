package ai.epic.possession.paper;

import ai.epic.core.api.WorldPosition;
import ai.epic.possession.MobTraits;
import ai.epic.possession.PossessCommands;
import ai.epic.possession.ServerView;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bukkit.Location;
import org.bukkit.OfflinePlayer;
import org.bukkit.Server;
import org.bukkit.World;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Mob;
import org.bukkit.entity.Player;

/**
 * Paper's side of {@link ServerView}: translates online players and loaded entities into its
 * records for the AI tools. It holds no state and decides nothing.
 *
 * <p>Each lookup stays with what the server has in memory. An entity in an unloaded chunk is not
 * found, and a name goes only through {@code getOfflinePlayerIfCached}, never through a lookup that
 * could ask Mojang. Server thread only.</p>
 */
final class PaperServerView implements ServerView {
    private final Server server;

    PaperServerView(final Server server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    @Override
    public List<OnlinePlayer> players() {
        return this.server.getOnlinePlayers().stream().map(PaperServerView::online).toList();
    }

    @Override
    public Optional<UUID> cachedPlayer(final String name) {
        return Optional.ofNullable(this.server.getOfflinePlayerIfCached(name)).map(OfflinePlayer::getUniqueId);
    }

    @Override
    public Optional<LoadedEntity> entity(final UUID id) {
        return Optional.ofNullable(this.server.getEntity(id)).filter(Entity::isValid).map(entity -> new LoadedEntity(
            entity.getType().getKey().asString(),
            entity instanceof Mob,
            entity.getPassengers().stream().anyMatch(Player.class::isInstance),
            position(entity.getLocation())
        ));
    }

    @Override
    public Optional<MobTraits> traits(final UUID id) {
        return Optional.ofNullable(this.server.getEntity(id)).filter(Entity::isValid)
            .filter(Mob.class::isInstance).map(Mob.class::cast)
            .map(mob -> new MobTraits(
                mob.getType().getKey().asString(),
                mob.getSpawnCategory().name().toLowerCase(Locale.ROOT),
                mob.isPersistent(),
                mob.isPersistenceRequired()
            ));
    }

    private static OnlinePlayer online(final Player player) {
        return new OnlinePlayer(
            player.getUniqueId(), player.getName(), player.isDead(), player.hasPermission(PossessCommands.PERMISSION),
            position(player.getEyeLocation())
        );
    }

    /** A place in a loaded world in Core's terms, for {@link PossessCommandBridge} too. */
    static WorldPosition position(final Location location) {
        final World world = location.getWorld();
        return new WorldPosition(
            world.getUID(), world.getKey().asString(),
            location.getX(), location.getY(), location.getZ(),
            location.getYaw(), location.getPitch()
        );
    }
}
