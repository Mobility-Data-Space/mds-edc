package eu.dataspace.connector.tests.tags;

import org.junit.jupiter.api.Tag;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Tests where an MDS connector interacts with a "vanilla" EDC control plane, run from the upstream Docker image
 * ({@code ghcr.io/eclipse-edc/controlplane}) configured only through its settings and APIs, without MDS extensions.
 */
@Target({ ElementType.TYPE })
@Retention(RetentionPolicy.RUNTIME)
@SlowTest
@Tag("vanilla-edc")
public @interface VanillaEdcTest {
}
