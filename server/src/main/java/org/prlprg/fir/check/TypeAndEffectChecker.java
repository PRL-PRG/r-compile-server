package org.prlprg.fir.check;

import java.util.List;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.prlprg.fir.analyze.type.InferEffects;
import org.prlprg.fir.analyze.type.InferType;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.argument.Argument;
import org.prlprg.fir.ir.argument.Constant;
import org.prlprg.fir.ir.argument.Consume;
import org.prlprg.fir.ir.argument.Read;
import org.prlprg.fir.ir.assumption.AssumeConstant;
import org.prlprg.fir.ir.assumption.AssumeFunction;
import org.prlprg.fir.ir.assumption.AssumeLoadFun;
import org.prlprg.fir.ir.assumption.AssumeLoadVar;
import org.prlprg.fir.ir.assumption.AssumeType;
import org.prlprg.fir.ir.assumption.Assumption;
import org.prlprg.fir.ir.callee.DynamicCallee;
import org.prlprg.fir.ir.callee.FallbackCallee;
import org.prlprg.fir.ir.callee.StaticFnCallee;
import org.prlprg.fir.ir.cfg.CFG;
import org.prlprg.fir.ir.cfg.cursor.CFGCursor;
import org.prlprg.fir.ir.expression.Assume;
import org.prlprg.fir.ir.expression.Call;
import org.prlprg.fir.ir.expression.Cast;
import org.prlprg.fir.ir.expression.Closure;
import org.prlprg.fir.ir.expression.Dup;
import org.prlprg.fir.ir.expression.Force;
import org.prlprg.fir.ir.expression.Load;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.expression.MkVector;
import org.prlprg.fir.ir.expression.Noop;
import org.prlprg.fir.ir.expression.PopEnv;
import org.prlprg.fir.ir.expression.Promise;
import org.prlprg.fir.ir.expression.ReflectiveLoad;
import org.prlprg.fir.ir.expression.ReflectiveStore;
import org.prlprg.fir.ir.expression.Store;
import org.prlprg.fir.ir.expression.Store.StoreType;
import org.prlprg.fir.ir.expression.SubscriptRead;
import org.prlprg.fir.ir.expression.SubscriptWrite;
import org.prlprg.fir.ir.instruction.Checkpoint;
import org.prlprg.fir.ir.instruction.Deopt;
import org.prlprg.fir.ir.instruction.Goto;
import org.prlprg.fir.ir.instruction.If;
import org.prlprg.fir.ir.instruction.Jump;
import org.prlprg.fir.ir.instruction.Raise;
import org.prlprg.fir.ir.instruction.Return;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.ir.instruction.Unreachable;
import org.prlprg.fir.ir.type.Concreteness;
import org.prlprg.fir.ir.type.Effects;
import org.prlprg.fir.ir.type.Kind.Dots;
import org.prlprg.fir.ir.type.Kind.PrimitiveScalar;
import org.prlprg.fir.ir.type.Kind.PrimitiveVector;
import org.prlprg.fir.ir.type.Ownership;
import org.prlprg.fir.ir.type.Repr;
import org.prlprg.fir.ir.type.Signature;
import org.prlprg.fir.ir.type.Type;
import org.prlprg.fir.ir.variable.NamedVariable;
import org.prlprg.fir.ir.variable.Register;
import org.prlprg.util.Strings;

/// Checks type and effect soundness.
///
/// Also checks that untyped expressions (e.g. no-ops and stores) aren't assigned
public final class TypeAndEffectChecker extends Checker {
  @Override
  public String name() {
    return "type";
  }

  @Override
  protected void doRun(Abstraction version) {
    checkSignature(version);

    // Check type and effects.
    new OnAbstraction(version).run();
  }

  /// The signature isn't lazy, so it's checked the same; and the fallback stands in for the body.
  @Override
  protected void doRunUnevaluated(Abstraction version) {
    checkSignature(version);

    new OnAbstraction(version).runFallback();
  }

