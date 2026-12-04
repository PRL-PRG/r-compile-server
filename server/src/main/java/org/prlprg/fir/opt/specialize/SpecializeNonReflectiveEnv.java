package org.prlprg.fir.opt.specialize;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.prlprg.fir.GlobalModules;
import org.prlprg.fir.analyze.Analyses;
import org.prlprg.fir.analyze.AnalysisTypes;
import org.prlprg.fir.analyze.cfg.CfgReachability;
import org.prlprg.fir.analyze.resolve.OriginAnalysis;
import org.prlprg.fir.analyze.type.InferType;
import org.prlprg.fir.feedback.AbstractionFeedback;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.argument.Argument;
import org.prlprg.fir.ir.argument.Constant;
import org.prlprg.fir.ir.argument.Read;
import org.prlprg.fir.ir.callee.Callee;
import org.prlprg.fir.ir.callee.DynamicCallee;
import org.prlprg.fir.ir.callee.StaticFnCallee;
import org.prlprg.fir.ir.cfg.BB;
import org.prlprg.fir.ir.cfg.CFG;
import org.prlprg.fir.ir.expression.Call;
import org.prlprg.fir.ir.expression.Closure;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.expression.MkEnv.MkEnvType;
import org.prlprg.fir.ir.expression.MkVector;
import org.prlprg.fir.ir.expression.Promise;
import org.prlprg.fir.ir.expression.ReflectiveStore;
import org.prlprg.fir.ir.expression.Store;
import org.prlprg.fir.ir.instruction.Jump;
import org.prlprg.fir.ir.instruction.Return;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.ir.module.Function;
import org.prlprg.fir.ir.value.Value;
import org.prlprg.fir.ir.variable.AssigneeOf;
import org.prlprg.fir.ir.variable.BlockParameter;
import org.prlprg.fir.ir.variable.NamedVariable;
import org.prlprg.fir.ir.variable.Register;
import org.prlprg.fir.ir.variable.Variable;
import org.prlprg.sexp.RegSymSXP;

/// Optimization that marks [MkEnv]s as [MkEnvType#NON_REFLECTIVE] when feedback indicates their
/// environments were never reflectively accessed.
///
/// `threshold` is the minimum number of recorded calls for the absence of a reflective access to
/// be trusted: this speculation isn't guarded by a checkpoint (a wrong speculation crashes at
/// runtime instead of deoptimizing), so we only speculate on versions that were profiled enough.
///
/// Feedback doesn't see into an opaque callee: a dynamic callee, or a GNU-R base closure. Such a
/// callee may call `missing` on a promise of a symbol, and GNU-R then reads the symbol's binding
/// in the promise's environment (a reflective access). So the version must make each such promise
/// [eager][Promise#eager] first ([#eagerForm]), or the environment isn't marked.
public record SpecializeNonReflectiveEnv(int threshold) implements SpecializeOptimization {
  @Override
  public AnalysisTypes analyses() {
    return new AnalysisTypes(InferType.class, CfgReachability.class);
  }

  @Override
  public Result run(
      BB bb,
      int index,
      Statement statement,
      Abstraction scope,
      AbstractionFeedback feedback,
      Analyses analyses,
      NonLocalSpecializations nonLocal,
      DeferredInsertions defer) {
    if (!(statement.expression() instanceof MkEnv(var type)) || type != MkEnvType.REGULAR) {
      return Result.UNCHANGED;
    }

    // Only specialize if we have feedback that specifies this env wasn't reflectively accessed.
    // Without enough recorded calls, or if they may have stopped early, the absence of a
    // reflective access isn't reliable.
    if (feedback.numCalls() < threshold
        || feedback.module().isPartial()
        || feedback.reflectiveEnvs.contains(statement)) {
      return Result.UNCHANGED;
    }

    var promises = symbolPromisesToOpaqueCallees(scope).toList();
    if (!promises.isEmpty()) {
      // The eager forms rely on the speculation, so analyze the version as if the env were marked.
      // All or nothing: replace the symbol promises only if every one can be.
      var eagerForms = new LinkedHashMap<Statement, Promise>();
      statement.setExpression(new MkEnv(MkEnvType.NON_REFLECTIVE));
      try {
        var origins = new OriginAnalysis(scope);
        for (var promise : promises) {
          var eagerForm = eagerForm(promise, scope, origins, analyses);
          if (eagerForm == null) {
            return Result.UNCHANGED;
          }
          eagerForms.put(promise, eagerForm);
        }
      } finally {
        statement.setExpression(new MkEnv(MkEnvType.REGULAR));
      }
      eagerForms.forEach(nonLocal::replace);
    }

    return new Result.SetExpression(new MkEnv(MkEnvType.NON_REFLECTIVE));
  }

