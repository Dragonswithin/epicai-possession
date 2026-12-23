package ai.epic.possession;

import ai.epic.core.api.ApiVersion;
import ai.epic.core.api.EpicAiCoreApi;
import ai.epic.core.api.PluginKey;
import java.util.Optional;

/**
 * This plugin's terms with EpicAI-Core: the API generation it needs and the plugin key it
 * submits every Core request under. The Paper bootstrap
 * ({@code ai.epic.possession.paper.EpicAiPossessionPlugin}) applies {@link #refusal} before it
 * composes the plugin, and subscribes to Core's events as {@link #PLUGIN_KEY};
 * {@link PossessionClient} submits every request under it.
 *
 * <p>The version rule is Core's own {@link ApiVersion#supports}: the same major generation and at
 * least the required minor version. Stateless and free of
 * Paper.</p>
 */
public final class CoreContract {
    /**
     * The minimum supported Core API is 3.0. It carries everything
     * the plugin uses: {@code EpicAiCoreApi.possession()} (2.62), {@code PossessionService.beginEntity}
     * and {@code PossessionStatus.mob} for vanilla mobs (2.66) and {@code PossessionService.choose}
     * (2.67). Raise the minimum when the plugin requires a newer contract.
     */
    public static final ApiVersion REQUIRED_API = new ApiVersion(3, 0);

    /**
     * The key this plugin submits under: its {@code plugin.yml} name {@code EpicAI-Possession} in
     * lower case, which Core's {@code possession.plugins} configuration names to let it possess
     * actors other plugins own.
     */
    public static final PluginKey PLUGIN_KEY = new PluginKey("epicai-possession");

    private CoreContract() {
    }

    /**
     * Explains why this plugin cannot run on the Core API it found, if it cannot.
     *
     * @param core the API service Core registered
     * @return the operator-readable refusal, or empty when the API supports {@link #REQUIRED_API}
     */
    public static Optional<String> refusal(final EpicAiCoreApi core) {
        final ApiVersion found = core.apiVersion();
        if (found.supports(REQUIRED_API)) {
            return Optional.empty();
        }
        return Optional.of("EpicAI-Core API " + text(found) + " does not support " + text(REQUIRED_API));
    }

    /**
     * Formats a version as {@code major.minor}, for every line and answer that names one.
     *
     * @param version the version
     * @return its dotted text
     */
    public static String text(final ApiVersion version) {
        return version.major() + "." + version.minor();
    }
}
