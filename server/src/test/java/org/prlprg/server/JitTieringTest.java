package org.prlprg.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.file.Files;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.prlprg.AppConfig;

/// The rsh JIT's tiers, end to end: an R process with `rsh` asks [FirTestServer] to compile a
/// closure that ran its baseline often enough, and runs what the server sends back (see
/// `client/rsh/README.md`).
///
/// The R process is its own, not [org.prlprg.session.gnur.GNUR#rshInstance()], because it enables
/// GNU-R's JIT, which would change what the eval tests run.
class JitTieringTest {
  /// Calls `f` and `g` and reports what they return and their tiers as `@key=deparsed value`
  /// lines. `report` is compiled before the rsh JIT is enabled, so the JIT doesn't tier it.
  private static final String SCRIPT =
      """
      options(warn = 1)
      threshold <- %dL
      port <- %dL

      report <- compiler::cmpfun(function(key, value) {
        cat("@", key, "=", paste(deparse(value), collapse = " "), "\\n", sep = "")
      })

      invisible(compiler::enableJIT(3))
      rsh::rsh_jit_enable(threshold)

      # Not connected: never leaves the baseline.
      g <- function(x) x * 2
      ok <- TRUE
      for (i in seq_len(4L * threshold)) ok <- identical(g(i), i * 2) && ok
      report("g_results", ok)
      report("g_tier", rsh::rsh_jit_tier(g))
      report("g_compiled", rsh::is_compiled(g))

      rsh::rsh_fir_connect("127.0.0.1", port, deterministic = TRUE)

      f <- function(x) x + 1
      report("f_tier_0", rsh::rsh_jit_tier(f))
      ok <- TRUE
      for (i in seq_len(threshold - 1L)) ok <- identical(f(i), i + 1) && ok
      report("f_results_interpreted", ok)
      report("f_tier_interpreted", rsh::rsh_jit_tier(f))
      report("f_result_n", f(threshold))
      report("f_tier_n", rsh::rsh_jit_tier(f))
      ok <- TRUE
      for (i in seq_len(threshold) + threshold) ok <- identical(f(i), i + 1) && ok
      report("f_results_baseline", ok)
      report("f_tier_2n", rsh::rsh_jit_tier(f))

      report("f_eager", f(41))
      report("f_tier_optimized", rsh::rsh_jit_tier(f))
      report("f_compiled", rsh::is_compiled(f))
      y <- 41
      report("f_promise", f(y))
      report("f_integer", identical(f(1L), 1L + 1))
      report("f_vector", identical(f(c(1, 2)), c(2, 3)))
      report("f_string", tryCatch(f("a"), error = conditionMessage))
      report("original_string", tryCatch("a" + 1, error = conditionMessage))
      report("f_tier_end", rsh::rsh_jit_tier(f))
      """;

  /// Defines `report`, `check` and `check_values`, enables the rsh JIT with threshold 3, and
  /// connects it to the server at the port given to `formatted`. `check(key, f, expected)` calls
  /// `f` with `1..calls`, and reports its values (or the message of the error that stopped them),
  /// whether they are `expected`, and its tier. `check_values(key, f, expected, args)` does the
  /// same with each of `args`, which it passes as a literal, so `f` gets a value and not a promise:
  /// only then can the JIT select a specialized version. The helpers are compiled before the rsh
  /// JIT is enabled, so the JIT doesn't tier them.
  private static final String CONNECTED_PRELUDE =
      """
      options(warn = 1)
      threshold <- 3L
      port <- %dL
      calls <- 4L * threshold

      report <- compiler::cmpfun(function(key, value) {
        cat("@", key, "=", paste(deparse(value), collapse = " "), "\\n", sep = "")
      })
      report_check <- compiler::cmpfun(function(key, f, values, expected) {
        report(key, values)
        report(paste0(key, "_ok"), identical(values, expected))
        report(paste0(key, "_tier"), rsh::rsh_jit_tier(f))
      })
      check <- compiler::cmpfun(function(key, f, expected) {
        values <- tryCatch({
          values <- list()
          for (i in seq_len(calls)) values[[i]] <- f(i)
          values
        }, error = conditionMessage)
        report_check(key, f, values, expected)
      })
      check_values <- compiler::cmpfun(function(key, f, expected, args) {
        text <- paste0("f(", vapply(args, deparse, ""), ")", collapse = ", ")
        driver <- compiler::cmpfun(eval(parse(text = paste0("function() list(", text, ")"))))
        report_check(key, f, tryCatch(driver(), error = conditionMessage), expected)
      })

      invisible(compiler::enableJIT(3))
      rsh::rsh_jit_enable(threshold)
      rsh::rsh_fir_connect("127.0.0.1", port, deterministic = TRUE)
      """;

