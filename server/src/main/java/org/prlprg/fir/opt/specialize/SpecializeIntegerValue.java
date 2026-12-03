package org.prlprg.fir.opt.specialize;

import static org.prlprg.fir.GlobalModules.BASE;
import static org.prlprg.fir.GlobalModules.BUILTINS;
import static org.prlprg.fir.GlobalModules.INTRINSICS;

import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.prlprg.fir.analyze.Analyses;
import org.prlprg.fir.analyze.AnalysisTypes;
import org.prlprg.fir.feedback.AbstractionFeedback;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.argument.Argument;
import org.prlprg.fir.ir.argument.Constant;
import org.prlprg.fir.ir.argument.Read;
import org.prlprg.fir.ir.callee.StaticFnCallee;
import org.prlprg.fir.ir.cfg.BB;
import org.prlprg.fir.ir.expression.Call;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.ir.module.Function;
import org.prlprg.fir.ir.type.Effects;
import org.prlprg.fir.ir.type.Kind;
import org.prlprg.fir.ir.type.Ownership;
import org.prlprg.fir.ir.type.PrimitiveKind;
import org.prlprg.fir.ir.type.Signature;
import org.prlprg.fir.ir.type.Type;
import org.prlprg.fir.ir.value.Value;
import org.prlprg.fir.ir.variable.NamedVariable;
import org.prlprg.fir.ir.variable.Variable;
import org.prlprg.primitive.RMath;
import org.prlprg.sexp.IntSXP;
import org.prlprg.sexp.SEXPs;

/// Optimization that makes a `[<-`/`[[<-` call that writes an *integer* value into a *real* vector
/// write a real one, by coercing the value with the `intToReal` intrinsic.
///
/// GNU-R coerces the value to the vector's type, so the result is the same. `builtins.fir` only
/// declares versions whose value has the vector's element type, so without this the call stays on
/// the builtin; with it, the call is the one that [SpecializeSubscript] turns into a
/// [org.prlprg.fir.ir.expression.SubscriptWrite]. A constant value is coerced here and now.
public record SpecializeIntegerValue() implements SpecializeOptimization {
  private static final Set<NamedVariable> SUBASSIGNS =
      Set.of(Variable.named("[<-"), Variable.named("[[<-"));

  private static final Function INT_TO_REAL =
      Objects.requireNonNull(INTRINSICS.localFunction(Variable.named("intToReal")));

  @Override
  public AnalysisTypes analyses() {
    return new AnalysisTypes();
  }

  @Override
  public Result run(
      BB bb,
      int statementIndex,
      Statement statement,
      Abstraction scope,
      AbstractionFeedback feedback,
      Analyses analyses,
      NonLocalSpecializations nonLocal,
      DeferredInsertions defer) {
    if (!(statement.expression() instanceof Call(StaticFnCallee callee))) {
      return Result.UNCHANGED;
    }
    var function = callee.function();
    var owner = function.owner();
    if ((owner != BUILTINS && owner != BASE) || !SUBASSIGNS.contains(function.name())) {
      return Result.UNCHANGED;
    }
    // Only a static call has one known version, and the signature's parameters are what say the
    // vector is real and the value an integer.
    if (callee.exactVersion() == null) {
      return Result.UNCHANGED;
    }
    var signature = callee.signature();
    var parameterTypes = signature.parameterTypes();
    if (parameterTypes.size() < 3 || statement.argCount() != parameterTypes.size() + 1) {
      return Result.UNCHANGED;
    }
    if (!isRealVector(parameterTypes.getFirst())) {
      return Result.UNCHANGED;
    }
    var integerType = parameterTypes.get(2);
    if (!isBoxedInteger(integerType)) {
      return Result.UNCHANGED;
    }
    var realType = Type.primitiveVector1(PrimitiveKind.REAL, integerType.ownership());
    var realTypes = new ArrayList<>(parameterTypes);
    realTypes.set(2, realType);
    // Call a version that returns the vector, if there is one, as a call with a real value does:
    // the call's result type is then the vector's, not `V`, so a cast of it is trivial.
    var vectorSignature =
        new Signature(
            ImmutableList.copyOf(realTypes),
            signature.parameterStrictnesses(),
            parameterTypes.getFirst().withOwnership(Ownership.FRESH),
            signature.effects());
    var realSignature =
        function.guess(vectorSignature) != null
            ? vectorSignature
            : new Signature(
                ImmutableList.copyOf(realTypes),
                signature.parameterStrictnesses(),
                signature.returnType(),
                signature.effects());
    if (function.guess(realSignature) == null) {
      return Result.UNCHANGED;
    }

    // The value comes after the callee's own argument (index 0), the vector, and the subscript.
    var newArgs = new ArrayList<>(statement.args());
    var folded = coerceConstant(statement.arg(3));
    if (folded != null) {
      newArgs.set(3, folded);
    } else {
      stageCoercion(statement.arg(3), integerType, realType, bb, statementIndex, scope, defer);
    }
    return new Result.Replace(
        new Call(new StaticFnCallee(function, false, realSignature)), newArgs);
  }

  /// Stage an `intToReal` of `value` before the statement at `(bb, statementIndex)`, and the
  /// rewrite of that statement's value argument to its result. Both wait until the end of the pass,
  /// for the reasons of [SpecializeRealIndex]'s coercion.
  private static void stageCoercion(
      Argument value,
      Type integerType,
      Type realType,
      BB bb,
      int statementIndex,
      Abstraction scope,
      DeferredInsertions defer) {
    var coercion =
        new Statement(
            new Call(
                new StaticFnCallee(
                    INT_TO_REAL,
                    false,
                    new Signature(ImmutableList.of(integerType), realType, Effects.NONE))),
            List.of(Constant.ELIDED_CLOSURE, Constant.ELIDED_CLOSURE));
    var realValue = coercion.setAssignee(scope.freshName("val"), realType);
    defer.stage(
        () -> {
          var call = bb.statements().get(statementIndex);
          coercion.setArg(1, value);
          coercion.insertBefore(call);
          call.setArg(3, new Read(realValue));
        });
  }

  /// `value` coerced now, if it's a scalar integer constant.
  private static @Nullable Constant coerceConstant(Argument value) {
    return value instanceof Constant(Value.Sexp(IntSXP ints)) && ints.isSimpleScalar()
        ? new Constant(new Value.Sexp(SEXPs.real(RMath.fromInt(ints.get(0)))))
        : null;
  }

  /// Whether `type` is a real vector (not a scalar).
  private static boolean isRealVector(Type type) {
    return type.isValue()
        && type.kind() instanceof Kind.PrimitiveVector(var isScalar, var primitive)
        && !isScalar
        && primitive == PrimitiveKind.REAL;
  }

  /// Whether `type` is a boxed integer scalar (`v1(I)`): the call's value is boxed, because the
  /// version it calls takes any value.
  private static boolean isBoxedInteger(Type type) {
    return type.isValue()
        && type.kind() instanceof Kind.PrimitiveVector(var isScalar, var primitive)
        && isScalar
        && primitive == PrimitiveKind.INTEGER;
  }
}
