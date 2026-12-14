package eu.dataspace.connector.tests.runtime;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Declares how the runtimes of the annotated test class run. It is not inherited: a test class extending one that
 * runs on docker runs embedded, unless annotated itself.
 */
@Target({ ElementType.TYPE, ElementType.ANNOTATION_TYPE })
@Retention(RetentionPolicy.RUNTIME)
public @interface RunsOn {

    RuntimeType value();

}
