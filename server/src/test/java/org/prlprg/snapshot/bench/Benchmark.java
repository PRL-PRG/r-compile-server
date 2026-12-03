package org.prlprg.snapshot.bench;

import org.junit.jupiter.api.parallel.Execution;
import org.junit.jupiter.api.parallel.ExecutionMode;
import org.prlprg.examples.Example;
import org.prlprg.examples.RExampleTest;
import org.prlprg.snapshot.SnapshotStore;

@SuppressWarnings("NewClassNamingConvention")
public class Benchmark {
  /// Run all benchmarks.
  @RExampleTest(benchmark = true)
  @Execution(ExecutionMode.SAME_THREAD)
  void benchmark(Example example, SnapshotStore store) {
    var output = store.verify(example, BenchmarkQuery.INSTANCE);

    System.err.println("Benchmark:");
    System.err.println(output);
  }
}
