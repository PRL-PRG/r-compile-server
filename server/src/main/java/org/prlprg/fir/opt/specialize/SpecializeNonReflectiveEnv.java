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
import org.prlprg.fir.analyze.resolve.EnvironmentLiveness;
import org.prlprg.fir.analyze.resolve.EnvironmentLiveness.EnvRange;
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
import org.prlprg.fir.ir.instruction.Deopt;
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
import org.prlprg.sexp.LangSXP;
import org.prlprg.sexp.RegSymSXP;
import org.prlprg.sexp.SEXP;
import org.prlprg.sexp.StrSXP;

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
/// [eager][Promise#eager] first ([#eagerValue]), or the environment isn't marked.
public record SpecializeNonReflectiveEnv(int threshold) implements SpecializeOptimization {
  private static final Set<String> ASSIGNMENTS =
      Set.of("<-", "=", "<<-", "for", "assign", "delayedAssign");

  @Override
  public AnalysisTypes analyses() {
    return new AnalysisTypes(InferType.class, CfgReachability.class, EnvironmentLiveness.class);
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
        || feedback.isPartial()
        || feedback.reflectiveEnvs.contains(statement)) {
      return Result.UNCHANGED;
    }

    var promises = symbolPromisesToOpaqueCallees(scope).toList();
    if (!promises.isEmpty()) {
      // The eager forms rely on the speculation, so analyze the version as if the env were marked.
      // All or nothing: replace the symbol promises only if every one can be.
      var eagerValues = new LinkedHashMap<Statement, Argument>();
      statement.setExpression(new MkEnv(MkEnvType.NON_REFLECTIVE));
      try {
        var origins = new OriginAnalysis(scope);
        for (var promise : promises) {
          var value = eagerValue(promise, statement, scope, origins, analyses);
          if (value == null) {
            return Result.UNCHANGED;
          }
          eagerValues.put(promise, value);
        }
      } finally {
        statement.setExpression(new MkEnv(MkEnvType.REGULAR));
      }
      eagerValues.forEach(
          (promise, value) -> nonLocal.replace(promise, eagerForm(promise, value, scope)));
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

  /// The value of the [eager][Promise#eager] form of the promise of a symbol `x` that `statement`
  /// creates, if it gives the same value whenever it's forced, and `missing` sees no difference:
  /// - the promise is in the version's body, and `mkEnv`'s environment is the innermost there;
  /// - `x` isn't a parameter, whose binding may have GNU-R's `MISSING` mark;
  /// - `x`'s origin there is a SEXP constant or a register of the body, of the promise's type;
  /// - in the version, no store of `x` is reachable from the promise, or is in a promise or a
  ///   closure, and no promise that may deoptimize has a source expression that assigns `x`;
  /// - the baseline, where a deoptimization continues, stores `x` once, in its body and not in a
  ///   loop, and has no closure that may store `x`.
  private static @Nullable Argument eagerValue(
      Statement statement,
      Statement mkEnv,
      Abstraction scope,
      OriginAnalysis origins,
      Analyses analyses) {
    var promise = (Promise) statement.expression();
    var name = ((RegSymSXP) promise.expr()).name();
    var variable = Variable.named(name);
    var bb = statement.parentBB();
    var body = scope.body();
    var function =
        scope.module().localFunctions().stream()
            .filter(f -> f.versions().stream().anyMatch(v -> v == scope))
            .findFirst()
            .orElse(null);
    if (bb == null
        || bb.owner() != body
        || analyses.get(EnvironmentLiveness.class).envsAt(bb, statement.indexInBB()).stream()
                .reduce((_, inner) -> inner)
                .map(EnvRange::mk)
                .orElse(null)
            != mkEnv
        || function == null
        || function.parameterNames().contains(variable)
        || !function.baseline().isEvaluated()) {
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
                    || closureMayStore(s, variable, closureFunctions)
                    || (s.expression() instanceof Promise p
                        && p.code().bbs().stream()
                            .anyMatch(b -> b.jump().expression() instanceof Deopt)
                        && p.expr() != null
                        && assigns(p.expr(), name)))) {
      return null;
    }

    var baseline = function.baseline();
    var baselineStores = statements(baseline).filter(s -> isStore(s, variable)).toList();
    if (baselineStores.size() != 1
        || statements(baseline).anyMatch(s -> closureMayStore(s, variable, closureFunctions))) {
      return null;
    }
    var storeBb = Objects.requireNonNull(baselineStores.getFirst().parentBB());
    var baselineReachability = new CfgReachability(baseline.body());
    return storeBb.owner() == baseline.body()
            && storeBb.successors().stream()
                .noneMatch(b -> baselineReachability.maySucceed(b).contains(storeBb))
        ? origin
        : null;
  }

  private static Promise eagerForm(Statement statement, Argument value, Abstraction scope) {
    var promise = (Promise) statement.expression();
    var code = new CFG(scope);
    code.entry().setJump(new Jump(new Return(), List.of(value)));
    return new Promise(promise.valueType(), promise.effects(), code, false, promise.expr(), true);
  }

  /// Whether R code `sexp` assigns the variable `name` (`<-`, `=`, `<<-`, `for`, `assign`,
  /// `delayedAssign`), also in a complex assignment or a function it defines.
  private static boolean assigns(SEXP sexp, String name) {
    return sexp instanceof LangSXP lang
        && ((lang.fun() instanceof RegSymSXP fun
                && ASSIGNMENTS.contains(fun.name())
                && !lang.args().isEmpty()
                && isAssignmentTarget(lang.args().get(0).value(), name))
            || assigns(lang.fun(), name)
            || lang.args().stream().anyMatch(arg -> assigns(arg.value(), name)));
  }

  private static boolean isAssignmentTarget(SEXP target, String name) {
    return switch (target) {
      case RegSymSXP symbol -> symbol.name().equals(name);
      case StrSXP string -> string.size() == 1 && string.get(0).equals(name);
      case LangSXP lang ->
          !lang.args().isEmpty() && isAssignmentTarget(lang.args().get(0).value(), name);
      default -> false;
    };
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