  private static Stream<Statement> symbolPromisesToOpaqueCallees(Abstraction scope) {
    return statements(scope)
        .filter(s -> s.expression() instanceof Call(var callee) && isOpaque(callee))
        .flatMap(s -> s.args().stream().skip(1))
        .flatMap(SpecializeNonReflectiveEnv::symbolPromises)
        .distinct();
  }

  private static boolean isOpaque(Callee callee) {
    return switch (callee) {
      case DynamicCallee _ -> true;
      case StaticFnCallee c -> GlobalModules.isBaseClosure(c.function());
      default -> false;
    };
  }

  /// The definitions of the non-eager promises of a symbol that `arg` is or has (e.g. in `...`).
  private static Stream<Statement> symbolPromises(Argument arg) {
    if (!(arg.variable() instanceof AssigneeOf assignee)) {
      return Stream.empty();
    }
    var definition = assignee.statement();
    return switch (definition.expression()) {
      case Promise promise when promise.expr() instanceof RegSymSXP && !promise.eager() ->
          Stream.of(definition);
      case MkVector _ ->
          definition.args().stream().flatMap(SpecializeNonReflectiveEnv::symbolPromises);
      default -> Stream.empty();
    };
  }

  /// The eager form of the promise of a symbol `x` that `statement` creates, if it gives the same
  /// value whenever it's forced, and `missing` sees no difference:
  /// - the promise is in the version's body;
  /// - `x` isn't a parameter, whose binding may have GNU-R's `MISSING` mark;
  /// - `x`'s origin there is a SEXP constant or a register of the body, of the promise's type;
  /// - no store of `x` is reachable from the promise, or is in a promise or a closure.
  private static @Nullable Promise eagerForm(
      Statement statement, Abstraction scope, OriginAnalysis origins, Analyses analyses) {
    var promise = (Promise) statement.expression();
    var name = ((RegSymSXP) promise.expr()).name();
    var variable = Variable.named(name);
    var bb = statement.parentBB();
    var body = scope.body();
    if (bb == null
        || bb.owner() != body
        || scope.module().localFunctions().stream()
            .anyMatch(
                f ->
                    f.parameterNames().contains(variable)
                        && f.versions().stream().anyMatch(v -> v == scope))) {
      return null;
    }

    var origin = origins.get(bb, statement.indexInBB(), variable);
    var type = origin == null ? null : analyses.get(InferType.class).of(origin);
    if (!(origin instanceof Constant(Value.Sexp _)
            || (origin instanceof Read(var register) && isDefinedIn(register, body)))
        || type == null
        || !type.isSubtypeOf(promise.valueType())) {
      return null;
    }

    var reachability = analyses.get(body, CfgReachability.class);
    var closureFunctions = new LinkedHashSet<Function>();
    if (statements(scope)
        .anyMatch(
            s ->
                (isStore(s, variable)
                        && (Objects.requireNonNull(s.parentBB()).owner() != body
                            || reachability.isReachable(statement, s)))
                    || closureMayStore(s, variable, closureFunctions))) {
      return null;
    }

    var code = new CFG(scope);
    code.entry().setJump(new Jump(new Return(), List.of(origin)));
    return new Promise(promise.valueType(), promise.effects(), code, false, promise.expr(), true);
  }

  private static boolean isDefinedIn(Register register, CFG cfg) {
    var bb =
        switch (register) {
          case AssigneeOf a -> a.statement().parentBB();
          case BlockParameter p -> p.owner();
          default -> null;
        };
    return bb != null && bb.owner() == cfg;
  }

  private static boolean isStore(Statement statement, NamedVariable variable) {
    return switch (statement.expression()) {
      case Store(_, var stored) -> stored.equals(variable);
      case ReflectiveStore(var stored) -> stored.equals(variable);
      default -> false;
    };
  }

  /// Whether `statement` makes a closure over the environment whose code (or that of a closure it
  /// makes) may store `variable`. A function in `seen` is already checked.
  private static boolean closureMayStore(
      Statement statement, NamedVariable variable, Set<Function> seen) {
    return statement.expression() instanceof Closure(var isStatic, var ref)
        && !isStatic
        && seen.add(ref.get())
        && ref.get().versions().stream()
            .anyMatch(
                v ->
                    !v.isEvaluated()
                        || statements(v)
                            .anyMatch(
                                s -> isStore(s, variable) || closureMayStore(s, variable, seen)));
  }

  private static Stream<Statement> statements(Abstraction scope) {
    return scope
        .streamCfgs()
        .flatMap(cfg -> cfg.bbs().stream())
        .flatMap(b -> b.statements().stream());
  }
}
