package eu.dataspace.connector.tests.tags;

import eu.dataspace.connector.tests.runtime.RunsOn;
import eu.dataspace.connector.tests.runtime.RuntimeType;
import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Tests that run against the Docker images of the launchers.
 */
@Target({ ElementType.TYPE })
@Retention(RetentionPolicy.RUNTIME)
@SlowTest
@Tag("docker")
@RunsOn(RuntimeType.DOCKER)
public @interface DockerTest {
}
