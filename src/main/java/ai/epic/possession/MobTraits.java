package ai.epic.possession;

import java.util.Set;

/**
 * What Paper shows of a loaded mob that tells whether the server keeps it while no player is near. The AI
 * tools' {@code release} asks this, because nobody can possess a mob again that the server has removed.
 *
 * <p>The server removes a mob that is far from every player, unless something marks it to stay or its kind
 * always does. Paper's API shows the mark but not the rule of a kind, so {@link #stays} goes by the spawn
 * category. Compared with {@code Mob.checkDespawn} in Paper 26.3, kind by kind, it calls only one mob safe
 * that is not: a chicken that came with a baby zombie on its back. It errs on the other side for the shulker,
 * the warden, the wither and the ender dragon, and for a mob that only its situation spares, such as one on
 * a lead.</p>
 *
 * @param type its entity type key, such as {@code minecraft:cow}
 * @param category the spawn category of its type in lower case, such as {@code animal}
 * @param saved whether it is saved with its chunk, as every mob is that no plugin made temporary
 * @param marked whether it is marked to stay, as a name tag does
 */
public record MobTraits(String type, String category, boolean saved, boolean marked) {
    /** The categories whose kinds stay: animals, and what has no category of its own, such as villagers and golems. */
    private static final Set<String> STAYING = Set.of("animal", "misc");

    /** The animals that the server removes all the same until something marks them, as taming marks a cat. */
    private static final Set<String> STRAYS = Set.of("minecraft:cat", "minecraft:ocelot", "minecraft:tadpole");

    /**
     * Whether the server keeps the mob while no player is near it.
     *
     * @return true only where that is known
     */
    public boolean stays() {
        return this.saved && (this.marked || STAYING.contains(this.category) && !STRAYS.contains(this.type));
    }
}
