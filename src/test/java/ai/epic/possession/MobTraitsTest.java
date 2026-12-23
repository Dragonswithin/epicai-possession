package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Map;
import org.junit.jupiter.api.Test;

/**
 * Proves which mobs {@link MobTraits#stays} calls safe while no player is near, with one kind of each spawn
 * category and every kind that differs from its category. The traits are given by hand; that Paper serves
 * them this way is not tested here.
 */
final class MobTraitsTest {
    @Test
    void animalsVillagersAndGolemsStay() {
        Map.of("cow", "animal", "villager", "misc", "iron_golem", "misc")
            .forEach((kind, category) -> assertTrue(mob(kind, category, true, false).stays(), kind));
    }

    @Test
    void otherKindsStayOnlyWhenSomethingMarksThem() {
        Map.of(
            "zombie", "monster", "cod", "water_ambient", "dolphin", "water_animal", "glow_squid", "water_underground_creature",
            "bat", "ambient", "axolotl", "axolotl", "cat", "animal", "ocelot", "animal", "tadpole", "animal"
        ).forEach((kind, category) -> {
            assertFalse(mob(kind, category, true, false).stays(), kind);
            assertTrue(mob(kind, category, true, true).stays(), kind);
        });
    }

    @Test
    void aMobThatIsNotSavedWithItsChunkDoesNotStay() {
        assertFalse(mob("cow", "animal", false, false).stays());
        assertFalse(mob("cow", "animal", false, true).stays());
    }

    private static MobTraits mob(final String kind, final String category, final boolean saved, final boolean marked) {
        return new MobTraits("minecraft:" + kind, category, saved, marked);
    }
}
