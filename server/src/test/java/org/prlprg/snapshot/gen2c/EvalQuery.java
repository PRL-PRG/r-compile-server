package org.prlprg.snapshot.gen2c;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.prlprg.bc2fir.BcRecordingFeedback;
import org.prlprg.examples.Example;
import org.prlprg.examples.SexpResult;
import org.prlprg.examples.SexpResult.Error;
import org.prlprg.examples.SexpResult.Ok;
import org.prlprg.fir.feedback.MockModuleFeedback;
import org.prlprg.fir.parseprint.ModuleFeedbackParseContext;
import org.prlprg.fir2c.Fir2CSession;
import org.prlprg.parseprint.Parser;
import org.prlprg.parseprint.Printer;
import org.prlprg.rds.RDSReader;
import org.prlprg.rds.RDSWriter;
import org.prlprg.server.FirTestServer;
import org.prlprg.service.RshCompiler;
import org.prlprg.service.RshCompiler.RuntimeVariant;
import org.prlprg.session.gnur.EvalException;
import org.prlprg.session.gnur.GNUR;
import org.prlprg.sexp.SEXP;
import org.prlprg.sexp.VecSXP;
import org.prlprg.snapshot.Query;
import org.prlprg.snapshot.SkipQueryException;
import org.prlprg.snapshot.SnapshotStore;
import org.prlprg.snapshot.bench.BenchmarkQuery;
import org.prlprg.snapshot.fir2c.Fir2CQuery;
import org.prlprg.util.Files;
import org.prlprg.util.Paths;