  private void checkSignature(Abstraction version) {
    var function = function();
    if (function != null) {
      // Check guaranteed effects
      var baselineEffects = function.baseline().effects();
      if (!version.effects().isSubsetOf(baselineEffects)) {
        report(
            version,
            "Version's effects must be a subset of its function's baseline's effects: "
                + version.effects()
                + " doesn't subtype "
                + baselineEffects
                + "\nIn fun "
                + function.name()
                + "("
                + Strings.join(", ", function.parameterNames())
                + ") { ... }");
      }

      // Check parameter count
      if (version.parameters().size() != function.parameterNames().size()) {
        report(
            version,
            "Version has "
                + version.parameters().size()
                + " parameters, but function has "
                + function.parameterNames().size()
                + "\nIn fun "
                + function.name()
                + "("
                + Strings.join(", ", function.parameterNames())
                + ") { ... }");
      }

      // Check that versions with strictly worse parameters have strictly worse effects.
      var signature = version.signature();
      for (var worse : function.versions().tailSet(version)) {
        var worseSignature = worse.signature();
        if (signature.hasNarrowerParameters(worseSignature)
            && !signature.effects().isSubsetOf(worseSignature.effects())) {
          report(
              version,
              "Version has strictly narrower parameters than another, but not strictly narrower effects:"
                  + "\nThis version's signature: "
                  + signature
                  + "\nOther version's signature: "
                  + worseSignature
                  + "\nOther version:\n"
                  + worse);
        }
      }
    }
  }

  public static boolean assumeCanSucceed(Assumption assumption, Type argType) {
    var requiredType = requiredType(assumption);
    // Every runtime value's type is guaranteed to either be `argType` or a subtype.
    // Iff `requiredType` is disjoint, the assumption can't succeed.
    return argType.isSubtypeOf(requiredType) || requiredType.isSubtypeOf(argType);
  }

  /// Whether a value of `argType` can pass the assumption. Ownership is static, and two types that
  /// may be promises share the promise without effects.
  private static boolean assumeMayHold(Assumption assumption, Type argType) {
    var required = requiredType(assumption);
    var promisity = required.promisity();
    return (argType.kind().isSubtypeOf(required.kind())
            || required.kind().isSubtypeOf(argType.kind()))
        && !(argType.promisity().isValue() && promisity.isPromise())
        && !(argType.promisity().isPromise() && promisity.isValue());
  }

  private static Type requiredType(Assumption assumption) {
    return switch (assumption) {
      case AssumeType(var type) -> type;
      case AssumeConstant(var constant) -> constant.type();
      case AssumeFunction _ -> Type.CLOSURE;
      case AssumeLoadFun _, AssumeLoadVar _ ->
          throw new IllegalArgumentException("Assumption has no target, so this isn't called");
    };
  }

  private class OnAbstraction {
    final Abstraction scope;
    final InferType inferType;
    final InferEffects inferEffects;

    /// Whether the version's parameter types differ from its baseline's.
    final boolean hasNarrowerParameters;

    OnAbstraction(Abstraction scope) {
      this.scope = scope;
      inferType = new InferType(scope);
      inferEffects = new InferEffects(scope);
      var function = function();
      hasNarrowerParameters =
          function != null
              && !scope
                  .signature()
                  .parameterTypes()
                  .equals(function.baseline().signature().parameterTypes());
    }

    void run() {
      if (scope.isStub()) {
        return;
      }

      run(scope.body(), scope.streamRegisters());
    }

    void runFallback() {
      if (scope.fallback() != null) {
        run(scope.fallback(), scope.streamFallbackRegisters());
      }
    }

    private void run(CFG cfg, Stream<Register> registers) {
      var onCfg = new OnCfg(cfg);

      // Check register and named-variable type well-formedness
      registers.forEach(onCfg::checkWellFormedRegister);
      scope.namedVariableTypes().forEach(onCfg::checkWellFormedNamed);

      // Check return type well-formedness
      onCfg.checkWellFormed(scope.returnType());
      if (!scope.returnType().isValue()) {
        onCfg.report("Return type must be a value: " + scope.returnType());
      }

      // Check return type and effects are expected
      var returnType = inferType.of(cfg);
      var effects = inferEffects.of(cfg);
      onCfg.checkAssignment(returnType, scope.returnType(), "Return type mismatch");
      onCfg.checkSubEffects(effects, scope.effects(), "Function effects mismatch");

      // Check instruction invariants
      // Doesn't `streamCfgs` because `run` includes promises.
      onCfg.run();
    }

    class OnCfg {
      final CFGCursor cursor;

      OnCfg(CFG cfg) {
        cursor = new CFGCursor(cfg);
      }

      void run() {
        for (var bb : cursor.cfg().bbs()) {
          cursor.iterateBb(bb, this::run, this::run);
        }
      }

      void run(Statement statement) {
        if (statement.expression() instanceof Noop && statement.assignee() == null) {
          return;
        }

        var assignee = statement.assignee();

        check(statement);

        var type = inferType.of(statement);
        if (assignee != null) {
          if (type == null) {
            report("Can't assign this, it doesn't output a value: " + statement.expression());
          }

          var assigneeType = scope.typeOf(assignee);
          checkAssignment(type, assigneeType, "Can't assign it to " + assignee);
        }
      }

