package org.prlprg.fir.opt.specialize;

import static org.junit.jupiter.api.Assertions.*;
import static org.prlprg.fir.check.Checker.checkAll;

import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.prlprg.fir.feedback.AbstractionFeedback;
import org.prlprg.fir.ir.ParseUtil;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.ir.module.Function;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.fir.ir.variable.Variable;
import org.prlprg.fir.opt.Specialize;
import org.prlprg.parseprint.Printer;

class SpecializeNonReflectiveEnvTest {
  private final Specialize optimization = new Specialize(new SpecializeNonReflectiveEnv(1));

  @Test
  void notReflectiveInFeedback_marked() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            () --> I {
              mkenv;
              popenv;
              return <int 0>;
            }
            """);
    var feedback = recordedFeedback(abstraction);

    assertTrue(
        optimization.run(null, feedback, abstraction), "optimization should report a change");

    var printed = Printer.toString(abstraction);
    assertTrue(printed.contains("mkenv~"), "mkenv should be non-reflective; printed:\n" + printed);
  }

  @Test
  void reflectiveInFeedback_notMarked() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            () --> I {
              mkenv;
              popenv;
              return <int 0>;
            }
            """);
    var feedback = recordedFeedback(abstraction);
    feedback.reflectiveEnvs.add(mkEnvPosition(abstraction));

    assertFalse(
        optimization.run(null, feedback, abstraction),
        "reflectively-accessed env should not be marked");

    var printed = Printer.toString(abstraction);
    assertFalse(printed.contains("mkenv~"), "mkenv should remain regular; printed:\n" + printed);
  }

  @Test
  void partialFeedback_notMarked() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            () --> I {
              mkenv;
              popenv;
              return <int 0>;
            }
            """);
    var feedback = recordedFeedback(abstraction);
    feedback.markPartial();

    assertFalse(
        optimization.run(null, feedback, abstraction), "partial feedback should not mark the env");
  }

  @Test
  void belowThreshold_notMarked() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            () --> I {
              mkenv;
              popenv;
              return <int 0>;
            }
            """);
    var thresholdOptimization = new Specialize(new SpecializeNonReflectiveEnv(2));
    var feedback = recordedFeedback(abstraction);

    assertFalse(
        thresholdOptimization.run(null, feedback, abstraction),
        "below the threshold, the env should not be marked");

    var printed = Printer.toString(abstraction);
    assertFalse(printed.contains("mkenv~"), "mkenv should remain regular; printed:\n" + printed);

    // A second recorded call reaches the threshold.
    feedback.recordCall();

    assertTrue(
        thresholdOptimization.run(null, feedback, abstraction),
        "at the threshold, the optimization should report a change");

    printed = Printer.toString(abstraction);
    assertTrue(printed.contains("mkenv~"), "mkenv should be non-reflective; printed:\n" + printed);
  }

  @Test
  void noFeedback_notMarked() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            () --> I {
              mkenv;
              popenv;
              return <int 0>;
            }
            """);
    // No recorded calls: the absence of a reflective access doesn't specify anything.
    var feedback = AbstractionFeedback.standaloneForTesting(abstraction);

    assertFalse(
        optimization.run(null, feedback, abstraction),
        "without feedback, the env should not be marked");

    var printed = Printer.toString(abstraction);
    assertFalse(printed.contains("mkenv~"), "mkenv should remain regular; printed:\n" + printed);
  }

  @Test
  void symbolPromiseToDynamicCallee_notMarked() {
    // The callee may call `missing` on the promise, which reads `x` in this environment.
    var abstraction = parseWithDynamicCallOfPromise("<sym x>");
    var feedback = recordedFeedback(abstraction);

    assertFalse(
        optimization.run(null, feedback, abstraction),
        "an env whose symbol promise reaches a dynamic callee should not be marked");

    var printed = Printer.toString(abstraction);
    assertFalse(printed.contains("mkenv~"), "mkenv should remain regular; printed:\n" + printed);
  }

  @Test
  void callPromiseToDynamicCallee_marked() {
    // `missing` only follows a promise of a symbol.
    var abstraction = parseWithDynamicCallOfPromise("<lang g(x)>");
    var feedback = recordedFeedback(abstraction);

    assertTrue(
        optimization.run(null, feedback, abstraction), "optimization should report a change");

    var printed = Printer.toString(abstraction);
    assertTrue(printed.contains("mkenv~"), "mkenv should be non-reflective; printed:\n" + printed);
  }

  @Test
  void symbolPromiseOfBodyRegister_madeEager() {
    var abstraction = parseWithSymbolPromise("", "y: V = dyn g();\n  st x = y;", "", "");
    var feedback = recordedFeedback(abstraction);

    assertTrue(
        optimization.run(null, feedback, abstraction), "optimization should report a change");

    var printed = Printer.toString(abstraction);
    assertTrue(printed.contains("mkenv~"), "mkenv should be non-reflective; printed:\n" + printed);
    assertTrue(
        printed.contains("prom=<V +>[<sym x>]{\n    return y;\n  };"),
        "the promise should be eager; printed:\n" + printed);
    assertTrue(checkAll(abstraction.module()), "the module should be valid:\n" + printed);
  }

  @Test
  void oneSymbolPromiseRejected_noneMadeEager() {
    // `w` has no known origin, so `x`'s promise must not become eager either.
    var abstraction =
        parseWithSymbolPromise(
            "",
            "y: V = dyn g();\n  st x = y;",
            """
            q: p(V +) = prom<V +>[<sym w>]{
              w1: * = ld w;
              w2: V = force? w1;
              return w2;
            };""",
            "s: V = dyn f(q);");
    assertTrue(checkAll(abstraction.module()), "the parsed module should be valid");

    assertStaysRegular(abstraction);
    assertTrue(
        checkAll(abstraction.module()),
        "the module should be valid:\n" + Printer.toString(abstraction));
  }

  @Test
  void symbolAssignedByDeoptPromise_notMarked() {
    // Forcing `q` evaluates its expression, which assigns `x`, in the environment.
    assertStaysRegular(
        parseWithSymbolPromise(
            "",
            "y: V = dyn g();\n  st x = y;",
            """
            q: p(V +) = prom<V +>[<lang `<-`(x, 2.0)>]{
              deopt 0 [];
            };
            s: V = dyn f(q);""",
            ""));
  }

  @Test
  void symbolStoredInBaselineLoop_notMarked() {
    // A deoptimization continues in the baseline, which can store `x` again.
    var module =
        ParseUtil.parseModule(
            """
            fun main() {
              () -+> V {
                mkenv;
                g: cls = ldf g;
                goto L1();
              L1():
                y: V = dyn g();
                st x = y;
                if TRUE then L1() else L2();
              L2():
                popenv;
                return y;
              }
              () -+> V {
                mkenv;
                g: cls = ldf g;
                f: cls = ldf f;
                y: V = dyn g();
                st x = y;
                p: p(V +) = prom<V +>[<sym x>]{
                  return y;
                };
                r: V = dyn f(p);
                popenv;
                return r;
              }
            }
            """);
    var versions = mainOf(module).versions();
    assertEquals(2, versions.size());
    assertStaysRegular(
        versions.stream().filter(v -> v != mainOf(module).baseline()).findFirst().orElseThrow());
  }

  @Test
  void symbolPromiseOfParameter_notMarked() {
    assertStaysRegular(parseWithSymbolPromise("y:V", "st x = y;", "", ""));
  }

  @Test
  void symbolNamesParameter_notMarked() {
    // A parameter's binding may have GNU-R's `MISSING` mark (a default).
    var module =
        ParseUtil.parseModule(
            """
            fun main(x) {
              (x:*) -+> V {
                mkenv;
                g: cls = ldf g;
                f: cls = ldf f;
                y: V = dyn g();
                st x = y;
                p: p(V +) = prom<V +>[<sym x>]{
                  return y;
                };
                r: V = dyn f(p);
                popenv;
                return r;
              }
            }
            """);
    assertStaysRegular(mainOf(module).baseline());
  }

  @Test
  void symbolStoredAfterPromise_notMarked() {
    assertStaysRegular(
        parseWithSymbolPromise(
            "", "y: V = dyn g();\n  st x = y;", "", "z: V = dyn g();\n  st x = z;"));
  }

  @Test
  void symbolStoredInSiblingPromise_notMarked() {
    assertStaysRegular(
        parseWithSymbolPromise(
            "",
            "y: V = dyn g();\n  st x = y;",
            """
            q: p(V +) = prom<V +>[<lang h()>]{
              z: V = dyn g();
              st x = z;
              return z;
            };
            s: V = dyn f(q);""",
            ""));
  }

  private void assertStaysRegular(Abstraction abstraction) {
    optimization.run(null, recordedFeedback(abstraction), abstraction);

    var printed = Printer.toString(abstraction);
    assertFalse(printed.contains("mkenv~"), "mkenv should remain regular; printed:\n" + printed);
    assertFalse(printed.contains("prom="), "no promise should be eager; printed:\n" + printed);
  }

  /// The baseline of `main(parameters)` (e.g. `y:V`), which runs `before`, makes a promise of `x`,
  /// runs `sibling`, passes the promise to a dynamic callee, then runs `after`.
  private static Abstraction parseWithSymbolPromise(
      String parameters, String before, String sibling, String after) {
    var names = parameters.replaceAll(":[^,]*", "");
    var module =
        ParseUtil.parseModule(
            """
        fun main(%s) {
        (%s) -+> V {
          mkenv;
          g: cls = ldf g;
          f: cls = ldf f;
          %s
          p: p(V +) = prom<V +>[<sym x>]{
            x1: * = ld x;
            x2: V = force? x1;
            return x2;
          };
          %s
          r: V = dyn f(p);
          %s
          popenv;
          return r;
        }
        }
        """
                .formatted(names, parameters, before, sibling, after));
    return mainOf(module).baseline();
  }

  private static Function mainOf(Module module) {
    return Objects.requireNonNull(module.localFunction(Variable.named("main")));
  }

  private static Abstraction parseWithDynamicCallOfPromise(String promiseExpr) {
    return ParseUtil.parseAbstraction(
        """
        () -+> V {
          mkenv;
          f: cls = ldf f;
          p: p(I -) = prom<I ->[%s]{
            return <int 1>;
          };
          r: V = dyn f(p);
          popenv;
          return r;
        }
        """
            .formatted(promiseExpr));
  }

  private static AbstractionFeedback recordedFeedback(Abstraction abstraction) {
    var feedback = AbstractionFeedback.standaloneForTesting(abstraction);
    feedback.recordCall();
    return feedback;
  }

  private static Statement mkEnvPosition(Abstraction abstraction) {
    var cfg = abstraction.body();
    for (var bb : cfg.bbs()) {
      for (var statement : bb.statements()) {
        if (statement.expression() instanceof MkEnv) {
          return statement;
        }
      }
    }
    throw new AssertionError("no mkenv in abstraction:\n" + Printer.toString(abstraction));
  }
}
