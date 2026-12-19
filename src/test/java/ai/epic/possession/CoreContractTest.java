package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import ai.epic.core.api.ApiVersion;
import java.util.Optional;
import org.junit.jupiter.api.Test;

/** Proves {@link CoreContract} follows Core's same-major, at-least-minor rule from API 3.0. */
final class CoreContractTest {
    @Test
    void acceptsTheRequiredAndANewerMinor() {
        assertTrue(CoreContract.refusal(new FakeCore().apiVersion(new ApiVersion(3, 0)).api()).isEmpty());
        assertTrue(CoreContract.refusal(new FakeCore().apiVersion(new ApiVersion(3, 1)).api()).isEmpty());
    }

    @Test
    void refusesAnotherMajor() {
        assertEquals(
            Optional.of("EpicAI-Core API 2.122 does not support 3.0"),
            CoreContract.refusal(new FakeCore().apiVersion(new ApiVersion(2, 122)).api())
        );
        assertEquals(
            Optional.of("EpicAI-Core API 4.0 does not support 3.0"),
            CoreContract.refusal(new FakeCore().apiVersion(new ApiVersion(4, 0)).api())
        );
    }

    @Test
    void submitsAsThePluginYmlNameInLowerCase() {
        assertEquals("epicai-possession", CoreContract.PLUGIN_KEY.value());
    }
}
