package eu.dataspace.connector.tests.runtime;

import org.eclipse.edc.spi.system.configuration.Config;

import java.util.Map;
import java.util.function.Supplier;

/**
 * A runtime (connector or wallet) under test, whatever the way it runs: tests interact with it only through its
 * configuration and its exposed APIs, so that the same test can run against different implementations.
 */
public interface TestRuntime {

    /**
     * The runtime of the given launcher (e.g. "connector-vault-postgresql"): only for launchers whose secrets can be
     * seeded from outside the runtime.
     */
    static TestRuntime create(RuntimeType type, String name, String launcher) {
        return switch (type) {
            case EMBEDDED -> new EmbeddedTestRuntime(name, ":launchers:" + launcher);
            case DOCKER -> new DockerTestRuntime(name, launcher);
        };
    }

    /**
     * Add a configuration provider, evaluated at boot: providers added later override the earlier ones.
     */
    TestRuntime configurationProvider(Supplier<Config> configurationProvider);

    /**
     * Add JVM system properties, evaluated at boot: for settings that libraries read from the system properties rather
     * than from the EDC configuration.
     */
    TestRuntime systemProperties(Supplier<Map<String, String>> systemProperties);

    void boot();

    void shutdown();

}
