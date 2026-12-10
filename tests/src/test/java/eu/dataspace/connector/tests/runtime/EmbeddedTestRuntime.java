package eu.dataspace.connector.tests.runtime;

import org.eclipse.edc.junit.extensions.EmbeddedRuntime;
import org.eclipse.edc.spi.system.SystemExtension;
import org.eclipse.edc.spi.system.configuration.Config;

import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * Runs the launcher module in the test JVM: quick to start and debuggable. It also gives access to the runtime's
 * services and lets tests register system extensions, for tests that cannot do without (e.g. in-memory runtimes,
 * whose vault cannot be seeded from outside).
 */
public class EmbeddedTestRuntime implements TestRuntime {

    private final EmbeddedRuntime runtime;
    private final List<Supplier<Map<String, String>>> systemProperties = new ArrayList<>();

    public EmbeddedTestRuntime(String name, String module) {
        this.runtime = new EmbeddedRuntime(name, module);
    }

    public EmbeddedTestRuntime(String name, URL[] classpath) {
        this.runtime = new EmbeddedRuntime(name, classpath);
    }

    @Override
    public EmbeddedTestRuntime configurationProvider(Supplier<Config> configurationProvider) {
        runtime.configurationProvider(configurationProvider);
        return this;
    }

    /**
     * The runtime shares the JVM with the tests and the other embedded runtimes: the properties are set for all of them.
     */
    @Override
    public EmbeddedTestRuntime systemProperties(Supplier<Map<String, String>> systemProperties) {
        this.systemProperties.add(systemProperties);
        return this;
    }

    @Override
    public void boot() {
        systemProperties.forEach(supplier -> supplier.get().forEach(System::setProperty));
        runtime.boot(false);
    }

    @Override
    public void shutdown() {
        runtime.shutdown();
    }

    public <T extends SystemExtension> EmbeddedTestRuntime registerSystemExtension(Class<T> type, SystemExtension extension) {
        runtime.registerSystemExtension(type, extension);
        return this;
    }

    public <T> T getService(Class<T> type) {
        return runtime.getService(type);
    }

    /**
     * The services of the given runtime, that must be an embedded one.
     */
    public static <T> T getService(TestRuntime runtime, Class<T> type) {
        if (runtime instanceof EmbeddedTestRuntime embedded) {
            return embedded.getService(type);
        }
        throw new IllegalStateException("%s services are reachable only when running embedded".formatted(type.getSimpleName()));
    }
}