  /// The optimized tier keeps an environment that the closure reflects on, although the recording
  /// has no evidence of reflection.
  @Test
  void reflection() throws Exception {
    assertChecked(
        """
        v_get <- "global"
        c_get <- function(x) { v_get <- x * 2; get("v_get") }
        check("c_get", c_get, as.list(seq_len(calls) * 2))
        """,
        "c_get");
  }

  /// The optimized tier runs the promises and inner closures of the closure's bytecode. The
  /// baseline's compiler (rcp) replaces their bodies in the bytecode it compiles.
  @Test
  void promiseAndClosureBodies() throws Exception {
    assertChecked(
        """
        c_rec <- function(n) if (n > 1L) c_rec(n - 1L) else n
        c_inner <- function(x) { g <- function(z) z * 2; g(x) }
        check("c_rec", c_rec, as.list(rep(1L, calls)))
        check("c_inner", c_inner, as.list(seq_len(calls) * 2))
        """,
        "c_rec",
        "c_inner");
  }

  /// The optimized tier reads `x[0]` and grows a vector with `[<-` and `[[<-`, although the
  /// recording has no evidence of either. Index 0 and growth also occur in the recorded calls (4 to
  /// 6), and again in the optimized ones.
  @Test
  void subscripts() throws Exception {
    assertChecked(
        """
        c_idx <- function(k) { x <- c(10, 20, 30); if (k < 100L) x[k] else 0 }
        c_idxr <- function(k) { x <- c(10, 20, 30); if (k < 100L) x[k] else 0 }
        c_grow <- function(k) { x <- c(1, 2, 3, 4, 5, 6); if (k < 100L) x[k] <- 0; length(x) }
        c_grow2 <- function(k) { x <- c(1, 2, 3, 4, 5, 6); if (k < 100L) x[[k]] <- 0; length(x) }
        idx <- rep(c(1L, 2L, 3L, 0L), 3)
        idx_values <- rep(list(10, 20, 30, numeric()), 3)
        grow <- c(1L, 2L, 3L, 7L, 8L, 1L, 2L, 7L, 3L, 8L, 1L, 7L)
        check_values("c_idx", c_idx, idx_values, idx)
        check_values("c_idxr", c_idxr, idx_values, as.numeric(idx))
        check_values("c_grow", c_grow, as.list(pmax(6L, grow)), grow)
        check_values("c_grow2", c_grow2, as.list(pmax(6L, grow)), grow)
        """,
        "c_idx",
        "c_idxr",
        "c_grow",
        "c_grow2");
  }

  /// An optimized S4 generic binds an unsupplied parameter to a promise of its default, as GNU-R
  /// does, also for a constant default: S4 dispatch gives that promise the method's default and the
  /// method's frame (`R_execMethod`). The script is that of the probe that found it (a sourced
  /// file); the same checks through [#assertChecked] passed without the fix, for a reason not
  /// found.
  @Test
  void s4MethodDefault() throws Exception {
    var file = Files.createTempFile("jit-s4", ".R");
    var server = new CompileServer(0);
    server.start();
    try {
      Files.writeString(
          file,
          """
          setGeneric("h2", function(a, b = 2) standardGeneric("h2"))
          setMethod("h2", signature("numeric", "missing"), function(a, b = 3) b)
          setGeneric("h3", function(a, b = 2) standardGeneric("h3"))
          setMethod("h3", signature("numeric", "missing"), function(a, b = a + 10) b)
          run <- function(n) c(h2(n), h3(n), rsh::rsh_jit_tier(h2), rsh::rsh_jit_tier(h3))
          for (i in 1:40) run(i)
          """);
      var output =
          runR(
              """
              invisible(compiler::enableJIT(3))
              rsh::rsh_jit_enable(3L)
              rsh::rsh_fir_connect("127.0.0.1", %dL, deterministic = TRUE)
              sink(nullfile())
              source("%s", local = globalenv())
              v <- run(5)
              sink()
              rsh::rsh_fir_drain()
              cat("@result=", paste(deparse(v), collapse = ""), "\n", sep = "")
              """
                  .formatted(server.port(), file));
      assertEquals(
          "c(\"3\", \"15\", \"optimized\", \"optimized\")",
          reports(output).get("result"),
          "R output:\n" + output);
    } finally {
      server.stop();
      Files.deleteIfExists(file);
    }
  }

