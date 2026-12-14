package eu.dataspace.connector.tests.runtime;

import org.eclipse.edc.spi.system.configuration.Config;
import org.eclipse.edc.spi.system.configuration.ConfigFactory;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.images.builder.ImageFromDockerfile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import static org.eclipse.edc.junit.testfixtures.TestUtils.findBuildRoot;

/**
 * Runs the launcher's Docker image, built from the same Dockerfile and distribution as the published one.
 * The host network makes the configuration of the embedded runtime (localhost endpoints, ports) work unchanged, but
 * it is supported only on Linux.
 * <p>
 * The distribution must have been built beforehand: the {@code slowTests} Gradle task takes care of it, otherwise run
 * {@code ./gradlew :launchers:<launcher>:distTar}.
 */
public class DockerTestRuntime implements TestRuntime {

    private static final Map<String, ImageFromDockerfile> IMAGES = new ConcurrentHashMap<>();

    private final String name;
    private final String launcher;
    private final List<Supplier<Config>> configurationProviders = new ArrayList<>();
    private final List<Supplier<Map<String, String>>> systemProperties = new ArrayList<>();
    private String logLevel = "INFO";
    private GenericContainer<?> container;

    public DockerTestRuntime(String name, String launcher) {
        this.name = name;
        this.launcher = launcher;
    }

    @Override
    public DockerTestRuntime configurationProvider(Supplier<Config> configurationProvider) {
        configurationProviders.add(configurationProvider);
        return this;
    }

    /**
     * Passed through {@code JAVA_TOOL_OPTIONS}, as documented for operators (e.g. docs/usage/mds_transfer_modes/kafka.md).
     */
    @Override
    public DockerTestRuntime systemProperties(Supplier<Map<String, String>> systemProperties) {
        this.systemProperties.add(systemProperties);
        return this;
    }

    public DockerTestRuntime logLevel(String logLevel) {
        this.logLevel = logLevel;
        return this;
    }

    @Override
    public void boot() {
        var config = configurationProviders.stream()
                .map(Supplier::get)
                .reduce(ConfigFactory.empty(), Config::merge);

        container = new GenericContainer<>(IMAGES.computeIfAbsent(launcher, DockerTestRuntime::image))
                .withNetworkMode("host")
                .withEnv(config.getEntries())
                .withEnv("JAVA_TOOL_OPTIONS", javaToolOptions())
                .withCreateContainerCmdModifier(cmd -> cmd.withEntrypoint("/app/bin/" + launcher, "--log-level=" + logLevel, "--no-color"))
                .withLogConsumer(frame -> System.out.print("[" + name + "] " + frame.getUtf8String()))
                .waitingFor(Wait.forLogMessage("(?s).*Runtime .* ready.*", 1).withStartupTimeout(Duration.ofMinutes(3)));

        container.start();
    }

    @Override
    public void shutdown() {
        if (container != null) {
            container.stop();
            container = null;
        }
    }

    private String javaToolOptions() {
        return systemProperties.stream()
                .flatMap(supplier -> supplier.get().entrySet().stream())
                .map(entry -> "-D%s=%s".formatted(entry.getKey(), entry.getValue()))
                .collect(Collectors.joining(" "));
    }

    /**
     * The runtime's logs, since boot.
     */
    public String getLogs() {
        return container.getLogs();
    }

    /**
     * The image is built once per launcher and test run, sending as context only the Dockerfile and the distribution.
     */
    private static ImageFromDockerfile image(String launcher) {
        var launchers = findBuildRoot().toPath().resolve("launchers");
        return new ImageFromDockerfile()
                .withFileFromPath("Dockerfile", launchers.resolve("Dockerfile"))
                .withFileFromPath("%s/build/distributions/%s-test.tar".formatted(launcher, launcher), distribution(launchers, launcher))
                .withBuildArg("RUNTIME", launcher);
    }

    private static Path distribution(Path launchers, String launcher) {
        var distributions = launchers.resolve(launcher).resolve("build/distributions");
        try (var files = Files.list(distributions)) {
            return files
                    .filter(path -> path.getFileName().toString().matches("%s-.*\\.tar".formatted(launcher)))
                    .max(Comparator.comparingLong(a -> a.toFile().lastModified()))
                    .orElseThrow(() -> missingDistribution(launcher));
        } catch (IOException e) {
            throw missingDistribution(launcher);
        }
    }

    private static IllegalStateException missingDistribution(String launcher) {
        return new IllegalStateException("No distribution found for %s: run ./gradlew :launchers:%s:distTar".formatted(launcher, launcher));
    }
}
