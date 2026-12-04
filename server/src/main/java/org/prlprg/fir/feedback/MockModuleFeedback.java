package org.prlprg.fir.feedback;

import java.util.HashMap;
import java.util.Map;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.fir.parseprint.ModuleFeedbackParseContext;
import org.prlprg.fir.parseprint.ModuleFeedbackPrintContext;
import org.prlprg.parseprint.Parser;
import org.prlprg.parseprint.PrintMethod;
import org.prlprg.parseprint.Printer;
import org.prlprg.util.Pair;

/// [ModuleFeedback] implemented by a simple hash-map.
public class MockModuleFeedback implements ModuleFeedback {
  private final Module module;
  private final Map<Abstraction, AbstractionFeedback> feedbacks = new HashMap<>();
  /// Not printed, so [#copyFor(Module)] and [#deepCopy(Module, MockModuleFeedback)] drop it.
  private boolean recordsSubscripts = true;

  /// Deep copy the module and its feedback together
  public static Pair<Module, MockModuleFeedback> deepCopy(
      Module module, MockModuleFeedback feedback) {
    var moduleCopy = module.deepCopy();
    var feedbackCopy =
        Parser.fromString(
            feedback.toString(),
            MockModuleFeedback.class,
            new ModuleFeedbackParseContext(moduleCopy));
    return Pair.of(moduleCopy, feedbackCopy);
  }

  public MockModuleFeedback(Module module) {
    this.module = module;
  }

  /// A copy of this feedback for `module`, which must have every function and version this has
  /// feedback for, with the same registers.
  ///
  /// This evaluates those versions (unless the feedback is only for their parameters).
  public MockModuleFeedback copyFor(Module module) {
    return Parser.fromString(
        toString(), MockModuleFeedback.class, new ModuleFeedbackParseContext(module));
  }

  public Module module() {
    return module;
  }

  public boolean recordedAny(Abstraction scope) {
    return feedbacks.containsKey(scope);
  }

  @Override
  public AbstractionFeedback get(Abstraction scope) {
    return feedbacks.computeIfAbsent(scope, _ -> new AbstractionFeedback(this));
  }

  @Override
  public void copyTo(Abstraction dst, Abstraction src) {
    var srcFeedback = feedbacks.get(src);
    if (srcFeedback == null) {
      return;
    }
    feedbacks.put(dst, srcFeedback.copy(src, dst));
  }

  /// Mark every recorded version [partial][AbstractionFeedback#markPartial()] if none is, for
  /// feedback of a run that stopped early but was recorded before versions were marked.
  public void markAllPartialIfNone() {
    if (feedbacks.values().stream().noneMatch(AbstractionFeedback::isPartial)) {
      feedbacks.values().forEach(AbstractionFeedback::markPartial);
    }
  }

  /// Record that the run that recorded this didn't record subscripts (see
  /// [#recordsSubscripts()]).
  public void markWithoutSubscripts() {
    recordsSubscripts = false;
  }

  @Override
  public boolean recordsSubscripts() {
    return recordsSubscripts;
  }

  @Override
  public void resetCalls() {
    for (var feedback : feedbacks.values()) {
      feedback.resetCalls();
    }
  }

  /// Feedback can be printed without any surrounding information (constants are printed in full),
  /// so this forwards to [ModuleFeedbackPrintContext] and callers can just `p.print(feedback)`.
  @PrintMethod
  private void print(Printer p) {
    p.withContext(new ModuleFeedbackPrintContext()).print(this);
  }

  @Override
  public String toString() {
    return Printer.toString(this, new ModuleFeedbackPrintContext());
  }

  /// Two feedbacks are equal iff they record the same feedback for the same functions.
  ///
  /// Compared via the printed representation, which is keyed by function name and signature rather
  /// than [Abstraction] identity, so it's stable across separately-built modules (e.g. comparing an
  /// optimized module's eval feedback against the unoptimized oracle's).
  @Override
  public boolean equals(Object o) {
    return o instanceof MockModuleFeedback other && toString().equals(other.toString());
  }

  @Override
  public int hashCode() {
    return toString().hashCode();
  }
}
