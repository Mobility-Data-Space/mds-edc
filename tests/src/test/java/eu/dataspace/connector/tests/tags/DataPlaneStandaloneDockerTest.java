package eu.dataspace.connector.tests.tags;

import eu.dataspace.connector.tests.runtime.RunsOn;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Tests whose transfers are run by standalone data planes, against the Docker image of the
 * {@code data-plane-standalone} launcher. Separated from {@link DataPlaneStandaloneTest}, as the variants of a test
 * share their extensions, that can't be started again once stopped.
 */
@Target({ ElementType.TYPE })
@Retention(RetentionPolicy.RUNTIME)
@SlowTest
@Tag("data-plane-standalone-docker")
@RunsOn(RuntimeType.DOCKER)
public @interface DataPlaneStandaloneDockerTest {
}
