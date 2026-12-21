package eu.dataspace.connector.tests;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;

/**
 * Images of third-party components used by the tests. Each is pinned in a Dockerfile resource, so dependabot can keep
 * it up to date.
 */
public interface DockerImages {

    /**
     * The image of the first {@code FROM} instruction of the given Dockerfile resource (e.g. "issuer/Dockerfile").
     */
    static String fromDockerfile(String resource) {
        try (var dockerfile = DockerImages.class.getClassLoader().getResourceAsStream(resource)) {
            if (dockerfile == null) {
                throw new IllegalStateException(resource + " resource not found");
            }
            return new String(dockerfile.readAllBytes(), StandardCharsets.UTF_8).lines()
                    .map(String::trim)
                    .filter(line -> line.startsWith("FROM "))
                    .map(line -> line.substring("FROM ".length()).trim())
                    .findFirst()
                    .orElseThrow(() -> new IllegalStateException("No FROM instruction in " + resource));
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
