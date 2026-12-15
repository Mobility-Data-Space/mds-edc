package eu.dataspace.connector.tests.tags;

import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Tests whose transfers are run by standalone data planes ({@code data-plane-standalone} launcher), embedded. They
 * boot more runtimes than the others, so they run on their own. See {@link DataPlaneStandaloneDockerTest} for their
 * Docker variant, that runs separately as it shares the same setup.
 */
@Target({ ElementType.TYPE })
@Retention(RetentionPolicy.RUNTIME)
@SlowTest
@Tag("data-plane-standalone")
public @interface DataPlaneStandaloneTest {
}