      void check(Statement statement) {
        var expression = statement.expression();
        var args = statement.args();
        if (!(expression instanceof Promise)) {
          for (var argument : args) {
            run(argument);
          }
        }

        switch (expression) {
          case Assume(var assumption) -> {
            Argument target =
                switch (assumption) {
                  case AssumeType _, AssumeConstant _, AssumeFunction _ -> args.getFirst();
                  case AssumeLoadVar _, AssumeLoadFun _ -> null;
                };
            if (target != null) {
              var argType = scope.typeOf(target);

              // A version's narrower parameter types can make an assumption that it copied from a
              // wider version fail in a branch that they make dead (e.g. `x ?: v1(R)` when
              // `missing(x)` is false, in the version for a missing `x`), also on a register
              // that they select (the promise of `x`'s default value, when `missing(x)` is true).
              if (!scope.parameters().contains(target.variable())
                  && !hasNarrowerParameters
                  && !assumeMayHold(assumption, argType)) {
                report(
                    "Assumption can't succeed, clearly we never recorded it ("
                        + target
                        + ": "
                        + argType
                        + ")");
              }
            }

            var function =
                switch (assumption) {
                  case AssumeFunction a -> a.function();
                  case AssumeLoadFun a -> a.function();
                  default -> null;
                };
            if (function != null && !function.canDispatch()) {
              report("Assume non-dispatchable function:\n" + function);
            }
          }
          case Call(var callee) -> {
            var closureOrCalleeArg = args.getFirst();
            var callArguments = args.subList(1, args.size());
            var argumentTypes = callArguments.stream().map(inferType::of).toList();

            switch (callee) {
              case StaticFnCallee(var functionRef, var isDispatch, var signature) -> {
                var function = functionRef.get();
                var version = function.guess(signature);

                if (version == null) {
                  report(
                      "Call to "
                          + function.name()
                          + " with signature "
                          + signature
                          + " has no minimum version");
                }

                if (isDispatch) {
                  if (!function.canDispatch()) {
                    report("Dispatch to non-dispatchable function:\n" + function);
                  } else if (signature.returnType().kind().repr() != Repr.SEXP) {
                    report("Dispatch to a version that doesn't return SEXP: " + signature);
                  }
                }

                var closureWithEnvType = scope.typeOf(closureOrCalleeArg);
                checkSubtype(
                    closureWithEnvType, Type.CLOSURE, "Environment provider must be a closure");

                checkArguments(signature, argumentTypes);
              }
              case FallbackCallee(var signature) -> {
                if (cursor.cfg() != scope.fallback()) {
                  report("Fallback call outside of a fallback's single block");
                }
                checkArguments(signature, argumentTypes);
              }
              case DynamicCallee(var argumentNames) -> {
                var calleeType = scope.typeOf(closureOrCalleeArg);
                if (!calleeType.isSubtypeOf(Type.CLOSURE)) {
                  report(
                      "Dynamic callee must be a closure, got "
                          + closureOrCalleeArg
                          + " {:"
                          + calleeType
                          + "}");
                }

                if (argumentNames.size() > argumentTypes.size()) {
                  report(
                      "Dynamic call has more argument names ("
                          + argumentNames.size()
                          + ") than arguments ("
                          + argumentTypes.size()
                          + ")");
                }
              }
            }
          }
          case Cast _ -> {}
          case Closure(_, var functionRef) -> {
            var function = functionRef.get();

            if (!function.canDispatch()) {
              report("Closure of non-dispatchable function:\n" + function);
            }
          }
          case Dup _ -> {
            var value = args.getFirst();
            var type = scope.typeOf(value);

            if (!type.isValue() || !(type.kind() instanceof PrimitiveVector)) {
              report("Can't dup non-vector, got " + value + " {:" + type + "}");
            }
          }
          case Force(var isMaybe) -> {
            if (isMaybe) {
              break;
            }

            var value = args.getFirst();
            var type = scope.typeOf(value);

            if (!type.isPromise()) {
              report("Can't force non-(definite-)promise, got " + type);
            }
          }
          case Load _ -> {}
          case MkVector(var kind, var elementNames) -> {
            switch (kind) {
              case PrimitiveVector(var isScalar, var primitiveKind) -> {
                if (isScalar) {
                  report("`box` is required to create typed size-1 vectors (i.e. boxed scalars)");
                }

                var elementType = Type.primitiveScalar(primitiveKind);

                for (var i = 0; i < args.size(); i++) {
                  if (elementNames.get(i).isPresent()) {
                    report("Element of primitive vector can't be named: at " + i);
                  }

                  var type = scope.typeOf(args.get(i));
                  checkSubtype(type, elementType, "Type mismatch in element " + i);
                }
              }
              case Dots _ -> {}
              default -> report("Can't create a vector of kind " + kind);
            }
          }
          case MkEnv _, Noop _, PopEnv _ -> {}
          case Promise(
                  var expectedInnerType,
                  var expectedEffects,
                  var promiseCode,
                  _,
                  var expr,
                  var eager) -> {
            checkWellFormed(expectedInnerType);
            if (!expectedInnerType.isValue()) {
              report(
                  "Promise inner type must be a value (in <"
                      + expectedInnerType
                      + " "
                      + expectedEffects
                      + ">)");
            }
            if (expectedInnerType.kind().repr() != Repr.SEXP) {
              report(
                  "Promise inner type must be a SEXP (in <"
                      + expectedInnerType
                      + " "
                      + expectedEffects
                      + ">)");
            }
            if (expectedInnerType.ownership() != Ownership.SHARED) {
              report(
                  "Promise inner type must be shared (in <"
                      + expectedInnerType
                      + " "
                      + expectedEffects
                      + ">)");
            }

            new OnCfg(promiseCode).run();
            if (eager && (expr == null || ((Promise) expression).wrappedValue() == null)) {
              report("An eager promise needs an expression, and its body must only return a value");
            }

            var actualInnerType = inferType.of(promiseCode);
            var actualEffects = inferEffects.of(promiseCode);

            checkAssignment(actualInnerType, expectedInnerType, "Promise inner type mismatch");
            checkSubEffects(actualEffects, expectedEffects, "Promise effects mismatch");
          }
          case ReflectiveLoad _ -> {
            var promise = args.getFirst();
            var promiseType = scope.typeOf(promise);
            if (!promiseType.isPromise()) {
              report(
                  "Reflective read target must be a promise, got "
                      + promise
                      + " {:"
                      + promiseType
                      + "}");
            }
          }
          case ReflectiveStore _ -> {
            var promise = args.getFirst();
            var promiseType = scope.typeOf(promise);
            if (!promiseType.isPromise()) {
              report(
                  "Reflective write target must be a promise, got "
                      + promise
                      + " {:"
                      + promiseType
                      + "}");
            }
          }
          case Store(var storeType, var variable) -> {
            if (storeType == StoreType.SUPER_VAR) {
              break;
            }

            var value = args.getFirst();
            var type = scope.typeOf(variable);
            var valueType = scope.typeOf(value);

            checkAssignment(valueType, type, "Can't assign " + value + " to " + variable);

            if (value instanceof Consume) {
              report(
                  "Never store a `consume` because the load can't be optimized. Instead, assign it to a register and store that.");
            }
          }
          case SubscriptRead _ -> {
            var target = args.getFirst();
            var index = args.get(1);
            var targetType = scope.typeOf(target);
            var indexType = scope.typeOf(index);

            if (!targetType.isValue() || !(targetType.kind() instanceof PrimitiveVector)) {
              report(
                  "Subscript read target must be a vector, got "
                      + target
                      + " {:"
                      + targetType
                      + "}");
            }

            checkSubtype(
                indexType,
                Type.INTEGER,
                "Subscript index must be an integer, got " + index + " {:" + indexType + "}");
          }
          case SubscriptWrite _ -> {
            var target = args.getFirst();
            var index = args.get(1);
            var value = args.get(2);
            var targetType = scope.typeOf(target);
            var indexType = scope.typeOf(index);
            var valueType = scope.typeOf(value);

            if (!targetType.isValue() || !(targetType.kind() instanceof PrimitiveVector)) {
              report(
                  "Subscript write target must be a vector, got "
                      + target
                      + " {:"
                      + targetType
                      + "}");
            }
            if (targetType.ownership() != Ownership.OWNED
                && targetType.ownership() != Ownership.FRESH) {
              report(
                  "Subscript write target must be owned or fresh, got "
                      + target
                      + " {:"
                      + targetType
                      + "}");
            }

            checkSubtype(indexType, Type.INTEGER, "Subscript index must be integer");

            if (!valueType.isValue() || !(valueType.kind() instanceof PrimitiveScalar)) {
              report(
                  "Subscript write value must be a primitive scalar, got "
                      + value
                      + " {:"
                      + valueType
                      + "}");
            }
            if (targetType.kind() instanceof PrimitiveVector(_, var targetKind)
                && valueType.kind() instanceof PrimitiveScalar(var valueKind)
                && targetKind != valueKind) {
              report(
                  "Subscript write kind mismatch: expected " + targetKind + ", got " + valueKind);
            }
          }
        }
      }