  /// A process that connects to a second server (a new run) gets a new module id for a closure
  /// under another name whose request is the same as one the first server answered: it sends the
  /// ids it loaded.
  @Test
  void secondServer() throws Exception {
    var first = new CompileServer(0);
    var second = new CompileServer(0);
    first.start();
    second.start();
    try {
      var output =
          runR(
              """
              options(warn = 1)
              calls <- 12L
              report <- compiler::cmpfun(function(key, value) {
                cat("@", key, "=", paste(deparse(value), collapse = " "), "\\n", sep = "")
              })
              invisible(compiler::enableJIT(3))
              rsh::rsh_jit_enable(3L)
              rsh::rsh_fir_connect("127.0.0.1", %dL, deterministic = TRUE)
              c_first <- function(x) x * 3 + 1
              ok <- TRUE
              for (i in seq_len(calls)) ok <- identical(c_first(i), i * 3 + 1) && ok
              report("first_ok", ok)
              report("first_tier", rsh::rsh_jit_tier(c_first))
              rsh::rsh_fir_connect("127.0.0.1", %dL, deterministic = TRUE)
              c_second <- function(x) x * 3 + 1
              ok <- TRUE
              for (i in seq_len(calls)) ok <- identical(c_second(i), i * 3 + 1) && ok
              report("second_ok", ok)
              report("second_tier", rsh::rsh_jit_tier(c_second))
              """
                  .formatted(first.port(), second.port()));
      var reports = reports(output);
      var msg = "R output:\n" + output;
      for (var key : List.of("first", "second")) {
        assertEquals("TRUE", reports.get(key + "_ok"), msg);
        assertEquals("\"optimized\"", reports.get(key + "_tier"), msg);
      }
      assertFalse(output.contains("Compile server failed to compile closure"), msg);
    } finally {
      first.stop();
      second.stop();
    }
  }

  /// Run `cases` after [#CONNECTED_PRELUDE], and assert that each `check` of `keys` gave the
  /// expected values in the optimized tier. Removes the modules that the server made.
  private static void assertChecked(String cases, String... keys) throws Exception {
    var server = FirTestServer.instance();
    var modules = server.firModules();
    var before = Set.copyOf(modules.keys());
    try {
      var output = runR(CONNECTED_PRELUDE.formatted(server.port()) + cases);
      var reports = reports(output);
      var msg = "R output:\n" + output;
      Stream.of(keys)
          .forEach(
              key -> {
                assertEquals("TRUE", reports.get(key + "_ok"), key + ". " + msg);
                assertEquals("\"optimized\"", reports.get(key + "_tier"), key + ". " + msg);
              });
    } finally {
      newModules(modules, before).forEach(key -> modules.remove(key.client(), key.id()));
    }
  }

  @ParameterizedTest
  @ValueSource(ints = {3, 5})
  void tiers(int threshold) throws Exception {
    var server = FirTestServer.instance();
    var modules = server.firModules();
    var before = Set.copyOf(modules.keys());
    var closures = server.closureCacheStats();

    var output = runR(SCRIPT.formatted(threshold, server.port()));
    var reports = reports(output);
    var msg = "R output:\n" + output;
    var made = newModules(modules, before);

    try {
      assertEquals("TRUE", reports.get("g_results"), msg);
      assertEquals("\"baseline\"", reports.get("g_tier"), msg);
      assertEquals("FALSE", reports.get("g_compiled"), msg);

      assertEquals("\"interpreted\"", reports.get("f_tier_0"), msg);
      assertEquals("TRUE", reports.get("f_results_interpreted"), msg);
      assertEquals("\"interpreted\"", reports.get("f_tier_interpreted"), msg);
      assertEquals(String.valueOf(threshold + 1), reports.get("f_result_n"), msg);
      assertEquals("\"baseline\"", reports.get("f_tier_n"), msg);
      assertEquals("TRUE", reports.get("f_results_baseline"), msg);
      assertEquals("\"baseline\"", reports.get("f_tier_2n"), msg);

      assertEquals("42", reports.get("f_eager"), msg);
      assertEquals("\"optimized\"", reports.get("f_tier_optimized"), msg);
      assertEquals("TRUE", reports.get("f_compiled"), msg);
      assertEquals("42", reports.get("f_promise"), msg);
      assertEquals("TRUE", reports.get("f_integer"), msg);
      assertEquals("TRUE", reports.get("f_vector"), msg);
      assertNotNull(reports.get("original_string"), msg);
      assertEquals(reports.get("original_string"), reports.get("f_string"), msg);
      assertEquals("\"optimized\"", reports.get("f_tier_end"), msg);

      var compiles = server.closureCacheStats().minus(closures).loadCount();
      assertEquals(1, compiles, "The server must compile one module, for `f`. " + msg);
      // Only a module with stubs (with a recording) is registered.
      assertTrue(made.size() <= 1, "The server registered more than `f`'s module: " + made);
      for (var key : made) {
        assertFalse(key.client().isEmpty(), "The client must name itself");
        var entry = Objects.requireNonNull(modules.get(key.client(), key.id()));
        synchronized (entry.session()) {
          var names =
              entry.session().module().localFunctions().stream()
                  .map(fn -> fn.name().name())
                  .toList();
          assertTrue(
              names.contains(CompileService.ROOT), "No root function in the module: " + names);
        }
      }
    } finally {
      made.forEach(k -> modules.remove(k.client(), k.id()));
    }
  }

