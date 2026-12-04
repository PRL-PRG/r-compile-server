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

/// Run the test once for each FIŘ example (including examples generated from R files).
///
/// The arguments given to the test are [Example] and [org.prlprg.snapshot.SnapshotStore].
///
/// The test's methods and examples run concurrently (see `junit-platform.properties`): different
/// examples, and the same example in different methods. They share snapshots through the
/// [org.prlprg.snapshot.SnapshotStore], which computes each one once.
@Documented
@Target({ElementType.ANNOTATION_TYPE, ElementType.METHOD})
@Retention(RetentionPolicy.RUNTIME)
@Tag("fir")
@Tag("examples")
@ParameterizedTest(allowZeroInvocations = true)
@Execution(ExecutionMode.CONCURRENT)
@ArgumentsSource(FirExampleProvider.class)
@ExtendWith({SnapshotStoreParameterResolver.class, ExampleTimeout.class})
public @interface FirExampleTest {
  String option() default "";

  String skipOption() default "";

  boolean includeFromR() default true;
}