      void run(Argument argument) {
        switch (argument) {
          case Constant _, Read _ -> {}
          case Consume(var register) -> {
            var type = scope.typeOf(register);

            if (!type.isValue() || !(type.kind() instanceof PrimitiveVector)) {
              report("Can't consume non-(definite-)vector, got " + type);
            } else if (type.ownership() != Ownership.OWNED) {
              report("Can't consume non-owned vector, got " + type);
            }
          }
        }
      }

      void run(Jump jump) {
        // An owned phi can write its vector in place, so it must be given one that nothing else
        // holds (an owned register moves into it).
        for (var i = 0; i < jump.argCount(); i++) {
          var phi = jump.phiAt(i);
          var ownership = scope.typeOf(jump.arg(i)).ownership();
          if (phi != null
              && phi.type().ownership() == Ownership.OWNED
              && ownership != Ownership.OWNED
              && ownership != Ownership.FRESH) {
            report("Owned phi " + phi + " can't be given " + jump.arg(i) + " {:" + ownership + "}");
          }
        }

        switch (jump.expression()) {
          case Checkpoint _, Deopt _, Goto _, Return _, Unreachable _ -> {}
          case If _ -> {
            var condType = scope.typeOf(jump.arg(0));
            checkSubtype(condType, Type.BOOLEAN, "Type mismatch in condition");
          }
          case Raise _ -> {
            var valueType = scope.typeOf(jump.arg(0));
            checkSubtype(valueType, Type.STRING, "Type mismatch in raise");
          }
        }
      }

