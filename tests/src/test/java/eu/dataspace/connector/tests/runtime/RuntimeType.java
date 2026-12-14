package eu.dataspace.connector.tests.runtime;

import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.platform.commons.support.AnnotationSupport;

/**
 * How a {@link TestRuntime} runs.
 */
public enum RuntimeType {

    /**
     * In the test JVM: the default, quick to start and debuggable.
     */
    EMBEDDED,

    /**
     * As the launcher's Docker image.
     */
    DOCKER;

    /**
     * The runtime type declared on the test class by {@link RunsOn}, directly or through a composed annotation
     * (e.g. {@code @DockerTest}): {@link #EMBEDDED} if none.
     */
    public static RuntimeType of(Class<?> testClass) {
        return AnnotationSupport.findAnnotation(testClass, RunsOn.class)
                .map(RunsOn::value)
                .orElse(EMBEDDED);
    }

    public static RuntimeType of(ExtensionContext context) {
        return of(context.getRequiredTestClass());
    }
}
