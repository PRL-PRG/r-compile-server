package org.prlprg.examples;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ArgumentsSource;
import org.prlprg.snapshot.SnapshotStoreParameterResolver;

/// Run the test once for each R example.
///
/// The arguments given to the test are [Example] and [org.prlprg.snapshot.SnapshotStore].
///
/// The test's methods and examples run concurrently (see `junit-platform.properties`): different
/// examples, and the same example in different methods. They share snapshots through the
/// [org.prlprg.snapshot.SnapshotStore], which computes each one once.
///
/// A benchmark (`benchmark = true`) must run alone, so it must also be annotated with
/// `@Execution(ExecutionMode.SAME_THREAD)`.
@Documented
@Target({ElementType.ANNOTATION_TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag("R")
@Tag("examples")
@ParameterizedTest(allowZeroInvocations = true)
@Execution(ExecutionMode.CONCURRENT)
@ArgumentsSource(RExampleProvider.class)
@ExtendWith({SnapshotStoreParameterResolver.class, ExampleTimeout.class})
public @interface RExampleTest {
  String option() default "";

  String skipOption() default "";

  boolean benchmark() default false;
}