/// Check that the article produced by `moduleQuery`'s output hasn't changed, and satisfies
/// extra checks specified by the example's options.
///
/// A `#? benchmark:` example's `main` is only the warmup, so after it the benchmark call runs once,
/// and its value is compared too (see [EvalOutput#benchValue()]), unless the example has the
/// `noBenchEval` option (e.g. `#? [opt.fir2c.opt.eval]noBenchEval` for one build).
///
/// A `#? gcTorture` example runs `main` with a GC at each allocation (`gctorture`), so a value that
/// compiled code doesn't protect is collected and the run crashes or changes its result. The
/// benchmark call doesn't run under it.
///
/// @param stubThreshold How many calls a stub of a module with stubs runs its fallback before it
///     requests its version (the client's `Fir_jit_threshold`).
public record EvalQuery(CompiledModuleQuery moduleQuery, int stubThreshold)
    implements Query<EvalOutput> {
  public static EvalQuery FIR_ORACLE = new EvalQuery(Fir2CQuery.DIRECT);

  /// Stubs request their versions on their first call.
  public EvalQuery(CompiledModuleQuery moduleQuery) {
    this(moduleQuery, 1);
  }

  private static final String EVAL_DRIVER =
      Files.readString(Paths.getResource(EvalQuery.class, "eval.R"));

  @Override
  public String name() {
    return moduleQuery.name() + ".eval" + (stubThreshold == 1 ? "" : ".threshold" + stubThreshold);
  }

  /// How many times a FIŘ module's `main` is called, unless the example has a benchmark call:
  /// enough for a version's stub to run its fallback (the first call, with [#stubThreshold()] 1),
  // then the compiled version (the second,
  /// which in the deterministic mode the tests use waits for it), then what it calls compiled (the
  /// third). Not for BC2C modules, whose tests count what one call does.
  private static final int FIR_RUNS = 3;

  @Override
  public EvalOutput compute(Example example, SnapshotStore store) {
    if (example.hasOption(name(), "noEval")) {
      throw new SkipQueryException(name());
    }

    var isBench =
        example.text().contains("#? benchmark:") && !example.hasOption(name(), "noBenchEval");
    var runs = isBench ? 1 : moduleQuery.runtime() == RuntimeVariant.FIR2C ? FIR_RUNS : 1;
    var definitions =
        (isBench
                ? "bench_call <- quote(%s)\n".formatted(BenchmarkQuery.benchmarkCall(example))
                : "")
            + (example.hasOption(name(), "gcTorture") ? "gc_torture <- TRUE\n" : "");
    var run = run(example, store, moduleQuery, stubThreshold, runs, definitions);
    var session = run.session();
    var error = run.error();
    if (error != null) {
      return new EvalOutput(
          new Error(error, false),
          run.outputLog(),
          null,
          PerformanceCounters.EMPTY,
          moduleAfter(session),
          null);
    }

    var v = Objects.requireNonNull(run.value());
    var res = v.get(0);
    var pc = PerformanceCounters.from(v.get(1));
    var recordings = BcRecordingFeedback.Recording.listOf(v.get(2));
    MockModuleFeedback feedback = null;
    if (!recordings.isEmpty()) {
      var module =
          session != null
              ? session.module()
              : store.load(example, ((Fir2CQuery) moduleQuery).firQuery());
      var bytecodes =
          Objects.requireNonNull(
              session != null ? session.bytecodes() : Fir2CQuery.bytecodes(example, store),
              "recorded feedback for a module without bytecode");
      feedback = BcRecordingFeedback.translate(module, bytecodes, recordings);
    }
    var benchValue = isBench ? ((VecSXP) v.get(3)).get(3) : null;
    return new EvalOutput(
        new Ok(res), run.outputLog(), feedback, pc, moduleAfter(session), benchValue);
  }

  /// What one run of a module by `eval.R` did.
  ///
  /// @param value What `eval.R` returned (`list(res, pc, feedback, bench)`), or `null` if R
  ///     raised `error`.
  /// @param session What the compile server has of the module, or `null` if the module isn't
  ///     connected. The server no longer has the module, so the session doesn't change any more,
  ///     unless R raised an error before every request was answered.
  public record Run(
      @Nullable VecSXP value,
      String outputLog,
      @Nullable EvalException error,
      @Nullable Fir2CSession session) {}

  /// Run the module that `moduleQuery` compiles for `example` (the one for
  /// [CompiledModuleQuery#forEval()]) with `eval.R`, and then remove it from the compile server.
  ///
  /// @param runs How many times `eval.R` calls `main`, or the benchmark call if `definitions` sets
  ///     `bench_call` (then `main` runs `stubThreshold + 1` times).
  /// @param definitions R code that runs before `eval.R`, e.g. to set its optional variables.
  public static Run run(
      Example example,
      SnapshotStore store,
      CompiledModuleQuery moduleQuery,
      int stubThreshold,
      int runs,
      String definitions) {
    var evalQuery = moduleQuery.forEval();
    var isStandalone = evalQuery.isStandalone();
    if (!isStandalone) {
      checkRshInstalled();
    }
    var R = isStandalone ? GNUR.instance() : GNUR.rshInstance();
    // Hold the module's snapshot while R runs it, so another thread doesn't rewrite it meanwhile.
    return store.withPath(
        example,
        evalQuery,
        modulePath -> run(example, R, modulePath, runs, stubThreshold, definitions));
  }

  private static Run run(
      Example example, GNUR R, Path modulePath, int runs, int stubThreshold, String definitions) {
    // What the compile server has of the module, if it's connected (it isn't standalone).
    var idPath = modulePath.resolve("id.txt");
    var moduleId = Files.exists(idPath) ? Files.readString(idPath) : "";
    var server = moduleId.isEmpty() ? null : FirTestServer.instance();
    var session =
        server == null
            ? null
            : Objects.requireNonNull(
                    server.firModules().get("", moduleId), "module isn't registered")
                .session();

    var stdlibPackage = example.stdlibPackage();
    var seed = example.seed();
    var source =
        """
        path <- '%s'
        prefix <- '%s'
        fir_port <- %s
        runs <- %dL
        threshold <- %dL
        stdlib_pkg <- %s
        seed <- %s
        %s
        %s"""
            .formatted(
                modulePath.toAbsolutePath(),
                session == null ? "" : session.prefix(),
                server == null ? "NULL" : server.port() + "L",
                runs,
                stubThreshold,
                stdlibPackage == null ? "NULL" : "'" + stdlibPackage + "'",
                seed == null ? "NULL" : seed + "L",
                definitions,
                EVAL_DRIVER);

    try {
      var rawOutput = R.capturingEval(source);
      if (!(rawOutput.first() instanceof VecSXP v) || v.size() != 4) {
        throw new IllegalArgumentException(
            "Value first item must be a vector of size 4, got: " + rawOutput.first());
      }
      return new Run(v, rawOutput.second(), null, session);
    } catch (EvalException e) {
      return new Run(null, e.outputLog(), e, session);
    } finally {
      if (server != null) {
        server.firModules().remove("", moduleId);
      }
    }
  }

  private static boolean checkedRsh = false;

  /// A module that isn't standalone gets its runtime from the `rsh` package installed in the
  /// vendored R (or in a library in `R_LIBS`), not from the working tree, so that package has to
  /// be installed and up to date (`make -C client/rsh install`). Otherwise the failures are
  /// confusing (a missing symbol at `dyn.load`, or the old runtime's behavior), so check up front,
  /// once.
  private static synchronized void checkRshInstalled() {
    if (checkedRsh) {
      return;
    }
    // R loads `rsh` from the first library in `R_LIBS` that has it, before its own library.
    var rLibs = System.getenv("R_LIBS");
    var installed =
        Stream.concat(
                rLibs == null ? Stream.empty() : Arrays.stream(rLibs.split(":")).map(Path::of),
                Stream.of(RshCompiler.R_DIRECTORY.resolve("library")))
            .map(lib -> lib.resolve("rsh/libs/rsh.so"))
            .filter(Files::exists)
            .findFirst()
            .orElse(RshCompiler.R_DIRECTORY.resolve("library/rsh/libs/rsh.so"));
    if (!Files.exists(installed)) {
      throw new IllegalStateException(
          "The `rsh` package isn't installed in the vendored R ("
              + installed
              + " doesn't exist). Run `make -C client/rsh install`.");
    }
    var installedAt = installed.toFile().lastModified();
    var sources = RshCompiler.RSH_DIRECTORY.resolve("src");
    var newer =
        Files.listDir(sources, "*", Integer.MAX_VALUE, false, true).stream()
            .map(sources::resolve)
            .filter(p -> p.toString().matches(".*\\.(c|h|cpp|hpp)$"))
            .filter(p -> p.toFile().lastModified() > installedAt)
            .toList();
    if (!newer.isEmpty()) {
      throw new IllegalStateException(
          "The `rsh` package installed in the vendored R is older than its sources: "
              + newer
              + ". Run `make -C client/rsh install`.");
    }
    checkedRsh = true;
  }

  /// The module as the run left it (see [EvalOutput#module()]), or `null` if it wasn't connected.
  private static @Nullable String moduleAfter(@Nullable Fir2CSession session) {
    if (session == null) {
      return null;
    }
    // The server changes the module on its own threads, but every request was answered before
    // the run finished (the driver waits for that).
    synchronized (session) {
      return session.module().toString();
    }
  }

  @Override
  public @Nullable EvalOutput oracle(Example example, SnapshotStore store) {
    return moduleQuery == moduleQuery.evalOracle()
        ? null
        : store.load(example, new EvalQuery(moduleQuery.evalOracle()));
  }

  @Override
  public void verifyEqual(
      EvalOutput expected, EvalOutput actual, Example example, SnapshotStore store) {
    // If a crash is expected in this query but not the oracle's (e.g.
    // `#? [opt.fir2c.opt.eval]crashes`, for optimized code that crashes instead of deoptimizing),
    // the outputs deliberately differ; `verifyExtra` asserts the crash and `verifyNoRegression`
    // asserts its message doesn't change.
    var oracleName = new EvalQuery(moduleQuery.evalOracle()).name();
    if (example.hasOption(name(), "crashes") != example.hasOption(oracleName, "crashes")) {
      return;
    }

    // `expected` may come from a different compilation of this example (the oracle), so a closure
    // it evaluates to has a body compiled to whatever that compilation produced; compare without
    // those. Comparing the same query across runs, where the bodies do have to match, is
    // `verifyNoRegression`'s job.
    assertEquals(
        expected.result().withoutCompiledCode(),
        actual.result().withoutCompiledCode(),
        "Return value or crash reason changed");
    if (example.hasOption(name(), "noBenchEval") == example.hasOption(oracleName, "noBenchEval")) {
      assertEquals(
          withoutCompiledCode(expected.benchValue()),
          withoutCompiledCode(actual.benchValue()),
          "Benchmark value changed");
    }
    if (!example.hasOption("", "nondeterministic")) {
      // `expected` may come from a different compilation of this example (the oracle), where R
      // names a different call in its errors and warnings, so compare without those. Comparing the
      // same query across runs, where the calls do have to match, is `verifyNoRegression`'s job.
      assertEquals(
          expected.behaviorOutputLogWithoutCalls(),
          actual.behaviorOutputLogWithoutCalls(),
          "Output changed");

      // Only when both are the same compilation: an optimized module's baselines run less than
      // the unoptimized module's (once per version, until the version is compiled), so they
      // record less.
      if (moduleQuery == moduleQuery.evalOracle()
          && expected.feedback() != null
          && actual.feedback() != null) {
        assertEquals(expected.feedback(), actual.feedback(), "Feedback changed");
      }
    }
  }

  @Override
  public void verifyNoRegression(
      EvalOutput previous, EvalOutput current, Example example, SnapshotStore store) {
    assertEquals(previous.result(), current.result(), "Return value or crash reason changed");
    assertEquals(previous.benchValue(), current.benchValue(), "Benchmark value changed");
    if (!example.hasOption("", "nondeterministic")) {
      assertEquals(
          previous.outputLogWithoutAddresses(),
          current.outputLogWithoutAddresses(),
          "Output changed");
    }
  }

  @Override
  public void verifyExtra(EvalOutput data, Example example, SnapshotStore store) {
    data.result().check(example, name());

    if (moduleQuery.runtime() == RuntimeVariant.DIRECT_BC2C) {
      if (example.hasOption(name(), "fastArith")) {
        assertNoSlow(data.pc(), PerformanceCounters::slowArith, "Expected fast arithmetics");
      }

      if (example.hasOption(name(), "fastMath1")) {
        assertNoSlow(data.pc(), PerformanceCounters::slowArith, "Expected fast math1");
      }

      if (example.hasOption(name(), "fastUnary")) {
        assertNoSlow(data.pc(), PerformanceCounters::slowUnary, "Expected fast math1");
      }

      if (example.hasOption(name(), "fastRelop")) {
        assertNoSlow(data.pc(), PerformanceCounters::slowRelop, "Expected fast relop");
      }

      if (example.hasOption(name(), "fastSubset")) {
        assertEquals(0, data.pc().slowSubset(), "Expected fast subset");
        assertEquals(0, data.pc().dispatchedSubset(), "Expected no dispatched subset");
      }

      if (example.hasOption(name(), "slowSubset")) {
        assertEquals(1, data.pc().slowSubset(), "Expected slow subset");
      }

      if (example.hasOption(name(), "slowSubassign")) {
        assertEquals(1, data.pc().slowSubassign(), "Expected slow subassign");
      }

      if (example.hasOption(name(), "fastSubassign")) {
        assertEquals(0, data.pc().slowSubassign(), "Expected fast subassign");
        assertEquals(0, data.pc().dispatchedSubassign(), "Expected no dispatched subassign");
      }

      if (example.hasOption(name(), "dispatchedSubset")) {
        assertEquals(1, data.pc().dispatchedSubset(), "Expected dispatched subset");
      }

      if (example.hasOption(name(), "dispatchedSubassign")) {
        assertEquals(1, data.pc().dispatchedSubassign(), "Expected dispatched subassign");
      }

      if (example.hasOption(name(), "isq")) {
        assertEquals(1, data.pc().isq(), "Expected isq");
      }

      if (example.hasOption(name(), "noIsq")) {
        assertEquals(0, data.pc().isq(), "Expected no isq");
      }

      if (example.hasOption(name(), "isqFor")) {
        var count = example.intOption(name(), "isqFor", 1);
        assertEquals(count, data.pc().isqFor(), "Expected isqFor " + count + " times");
      }
    }
  }

  private static @Nullable String withoutCompiledCode(@Nullable SEXP value) {
    return value == null ? null : new Ok(value).withoutCompiledCode();
  }

  private static void assertNoSlow(
      PerformanceCounters pc, Function<PerformanceCounters, Integer> metric, String message) {
    assertEquals(0, metric.apply(pc), message);
  }

  @Override
  public EvalOutput deserialize(Path path, Example example, SnapshotStore store)
      throws IOException {
    var R = GNUR.instance();

    var outputLogPath = path.resolve("output.log");
    var feedbackPath = path.resolve("feedback.txt");
    var modulePath = path.resolve("module.fir");
    var benchPath = path.resolve("benchValue.rds");

    var result = SexpResult.read(path, R);
    var outputLog = Files.readString(outputLogPath);
    MockModuleFeedback feedback = null;
    if (Files.exists(feedbackPath)) {
      var module = store.load(example, ((Fir2CQuery) moduleQuery).firQuery());
      var parseCtx = new ModuleFeedbackParseContext(module);
      feedback = Parser.fromFile(feedbackPath.toFile(), MockModuleFeedback.class, parseCtx);
    }
    var module = Files.exists(modulePath) ? Files.readString(modulePath) : null;
    var benchValue =
        Files.exists(benchPath) ? RDSReader.readFile(R.getSession(), benchPath.toFile()) : null;

    return new EvalOutput(
        result, outputLog, feedback, PerformanceCounters.EMPTY, module, benchValue);
  }

  @Override
  public void serialize(EvalOutput data, Path path, Example example, SnapshotStore store)
      throws IOException {
    var outputLogPath = path.resolve("output.log");
    var feedbackPath = path.resolve("feedback.txt");

    Files.createDirectories(path);
    data.result().write(path);
    Files.writeString(outputLogPath, data.outputLog());
    if (data.feedback() == null) {
      Files.deleteIfExists(feedbackPath);
    } else {
      Printer.toFile(feedbackPath.toFile(), data.feedback());
    }
    var modulePath = path.resolve("module.fir");
    if (data.module() == null) {
      Files.deleteIfExists(modulePath);
    } else {
      Files.writeString(modulePath, data.module());
    }
    var benchPath = path.resolve("benchValue.rds");
    if (data.benchValue() == null) {
      Files.deleteIfExists(benchPath);
    } else {
      RDSWriter.writeFile(benchPath.toFile(), data.benchValue());
    }
  }
}