  /// The modules registered since `before`.
  private static List<FirModules.Key> newModules(FirModules modules, Set<FirModules.Key> before) {
    return modules.keys().stream().filter(key -> !before.contains(key)).toList();
  }

  /// Two R processes that run the same script send the same closure, so their modules have the same
  /// id, and the second process compiles nothing: it gets the first one's response if the module
  /// has no stub (without a recording), else its own session with the first one's object file.
  /// The threshold is one no other test uses, so the first process compiles.
  @Test
  void sharedByProcesses() throws Exception {
    var server = FirTestServer.instance();
    var modules = server.firModules();
    var before = Set.copyOf(modules.keys());
    var closures = server.closureCacheStats();
    var firstOutput = runR(SCRIPT.formatted(4, server.port()));
    var first = newModules(modules, before);
    var firstClosures = server.closureCacheStats().minus(closures);
    var objects = server.objectCacheStats();
    closures = server.closureCacheStats();
    var secondOutput = runR(SCRIPT.formatted(4, server.port()));
    var secondObjects = server.objectCacheStats().minus(objects);
    var secondClosures = server.closureCacheStats().minus(closures);
    var made = newModules(modules, before);
    try {
      var firstReports = reports(firstOutput);
      assertEquals("42", firstReports.get("f_eager"), firstOutput);
      assertEquals("42", firstReports.get("f_promise"), firstOutput);
      assertEquals("TRUE", firstReports.get("f_vector"), firstOutput);
      assertEquals(firstReports, reports(secondOutput), secondOutput);
      assertEquals(1, firstClosures.loadCount(), firstClosures::toString);
      // Only a module with stubs is registered.
      if (first.isEmpty()) {
        assertEquals(List.of(), made);
        assertEquals(1, secondClosures.hitCount(), secondClosures::toString);
        assertEquals(0, secondObjects.requestCount(), secondObjects::toString);
      } else {
        assertEquals(2, made.size(), made::toString);
        assertNotEquals(made.getFirst().client(), made.getLast().client());
        assertEquals(made.getFirst().id(), made.getLast().id());
        assertTrue(secondObjects.requestCount() > 0, secondObjects::toString);
        assertEquals(0, secondObjects.loadCount(), secondObjects::toString);
      }
    } finally {
      made.forEach(k -> modules.remove(k.client(), k.id()));
    }
  }

  /// Every `@key=value` line of `output`.
  private static Map<String, String> reports(String output) {
    var reports = new LinkedHashMap<String, String>();
    output
        .lines()
        .filter(line -> line.startsWith("@") && line.contains("="))
        .forEach(
            line -> {
              var eq = line.indexOf('=');
              reports.put(line.substring(1, eq), line.substring(eq + 1));
            });
    return reports;
  }

  /// Run `script` in a new R process in which GNU-R's JIT hands every closure to its compile hook
  /// on its first call, and return what it printed.
  private static String runR(String script) throws IOException, InterruptedException {
    var scriptFile = Files.createTempFile("jit-tiering", ".R");
    try {
      Files.writeString(scriptFile, script);
      var builder =
          new ProcessBuilder(AppConfig.R_BIN, "--slave", "--vanilla", "-f", scriptFile.toString())
              .redirectErrorStream(true);
      builder.environment().remove("R_HOME");
      builder.environment().put("R_JIT_STRATEGY", "3");
      try (var process = builder.start()) {
        // Read on another thread, so a hung R still lets the timeout below fire.
        var output = new StringBuilder();
        var reader =
            Thread.ofVirtual()
                .start(
                    () -> {
                      try (var in = process.inputReader()) {
                        in.lines().forEach(line -> output.append(line).append('\n'));
                      } catch (IOException e) {
                        output.append("<failed to read R's output: ").append(e).append(">\n");
                      }
                    });
        if (!process.waitFor(40, TimeUnit.SECONDS)) {
          process.destroyForcibly();
          reader.join();
          throw new AssertionError("R timed out. Output:\n" + output);
        }
        reader.join();
        assertEquals(0, process.exitValue(), "R failed. Output:\n" + output);
        return output.toString();
      }
    } finally {
      Files.deleteIfExists(scriptFile);
    }
  }
}
