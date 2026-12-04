package org.prlprg.fir.opt.specialize;

import static org.junit.jupiter.api.Assertions.*;

import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.prlprg.fir.feedback.AbstractionFeedback;
import org.prlprg.fir.ir.ParseUtil;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.expression.Promise;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.opt.Specialize;
import org.prlprg.parseprint.Printer;

class SpecializeLocalPromiseTest {
  private final Specialize optimization = new Specialize(new SpecializeLocalPromise(1));

  private static final String SOURCE =
      """
      () -+> v1(I) {
        p:p(v1(I) -) = prom<v1(I) ->{ return <int 1>; };
        r:v1(I) = force p;
        return r;
      }
      """;

  @Test
  void notEscapingInFeedback_marked() {
    var abstraction = ParseUtil.parseAbstraction(SOURCE);
    var feedback = recordedFeedback(abstraction);

    assertTrue(
        optimization.run(null, feedback, abstraction), "optimization should report a change");

    var printed = Printer.toString(abstraction);
    assertTrue(printed.contains("prom-<"), "promise should be local; printed:\n" + printed);
  }

  @Test
  void escapingInFeedback_notMarked() {
    var abstraction = ParseUtil.parseAbstraction(SOURCE);
    var feedback = recordedFeedback(abstraction);
    feedback.escapingPromises.add(promisePosition(abstraction));

    assertFalse(
        optimization.run(null, feedback, abstraction), "escaping promise should not be marked");

    var printed = Printer.toString(abstraction);
    assertFalse(
        printed.contains("prom-<"), "promise should remain non-local; printed:\n" + printed);
  }

  @Test
  void partialFeedback_notMarked() {
    var abstraction = ParseUtil.parseAbstraction(SOURCE);
    var feedback = recordedFeedback(abstraction);
    feedback.markPartial();

    assertFalse(
        optimization.run(null, feedback, abstraction), "partial feedback should not mark it");
  }

  @Test
  void noFeedback_notMarked() {
    var abstraction = ParseUtil.parseAbstraction(SOURCE);
    // No recorded calls: the absence of a recorded escape doesn't specify anything.
    var feedback = AbstractionFeedback.standaloneForTesting(abstraction);

    assertFalse(
        optimization.run(null, feedback, abstraction),
        "without feedback, the promise should not be marked");

    var printed = Printer.toString(abstraction);
    assertFalse(
        printed.contains("prom-<"), "promise should remain non-local; printed:\n" + printed);
  }

  @Test
  void notRunWhileRecorded_notMarked() {
    // A promise that an optimization created after the feedback was recorded, such as the wrapper
    // that `StrictifyPromise` gives a value parameter.
    var abstraction = ParseUtil.parseAbstraction(SOURCE);
    var feedback = AbstractionFeedback.standaloneForTesting(abstraction);
    feedback.recordCall();

    assertFalse(
        optimization.run(null, feedback, abstraction),
        "a promise without recorded runs should not be marked");
  }

  @Test
  void unassigned_notMarked() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            () -+> v1(I) {
              prom<v1(I) ->{ return <int 1>; };
              return <int 1>;
            }
            """);
    var feedback = AbstractionFeedback.standaloneForTesting(abstraction);
    feedback.recordCall();

    assertFalse(
        optimization.run(null, feedback, abstraction),
        "a promise without an assignee should not be marked");
  }

  private static AbstractionFeedback recordedFeedback(Abstraction abstraction) {
    var feedback = AbstractionFeedback.standaloneForTesting(abstraction);
    feedback.recordCall();
    feedback.recordAssign(Objects.requireNonNull(promisePosition(abstraction).assignee()));
    return feedback;
  }

  private static Statement promisePosition(Abstraction abstraction) {
    var cfg = abstraction.body();
    for (var bb : cfg.bbs()) {
      for (var statement : bb.statements()) {
        if (statement.expression() instanceof Promise) {
          return statement;
        }
      }
    }
    throw new AssertionError("no promise in abstraction:\n" + Printer.toString(abstraction));
  }
}