      void checkWellFormedRegister(Register register) {
        var type = register.type();
        if (!type.isWellFormed()) {
          report("Register type is not well-formed: " + register + ":" + type);
        }
        if (type.ownership() == Ownership.FRESH) {
          report("Registers can't be fresh: " + register + ":" + type);
        }
      }

      void checkWellFormedNamed(NamedVariable variable, Type type) {
        if (!type.isWellFormed()) {
          report("Named variable type is not well-formed: " + variable + ":" + type);
        }
        if (type.ownership() != Ownership.SHARED) {
          report("Named variables must be shared: " + variable + ":" + type);
        }
        if (type.concreteness() == Concreteness.DEFINITE) {
          report("Named variables can't have definite types: " + variable + ":" + type);
        }
      }

      void checkWellFormed(Type type) {
        if (!type.isWellFormed()) {
          report("Type is not well-formed: " + type);
        }
      }

      /// Check a call's arguments against its signature's parameters.
      void checkArguments(Signature signature, List<@Nullable Type> argumentTypes) {
        if (signature.parameterTypes().size() != argumentTypes.size()) {
          report(
              "Signature expects "
                  + signature.parameterTypes().size()
                  + " arguments, got "
                  + argumentTypes.size());
        }
        for (int i = 0;
            i < Math.min(signature.parameterTypes().size(), argumentTypes.size());
            i++) {
          var paramType = signature.parameterTypes().get(i);
          var argType = argumentTypes.get(i);
          checkMatches(argType, paramType, "Type mismatch in argument " + i + " (for signature)");
        }
      }

      void checkSubtype(@Nullable Type type, Type expected, String message) {
        if (type != null && !type.isSubtypeOf(expected)) {
          report(message + ": " + type + " doesn't subtype " + expected);
        }
      }

      void checkMatches(@Nullable Type type, Type expected, String message) {
        if (type != null && !sharedIfOwned(type, expected).matches(expected)) {
          report(message + ": " + type + " doesn't match " + expected);
        }
      }

      void checkAssignment(@Nullable Type type, Type expected, String message) {
        if (type != null && !sharedIfOwned(type, expected).canBeAssignedTo(expected)) {
          report(message + ": can't assign " + type + " to " + expected);
        }
      }

      /// An owned value where a shared one is expected (a `st`, a return, a shared register or
      /// parameter) shares the register, so `Provenance` reports a write, `consume`, or move after
      /// it.
      private static Type sharedIfOwned(Type type, Type expected) {
        return type.ownership() == Ownership.OWNED && expected.ownership() == Ownership.SHARED
            ? type.withOwnership(Ownership.SHARED)
            : type;
      }

      void checkSubEffects(Effects effects, Effects expected, String message) {
        if (!effects.isSubsetOf(expected)) {
          report(message + ": " + effects + " don't subset " + expected);
        }
      }

      void report(String message) {
        TypeAndEffectChecker.this.report(cursor.bb(), cursor.instructionIndex(), message);
      }
    }
  }
}
