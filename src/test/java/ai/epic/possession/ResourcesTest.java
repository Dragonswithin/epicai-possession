package ai.epic.possession;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Objects;
import org.junit.jupiter.api.Test;

/**
 * Proves the files Paper reads from the jar agree with the code: {@code plugin.yml} declares both
 * permissions of {@link PossessCommands} and asks for the first before {@code /possess}, and
 * {@code config.yml} ships with the AI tools off and holds no other setting. Read as text, since no
 * YAML parser is on the test classpath. How each configured word is read is proved by
 * {@code ai.epic.possession.tools.ToolSocketTest}.
 */
final class ResourcesTest {
    private static List<String> lines(final String resource) throws IOException {
        try (InputStream in = Objects.requireNonNull(ResourcesTest.class.getResourceAsStream(resource), resource)) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8).lines().toList();
        }
    }

    @Test
    void thePermissionsInTheCodeAreTheOnesPaperKnows() throws IOException {
        final List<String> descriptor = lines("/plugin.yml");
        assertTrue(descriptor.contains("    permission: " + PossessCommands.PERMISSION));
        assertTrue(descriptor.contains("  " + PossessCommands.PERMISSION + ":"));
        assertTrue(descriptor.contains("  " + PossessCommands.WORLD_PERMISSION + ":"));
    }

    @Test
    void theAiToolsShipSwitchedOffAndAreTheOnlySetting() throws IOException {
        assertEquals(List.of("ai-tools:", "  access: \"off\""),
            lines("/config.yml").stream().filter(line -> !line.isBlank() && !line.startsWith("#")).toList());
    }
}
