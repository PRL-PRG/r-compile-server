package org.prlprg.fir.interpret.internal;

import static org.prlprg.fir.GlobalModules.BOX_FUN;
import static org.prlprg.fir.GlobalModules.UNBOX_FUN;
import static org.prlprg.fir.ir.cfg.iterator.BbDfs.bbDfs;
import static org.prlprg.sexp.ArgumentMatcher.matchArguments;

import com.google.common.collect.ImmutableList;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.Stack;
import java.util.concurrent.CancellationException;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.prlprg.fir.GlobalModules;
import org.prlprg.fir.analyze.cfg.CfgDominatorTree;
import org.prlprg.fir.feedback.AbstractionFeedback;
import org.prlprg.fir.feedback.MockModuleFeedback;
import org.prlprg.fir.interpret.InterpretException;
import org.prlprg.fir.interpret.Interpreter;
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
import org.prlprg.fir.ir.expression.Load.LoadType;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.expression.MkEnv.MkEnvType;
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
import org.prlprg.fir.ir.module.Function;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.fir.ir.phi.Target;
import org.prlprg.fir.ir.type.Effects;
import org.prlprg.fir.ir.type.Kind;
import org.prlprg.fir.ir.type.Kind.Dots;
import org.prlprg.fir.ir.type.Kind.PrimitiveVector;
import org.prlprg.fir.ir.type.Ownership;
import org.prlprg.fir.ir.type.PrimitiveKind;
import org.prlprg.fir.ir.type.Signature;
import org.prlprg.fir.ir.type.Type;
import org.prlprg.fir.ir.value.Value;
import org.prlprg.fir.ir.variable.AssigneeOf;
import org.prlprg.fir.ir.variable.FunctionParameter;
import org.prlprg.fir.ir.variable.NamedVariable;
import org.prlprg.fir.ir.variable.OptionalNamedVariable;
import org.prlprg.fir.ir.variable.Register;
import org.prlprg.fir.ir.variable.Variable;
import org.prlprg.parseprint.Printer;
import org.prlprg.primitive.Constants;
import org.prlprg.primitive.Logical;
import org.prlprg.session.GNURSession;
import org.prlprg.sexp.ArgumentMatcher.MatchException;
import org.prlprg.sexp.Attributes;
import org.prlprg.sexp.BaseEnvSXP;
import org.prlprg.sexp.CloSXP;
import org.prlprg.sexp.ComplexSXP;
import org.prlprg.sexp.DotsListSXP;
import org.prlprg.sexp.EmptyEnvSXP;
import org.prlprg.sexp.EnvSXP;
import org.prlprg.sexp.ExprSXP;
import org.prlprg.sexp.GlobalEnvSXP;
import org.prlprg.sexp.IntSXP;
import org.prlprg.sexp.LangSXP;
import org.prlprg.sexp.LglSXP;
import org.prlprg.sexp.ListOrVectorSXP;
import org.prlprg.sexp.ListSXP;
import org.prlprg.sexp.PromSXP;
import org.prlprg.sexp.RawSXP;
import org.prlprg.sexp.RealSXP;
import org.prlprg.sexp.RegSymSXP;
import org.prlprg.sexp.SEXP;
import org.prlprg.sexp.SEXPs;
import org.prlprg.sexp.StrSXP;
import org.prlprg.sexp.TaggedElem;
import org.prlprg.sexp.UserEnvSXP;
import org.prlprg.sexp.VecSXP;
import org.prlprg.util.ImmutableBoolArray;
import org.prlprg.util.Lists;
import org.prlprg.util.Streams;
import org.prlprg.util.Strings;
import org.prlprg.util.UnreachableError;

/// FIŘ interpreter.
public final class InternalInterpreter implements Interpreter {
  private static final EnvSXP BASE_ENV = GNURSession.readLatestBaseEnv();

  // Input
  private final Module module;
  private final Map<Abstraction, ExternalVersion> externalVersions = new HashMap<>();
  /// Functions of attached packages other than base (see [#registerAttached]).
  private final Module attached = new Module();
  /// Unevaluated versions whose fallback ran during the current top-level call. They're
  /// evaluated once it returns (see [#call(String, Value...)]), like the compiler compiles a
  /// version while the client runs its stub's fallback.
  private final Set<Abstraction> ranFallback = new LinkedHashSet<>();
  private @Nullable Fallback fallback;

  // State
  private final GlobalEnvSXP globalEnv;
  /// Forcing promise = the same frame at multiple indices.
  private final Stack<StackFrame> stack = new Stack<>();
  /// Presumably in the compiler, we store a reference to [PromiseCode] into [BCodeSXP][
  /// org.prlprg.sexp.BCodeSXP]'s
  /// constant pool. The bytecode calls into our code with the pool entry.
  ///
  /// Here, it's easier to create stub [SEXP]s and map them with this. Keyed by identity, because
  /// [PromSXP] equality is structural, and two promises with the same expression and environment
  /// are different promises.
  private final Map<SEXP, PromiseCode> promises = new IdentityHashMap<>();
  /// Promises from [#foreignArgument].
  private final Set<PromSXP> foreignArguments = Collections.newSetFromMap(new IdentityHashMap<>());
  /// Same situation as [#promises] except for [CloSXP].
  private final Map<SEXP, Function> closures = new HashMap<>();
  /// Maps each user-created environment (from [MkEnv]) to the `mkenv` [Statement] that created it.
  ///
  /// Used to mark environments [reflective][AbstractionFeedback#reflectiveEnvs] in their closure
  /// version's feedback, and to detect reflective access or local stores to environments the
  /// compiler assumed weren't reflectively accessed ([MkEnvType#NON_REFLECTIVE]) or were
  /// [elided][MkEnvType#ELIDED].
  private final Map<EnvSXP, Statement> userEnvPositions = new HashMap<>();
  /// GNU-R's `MISSING` mark of a binding of an unsupplied parameter with a default: each
  /// environment's marked variables, with the value they were bound to (another binding clears
  /// the mark).
  private final Map<EnvSXP, Map<String, SEXP>> missingMarks = new IdentityHashMap<>();
  /// Each executed store's [Function#entryParameter]. Cleared around each top-level call, since
  /// the module is only optimized between them.
  private final Map<Statement, Optional<FunctionParameter>> entryParameters =
      new IdentityHashMap<>();

  /// Whether the most-recently-returned [#run(StackFrame, CFG, Abstraction)] deopt-restored at
  /// some point. Set right before `run` returns and consumed (reset) by [#call]; used to check
  /// the result against the deopt-restore CFG's return type instead of the version's, since a
  /// version's return type only describes its normal returns.
  private boolean lastRunDeopted = false;
  /// The stack size at which [#failUnsupported(String)] makes an exception without a printed
  /// stack: that of the innermost running [ExternalVersion] that has a [#fallback] (which prints
  /// the stack if the fallback doesn't run the call either), or -1.
  private int lazyUnsupportedDepth = -1;

  // Feedback (part of state but not depended on by [Interpreter], only updated).
  private final MockModuleFeedback feedback;
  /// Versions that made a non-static closure, whose calls (after the run stops) could access their
  /// environments.
  private final Set<Abstraction> madeClosures = new LinkedHashSet<>();
  private final CheckpointTrace checkpointTrace = new CheckpointTrace();

  /// Interpret the module in a global environment containing only its functions.
  ///
  /// New functions added to the module are automatically added to the interpreter's environment
  /// thanks to [org.prlprg.fir.ir.observer.Observer].
  public InternalInterpreter(Module module) {
    this(module, new MockModuleFeedback(module));
  }

  /// [#InternalInterpreter(Module)], but records feedback in `feedback` (which must be for
  /// `module`) instead of starting with none.
  ///
  /// This is for a module with unevaluated versions that optimize themselves when evaluated: pass
  /// the feedback those optimizations read, so they see what was recorded since.
  public InternalInterpreter(Module module, MockModuleFeedback feedback) {
    if (feedback.module() != module) {
      throw new IllegalArgumentException("Feedback is for a different module");
    }
    this.module = module;
    this.feedback = feedback;

    var baseEnv = new BaseEnvSXP();
    globalEnv = new GlobalEnvSXP(baseEnv);
    // Add module functions, including those in parents to the environment.
    addModuleToEnv(module, globalEnv);
    // Not the `.Internal`s that `builtins.fir` declares (`bitwiseXor`): GNU-R's base doesn't bind
    // them, so only a static call reaches them.
    GlobalModules.BASE.localFunctions().stream()
        .filter(f -> BASE_ENV.getLocal(f.name().name()).isPresent())
        .forEach(f -> addFunctionToEnv(f, baseEnv));
    // `GlobalModules.INTRINSICS` are only directly called, so we don't add them
    // because environments only store stub SEXPs that may be looked up by dynamic calls.

    // Add new module functions via an observer.
    module.addObserver(
        (method, arguments, returnValue) -> {
          switch (method) {
            case "Module#addFunction" -> {
              if (returnValue != null) {
                var f = (Function) returnValue;
                addFunctionToEnv(f, globalEnv);
              }
            }
            case "Module#removeFunction" -> {
              var f = (Function) arguments.getFirst();
              for (var v : f.versions()) {
                externalVersions.remove(v);
              }
            }
          }
        });

    // Add global variables from GNU-R's base
    for (var entry : BASE_ENV.bindings()) {
      var name = entry.getKey();
      var sexp = entry.getValue();
      if (sexp.isFunction()) {
        // Already added via `GlobalModules.BASE`
        continue;
      }

      baseEnv.set(name, sexp);
    }
  }

  /// Adds stub closures for every function in the module to the environment.
  ///
  /// These stubs can be loaded by dynamic calls (`dyn&lt;x&gt;`). Otherwise, the dynamic call's
  /// function lookup won't see the function even if it has the looked-up name.
  private void addModuleToEnv(Module module, EnvSXP env) {
    for (var function : module.localFunctions()) {
      addFunctionToEnv(function, env);
    }
  }

  /// Adds a stub closure for the function to the environment.
  ///
  /// These stubs can be loaded by dynamic calls (`dyn&lt;x&gt;`). Otherwise, the dynamic call's
  /// function lookup won't see the function even if it has the looked-up name.
  private void addFunctionToEnv(Function function, EnvSXP env) {
    var stub = closureStub(function, env);
    env.set(function.name().name(), stub);
  }

  /// "Hijack" all versions that are not more generic or incompatible with the given signature
  /// (i.e. the signature's parameters, effects, and return are all supertypes/effects). The
  /// versions must be [stubs](Abstraction#isStub) and "hijack" means, when the version is
  /// called, the Java closure runs instead
  ///
  /// @throws IllegalArgumentException If no versions match the signature.
  /// @throws IllegalArgumentException If any version that matches the signature is not a stub.
  public void registerExternal(
      String functionName, Signature versionSignature, ExternalVersion javaClosure) {
    var function = module.lookupFunction(Variable.named(functionName));
    if (function == null) {
      throw new IllegalArgumentException("Function " + functionName + " not in module:\n" + module);
    }
    registerExternal(function, versionSignature, javaClosure);

    // If we hijack a builtin, it also exists in `GlobalModules.BASE` for dynamic calls,
    // so we must hijack that
    // (Note: `GlobalModules.BASE` is confusing,
    //  it's effectively only used by the interpreter,
    //  and mostly contains duplicate redefinitions of `GlobalModules.BUILTINS`.
    //  A builtin call goes to `GlobalModules.BUILTINS`,
    //  a dynamic call that happens to usually go to a builtin goes to `GlobalModules.BASE`;
    //  both may occur in execution and we must hijack both).
    if (function.owner() == GlobalModules.BUILTINS) {
      var baseFunction = GlobalModules.BASE.localFunction(function.name());
      if (baseFunction == null) {
        throw new IllegalArgumentException(
            "Currently all registered builtins also exist in `BASE`. Otherwise, specify those that don't in `builtins.fir` and remove this check\nOffending function:\n"
                + function);
      }
      registerExternal(baseFunction, versionSignature, javaClosure);
    }
  }

  public void registerExternal(
      Function function, Signature versionSignature, ExternalVersion javaClosure) {
    var registeredAny = false;
    for (var version : function.versions()) {
      if (!version.signature().hasNarrowerParameters(versionSignature)
          || !version.signature().hasNarrowerPostconditions(versionSignature)) {
        continue;
      }

      registerExternal(function, version, javaClosure);
      registeredAny = true;
    }
    if (!registeredAny) {
      throw new IllegalArgumentException(
          "Function "
              + function.name()
              + " has no version with signature "
              + versionSignature
              + ":\n"
              + function);
    }
  }

  /// Bind `name` in the base environment to a closure `function(...)` whose calls run
  /// `javaClosure`, like a function of an attached package (e.g. `utils::capture.output`).
  public void registerAttached(String name, ExternalVersion javaClosure) {
    var function = attach(name);
    registerExternal(function, function.baseline(), javaClosure);
  }

  /// Bind `name` in the base environment to a closure `function(...)` that is a stub.
  private Function attach(String name) {
    var function = attached.addFunction(Variable.named(name), List.of(NamedVariable.DOTS), true);
    addFunctionToEnv(function, baseEnv());
    return function;
  }

  /// Whether `function` is one that [#registerAttached] or a [Fallback] lookup bound.
  public boolean isAttached(Function function) {
    return function.owner() == attached;
  }

  /// Run what this doesn't support in `fallback`.
  public void setFallback(Fallback fallback) {
    this.fallback = fallback;
  }

  private void registerExternal(
      Function function, Abstraction version, ExternalVersion javaClosure) {
    if (!version.isStub()) {
      throw new IllegalArgumentException(
          "Function "
              + function.name()
              + " version with signature "
              + version.signature()
              + " isn't a stub:\n"
              + version);
    }
    externalVersions.put(version, javaClosure);
  }

  @Override
  public Module module() {
    return module;
  }

  public GlobalEnvSXP globalEnv() {
    return globalEnv;
  }

  public BaseEnvSXP baseEnv() {
    return (BaseEnvSXP) globalEnv.parent();
  }

  @Override
  public MockModuleFeedback feedback() {
    return feedback;
  }

  public CheckpointTrace checkpointTrace() {
    return checkpointTrace;
  }

  @Override
  public Value call(String functionName, Value... arguments) {
    // Pinned, because evaluating a version optimizes the module, including the code this is in
    // the middle of interpreting. The optimizations run once this returns.
    try (var _ = module.pin()) {
      entryParameters.clear();
      var function = module.lookupFunction(Variable.named(functionName));
      if (function == null) {
        throw fail("Unknown function: " + functionName);
      }

      return call(function, null, globalEnv, List.of(arguments));
    } catch (InternalInterpretException | CancellationException e) {
      markStopped();
      throw e;
    } catch (Throwable e) {
      markStopped();
      throw fail("Unhandled interpreter crash", e);
    } finally {
      evaluateRanFallbacks();
      entryParameters.clear();
    }
  }

  /// Mark [partial][AbstractionFeedback#markPartial()] each version whose unforced promise or
  /// non-static closure could still run after the run stopped. The frames that didn't finish
  /// are marked in [#run(StackFrame, CFG, Abstraction)].
  private void markStopped() {
    promises.forEach(
        (sexp, code) -> {
          if (((PromSXP) sexp).boundVal() == null) {
            feedback.get(code.scope).markPartial();
          }
        });
    madeClosures.forEach(version -> feedback.get(version).markPartial());
  }

  /// Evaluate every unevaluated version whose fallback ran during the top-level call that just
  /// returned, so that its next call runs its body, optimized.
  ///
  /// This is when compiled code would have the version too: its stub's first call asked the
  /// compiler for it, which evaluated and optimized it while the fallback ran, and (in the
  /// deterministic mode the tests use) its next call runs it. The interpreter can't evaluate a
  /// version in the middle of a top-level call, since optimizing it optimizes the module, so a
  /// version dispatched to during a top-level call is never evaluated by that call: it runs its
  /// fallback, however many times it's called.
  private void evaluateRanFallbacks() {
    // Pinned so that the optimization runs that evaluating triggers wait until every version is
    // evaluated, and run once each.
    try (var _ = module.pin()) {
      for (var version : ranFallback) {
        if (!version.isEvaluated()) {
          version.body();
        }
      }
    } finally {
      ranFallback.clear();
    }
  }

  /// Gets the function's best applicable version, and calls it with the arguments in the
  /// nested-closure and stack environment
  public Value call(
      Function function,
      @Nullable Signature explicitSignature,
      EnvSXP closureEnv,
      List<Value> arguments) {
    var signature = computeSignature(function.baseline(), explicitSignature, arguments);

    var best = function.guess(signature);
    if (best == null) {
      throw fail(
          "No versions match signature and arguments:"
              + "\nFunction: "
              + function.name()
              + "\nExplicit signature: "
              + explicitSignature
              + "\nArguments: "
              + arguments
              + "\nComputed signature: "
              + signature
              + "\nAllowed signatures: ["
              + function.versions().stream()
                  .map(Abstraction::signature)
                  .collect(Strings.joining(", "))
              + "]");
    }

    var result = call(function, best, closureEnv, arguments, function.baseline());

    checkType(result, function.baseline().returnType(), "return");
    return result;
  }

  /// Calls the function version with the arguments in the nested-closure and stack environment
  ///
  /// An unevaluated version with a fallback runs the fallback, and is evaluated once the top-level
  /// call returns (see [#evaluateRanFallbacks()]), so its next top-level call runs its body. This
  /// is the same order of events as in compiled code, where a stub's calls run the fallback while
  /// the version is being compiled. An unevaluated version without one (a baseline) is evaluated
  /// right away, like compiled code has the baseline's bytecode to run.
  private Value call(
      Function function,
      Abstraction abstraction,
      EnvSXP closureEnv,
      List<Value> arguments,
      @Nullable Abstraction deoptRestore) {
    // Hijack if we registered external code for this version
    var hijacker = externalVersions.get(abstraction);
    if (hijacker != null) {
      return callExternal(hijacker, function, abstraction, arguments, closureEnv);
    }

    if (abstraction.isStub()) {
      var result = callFallback(function, abstraction, arguments);
      if (result == null) {
        throw failUnsupported("Can't call unregistered stub: " + function.name());
      }
      return result;
    }

    var fallback = abstraction.isEvaluated() ? null : abstraction.fallback();
    var isFallback = fallback != null;
    if (isFallback) {
      ranFallback.add(abstraction);
    }
    var cfg = isFallback ? fallback : abstraction.body();

    var frame = new StackFrame(function, closureEnv, userEnvPositions, isFallback);
    var feedback = feedback().get(abstraction);
    feedback.recordCall();

    // Check number of parameters
    var params = abstraction.parameters();
    if (arguments.size() != params.size()) {
      throw fail(
          "Argument count mismatch: expected " + params.size() + ", got " + arguments.size());
    }

    // Bind parameters
    for (int i = 0; i < params.size(); i++) {
      var param = params.get(i);
      var arg = arguments.get(i);
      checkType(arg, param.type(), "argument " + i + " (parameter " + param.name() + ")");

      frame.put(param, arg);

      feedback.recordConstant(param, arg);
      recordTypeFeedback(feedback, param, arg);
      feedback.recordAssign(param);
    }

    // Execute CFG (a function body, so it has no enclosing promises)
    var result = run(frame, cfg, deoptRestore);

    // The frame has exited: any promise it created has now escaped (outlived its frame). Forcing
    // one afterwards is detected in `force`.
    frame.markPromisesEscaped();

    if (lastRunDeopted) {
      lastRunDeopted = false;
      // The result comes from the deopt-restore CFG (the baseline), so it may not match this
      // version's return type, which only describes normal returns. Check against the
      // baseline's, then adapt the representation to the version's, since the caller relies on
      // the version's (possibly without a checkpoint).
      checkType(result, function.baseline().returnType(), "return (after deopt)");
      var adapted = adaptResult(result, abstraction.returnType());
      if (adapted == null) {
        throw fail(
            "Deopt result can't be adapted to the version's return type (cascading the deopt to"
                + " the caller is unimplemented): "
                + result
                + " isn't a(n) "
                + abstraction.returnType());
      }
      result = adapted;
    } else {
      checkType(result, abstraction.returnType(), "return");
    }
    frame.runOnExit();
    return result;
  }

  /// Run `action` when the current call returns, like GNU-R's `on.exit` (but not when it fails).
  public void onExit(Runnable action) {
    topFrame().addOnExit(action);
  }

  /// `result` in the representation of `returnType`: unboxed if that's an unboxed scalar and
  /// `result` is the corresponding boxed scalar. `null` if `result` isn't a `returnType`.
  private @Nullable Value adaptResult(Value result, Type returnType) {
    if (inferType(result, returnType.ownership()).isSubtypeOf(returnType)) {
      return result;
    }

    if (returnType.kind() instanceof Kind.PrimitiveScalar(var primitive)
        && result instanceof Value.Sexp(var sexp)) {
      return switch (primitive) {
        case LOGICAL -> sexp.asScalarLogical().<Value>map(Value.Lgl::new).orElse(null);
        case INTEGER -> sexp.asScalarInteger().<Value>map(Value.Int::new).orElse(null);
        case REAL -> sexp.asScalarReal().<Value>map(Value.Real::new).orElse(null);
        case STRING -> sexp.asScalarString().<Value>map(Value.Str::new).orElse(null);
      };
    }
    return null;
  }

  /// The result of `version` of `function` in the [#fallback], or `null` if it doesn't run this
  /// call or its result isn't of the version's return type.
  private @Nullable Value callFallback(
      Function function, Abstraction version, List<Value> arguments) {
    var result = fallback == null ? null : fallback.call(this, function, version, arguments);
    return result == null ? null : adaptResult(result, version.returnType());
  }

  private Value callExternal(
      ExternalVersion hijacker,
      Function function,
      Abstraction hijacked,
      List<Value> arguments,
      EnvSXP environment) {
    checkStack();

    var outerLazyUnsupportedDepth = lazyUnsupportedDepth;
    lazyUnsupportedDepth = fallback == null ? -1 : stack.size();
    try {
      Value result;
      try {
        result = hijacker.call(this, hijacked, arguments, environment);
      } catch (InternalInterpretUnsupportedException e) {
        if (e.hasStack()) {
          throw e;
        }
        // Thrown by `hijacker` itself, so no frame was left on the stack.
        lazyUnsupportedDepth = outerLazyUnsupportedDepth;
        result = callFallback(function, hijacked, arguments);
        if (result == null) {
          e.printStack(stack, globalEnv);
          throw e;
        }
      } finally {
        lazyUnsupportedDepth = outerLazyUnsupportedDepth;
      }

      checkType(result, hijacked.returnType(), "return (from external)");
      return result;
    } catch (InternalInterpretException | CancellationException e) {
      throw e;
    } catch (Throwable e) {
      throw fail("External call failed", e);
    }
  }

  /// Interprets the control flow graph starting from the entry block.
  ///
  /// Also pushes/pops `frame`; every [CFG] runs at its own stack frame index (the frame itself
  /// is reused across all CFGs in the [Abstraction]).
  private Value run(StackFrame frame, CFG cfg, @Nullable Abstraction deoptRestore) {
    checkStack();

    var cursor = new CFGCursor(cfg);
    frame.enter(cursor, feedback);
    stack.push(frame);

    var deopted = false;
    try {
      while (true) {
        // So an interrupt (e.g. a test timeout) stops a program that loops forever.
        if (Thread.currentThread().isInterrupted()) {
          throw new CancellationException("Interpreter thread interrupted");
        }
        var nextControl = cursor.iterateCurrentBb1(this::run, this::run);

        switch (nextControl) {
          case ControlFlow.Goto(var nextTarget) -> {
            cursor.moveToStart(nextTarget.bb());
            bindPhiArguments(nextTarget);
          }
          case ControlFlow.Return(var value) -> {
            var f = stack.pop();
            assert f == frame : "stack imbalance";
            frame.exit();
            // Set right before returning, because nested `run`s (from calls in statements)
            // overwrite it (and consume it before we iterate any further instruction).
            lastRunDeopted = deopted;
            return value;
          }
          case ControlFlow.Deopt(var pc, var deoptStack) -> {
            // Only evaluated here, so a version that never deoptimizes doesn't evaluate the
            // baseline.
            var deoptRestoreCfg =
                deoptRestore == null || deoptRestore.isStub() ? null : deoptRestore.body();
            if (cursor.cfg() == deoptRestoreCfg) {
              throw fail("Can't restore from the same CFG we deoptimized from");
            }

            cursor = restoreDeopt(pc, deoptStack, deoptRestoreCfg);
            frame.exit();
            frame.enter(cursor, feedback);
            frame.markDeoptRestored();
            deopted = true;
            System.out.println("DEOPT");
          }
        }
      }
    } catch (Throwable e) {
      // The call didn't finish, so what the rest of it would have done is unrecorded.
      feedback.get(cfg.scope()).markPartial();
      feedback.get(cursor.cfg().scope()).markPartial();
      throw e;
    }
  }

  /// Reasonably high, but low enough so we can't hit Java's stack limit first.
  private static final int STACK_LIMIT = 1000;

  private void checkStack() {
    if (stack.size() >= STACK_LIMIT) {
      throw fail("Stack overflow");
    }
  }

  /// Executes a statement instruction.
  private void run(Statement statement) {
    var assignee = statement.assignee();
    var value = evalExpression(statement);

    if (assignee != null) {
      if (value == null) {
        throw fail("Expression produces nothing but is assigned:\n" + statement);
      }

      topFrame().put(assignee, value);

      var feedback = topFrame().scopeFeedback();
      recordTypeFeedback(feedback, assignee, value);
      feedback.recordAssign(assignee);
    }
  }

  /// Executes a jump instruction and returns the next control-flow action.
  private ControlFlow run(Jump jump) {
    return switch (jump.expression()) {
      case Goto _ -> new ControlFlow.Goto(jump.targets().getFirst());
      case If _ -> {
        var condition = jump.arg(0);
        var condValue = run(condition);
        if (!(condValue instanceof Value.Bool(var condBool))) {
          throw fail("Condition is not a boolean: " + condValue);
        }

        if (condition instanceof Read(var conditionReg)) {
          topFrame().scopeFeedback().recordConstant(conditionReg, condValue);
        }

        var targets = jump.targets();
        yield new ControlFlow.Goto(condBool ? targets.get(0) : targets.get(1));
      }
      case Return _ -> new ControlFlow.Return(run(jump.arg(0)));
      case Raise _ -> {
        var valueResult = run(jump.arg(0));
        if (!(valueResult instanceof Value.Str(var message))) {
          throw fail("raise value is not a string: " + valueResult);
        }
        throw fail(message);
      }
      case Checkpoint _ -> {
        var targets = jump.targets();
        var ok = targets.get(0);
        var deopt = targets.get(1);
        checkpointTrace.record(() -> snapshotAtCheckpoint(deopt));
        yield new ControlFlow.Goto(check(ok) ? ok : deopt);
      }
      case Deopt(var pc) -> {
        var valueStack =
            jump.args().stream()
                .map(this::run)
                .map(
                    value -> {
                      if (!(value instanceof Value.Sexp(var valueSexp))) {
                        throw fail("Deopt argument is not a SEXP: " + value);
                      }
                      return valueSexp;
                    })
                .collect(ImmutableList.toImmutableList());
        yield new ControlFlow.Deopt(pc, valueStack);
      }
      case Unreachable _ -> throw fail("Reached unimplemented or \"unreachable\" code");
    };
  }

  /// Binds phi arguments to phi variables in the target block.
  private void bindPhiArguments(Target target) {
    var parameters = target.bb().phiParameters();
    var arguments = target.phiArgs();
    if (parameters.size() != arguments.size()) {
      throw fail(
          "Phi argument count mismatch: expected "
              + parameters.size()
              + ", got "
              + arguments.size());
    }

    // Phis are assigned in parallel: an argument can read another phi of the target.
    var values = arguments.stream().map(this::run).toList();
    for (int i = 0; i < parameters.size(); i++) {
      var phiVar = parameters.get(i);
      var phiValue = values.get(i);

      topFrame().put(phiVar, phiValue);

      var feedback = topFrame().scopeFeedback();
      recordTypeFeedback(feedback, phiVar, phiValue);
      feedback.recordAssign(phiVar);
    }
  }

  /// Evaluates a statement's expression (reading its arguments) and returns its value.
  ///
  /// @throws IllegalStateException If called outside of evaluation.
  public @Nullable Value evalExpression(Statement statement) {
    checkEvaluation();
    var expression = statement.expression();
    return switch (expression) {
      case Assume(var assumption) ->
          switch (assumption) {
            case AssumeType(var type) -> {
              var value = run(statement.arg(0));
              checkType(value, type, "assume-type");
              yield value;
            }
            case AssumeConstant(var constant) -> {
              var value = run(statement.arg(0));
              if (!value.equals(constant)) {
                throw fail("assume-constant actually interpreted and failed");
              }
              yield null;
            }
            case AssumeFunction(var functionRef) -> {
              var value = run(statement.arg(0));
              if (!(value instanceof Value.Sexp(CloSXP sexp)
                  && isStubFor(sexp, functionRef.get()))) {
                throw fail("assume-function actually interpreted and failed");
              }
              yield value;
            }
            case AssumeLoadFun(var variable, var functionRef) -> {
              var sexp = loadFun(variable);
              if (sexp == null || !isStubFor(sexp, functionRef.get())) {
                throw fail("assume-load-fun actually interpreted and failed");
              }
              yield new Value.Sexp(sexp);
            }
            case AssumeLoadVar(var variable, var constant) -> {
              var sexp = load(variable);
              if (!(constant instanceof Value.Sexp(var constantSexp)
                  && constantSexp.equals(sexp))) {
                throw fail("assume-load-var actually interpreted and failed");
              }
              yield null;
            }
          };
      case Call call ->
          evalCall(
              call.callee(), statement.arg(0), statement.args().subList(1, statement.argCount()));
      case Cast(var type) -> {
        var value = run(statement.arg(0));
        checkType(value, type, "cast");
        yield value;
      }
      case Closure(var isStatic, var codeRef) -> {
        if (!isStatic) {
          madeClosures.add(topFrame().scope());
        }
        yield new Value.Sexp(
            closureStub(codeRef.get(), isStatic ? globalEnv : topFrame().environment()));
      }
      case Dup _ -> {
        var value = run(statement.arg(0));

        if (!(value instanceof Value.Sexp(var sexp) && sexp instanceof ListOrVectorSXP<?> s)) {
          throw fail("Can't duplicate: " + value);
        }

        // A `consume` argument guarantees the vector isn't read again, so this can move it instead
        // of copying (see `org.prlprg.fir.opt.ConsumeDeadDup`).
        yield statement.arg(0) instanceof Consume ? value : new Value.Sexp(s.copy());
      }
      case Force(var isMaybe) -> {
        var value = run(statement.arg(0));
        if (!(value instanceof Value.Sexp(var sexp) && sexp instanceof PromSXP promise)) {
          if (!isMaybe) {
            throw fail("Can't force non-promise: " + value);
          }
          yield value;
        }

        yield new Value.Sexp(force(promise));
      }
      case Load(var loadType, var variable) -> {
        var valueSxp =
            switch (loadType) {
              case LOCAL_VAR -> load(variable);
              case SUPER_VAR -> topFrame().environment().parent().get(variable.name()).orElse(null);
              case LOCAL_FUN -> loadFun(variable);
              case GLOBAL_FUN -> globalEnv.getFunction(variable.name(), this::force).orElse(null);
              case BASE_FUN -> baseEnv().getFunction(variable.name(), this::force).orElse(null);
            };

        var isFunLoad =
            loadType == LoadType.LOCAL_FUN
                || loadType == LoadType.GLOBAL_FUN
                || loadType == LoadType.BASE_FUN;
        if (valueSxp == null
            && isFunLoad
            && fallback != null
            && fallback.isAttachedFunction(variable.name())) {
          attach(variable.name());
          valueSxp = baseEnv().getFunction(variable.name(), this::force).orElse(null);
        }
        if (valueSxp == null) {
          if (isFunLoad) {
            throw failUnsupported(
                "Unbound function: "
                    + variable.name()
                    + "\n\"Unsupported\" because it may be a library function");
          } else {
            throw fail("Unbound variable: " + variable.name());
          }
        }
        yield new Value.Sexp(valueSxp);
      }
      case MkVector(var kind, var elementNames) ->
          new Value.Sexp(
              mkVector(kind, elementNames, statement.args().stream().map(this::run).toList()));
      case MkEnv _ -> {
        topFrame().mkEnv();
        yield null;
      }
      case Noop() -> null;
      case PopEnv() -> {
        try {
          topFrame().popEnv();
        } catch (IllegalStateException e) {
          // There was no pushed env
          throw fail(e.getMessage());
        }
        yield null;
      }
      case Promise promise -> new Value.Sexp(promiseStub(statement.assignee(), promise));
      case ReflectiveLoad(var variable) -> {
        var env = reflectiveEnv(run(statement.arg(0)));
        yield env.getLocal(variable.name())
            .map(Value.Sexp::new)
            .orElseThrow(() -> fail("Unbound variable in promise environment: " + variable.name()));
      }
      case ReflectiveStore(var variable) -> {
        var env = reflectiveEnv(run(statement.arg(0)));
        var valueValue = run(statement.arg(1));
        if (!(valueValue instanceof Value.Sexp(var valueSexp))) {
          throw fail("Can't reflective store non-SEXP value: " + valueValue);
        }
        env.set(variable.name(), valueSexp);
        yield null;
      }
      case Store(var storeType, var variable) ->
          switch (storeType) {
            case LOCAL_VAR -> {
              var value = run(statement.arg(0));
              topFrame().put(variable, value);
              markMissing(statement, variable, value);
              yield null;
            }
            case SUPER_VAR -> {
              var parentEnv = topFrame().environment().parent();
              var value = run(statement.arg(0));

              if (!(value instanceof Value.Sexp(var valueSexp))) {
                throw fail("Can't super-store non-SEXP: " + value);
              }

              // Super-store implementation
              while (!(parentEnv instanceof EmptyEnvSXP)) {
                if (parentEnv.getLocal(variable.name()).isPresent()) {
                  parentEnv.set(variable.name(), valueSexp);
                  yield null;
                }
                parentEnv = parentEnv.parent();
              }
              // If unbound, store in the global environment
              globalEnv.set(variable.name(), valueSexp);
              yield null;
            }
          };
      case SubscriptRead(var outOfRangeIsNa) -> {
        var vectorValue = run(statement.arg(0));
        var indexValue = run(statement.arg(1));

        if (!(vectorValue instanceof Value.Sexp(var vectorSexp)
            && vectorSexp instanceof ListOrVectorSXP<?> vector)) {
          throw fail("Can't subscript non-vector: " + vectorValue);
        }
        if (!(indexValue instanceof Value.Int(var index))) {
          throw fail("Can't subscript with non-integer index: " + indexValue);
        }

        // As the mock `[`: GNU-R's subscript below 1 isn't one element (the C runtime deopts).
        if (index < 0 && index != Constants.NA_INT) {
          throw failUnsupported("Subscript read below 1");
        }
        yield outOfRangeIsNa && (index < 0 || index >= vector.size())
            ? naElement(vector)
            : subscriptLoad(vector, index);
      }
      case SubscriptWrite _ -> {
        var vectorValue = run(statement.arg(0));
        var indexValue = run(statement.arg(1));
        var valueValue = run(statement.arg(2));

        if (!(vectorValue instanceof Value.Sexp(var vectorSexp)
            && vectorSexp instanceof ListOrVectorSXP<?> vector)) {
          throw fail("Can't subscript non-vector: " + vectorValue);
        }
        if (!(indexValue instanceof Value.Int(var index))) {
          throw fail("Can't subscript with non-integer index: " + indexValue);
        }

        subscriptStore(vector, index, valueValue);
        yield null;
      }
    };
  }

  /// Evaluates a call given its callee metadata, the callee's own argument (index 0: the
  /// closure-with-env for a [StaticFnCallee], or the actual callee for a [DynamicCallee]), and the
  /// call arguments.
  private Value evalCall(
      org.prlprg.fir.ir.callee.Callee callee, Argument calleeArg, List<Argument> callArgs) {
    var arguments = callArgs.stream().map(this::run).toList();

    return switch (callee) {
      case StaticFnCallee(var functionRef, var isDispatch, var signature) -> {
        var function = functionRef.get();

        var closureWithEnvValue = run(calleeArg);
        if (!(closureWithEnvValue instanceof Value.Sexp(CloSXP closureWithEnvSxp))) {
          throw fail("Environment provider isn't a closure: " + closureWithEnvValue);
        }
        var closureEnv = closureWithEnvSxp.env();

        if (isDispatch) {
          // Dispatch call
          yield call(function, signature, closureEnv, arguments);
        }

        // Static call
        var exactVersion = function.guess(signature);
        if (exactVersion == null) {
          throw fail("No versions of " + function.name() + " match signature: " + signature);
        }
        yield call(
            function,
            Objects.requireNonNull(exactVersion),
            closureEnv,
            arguments,
            function.baseline());
      }
      case FallbackCallee(var signature) -> {
        var frame = topFrame();
        var function = frame.function();
        var version = function.guess(signature, frame.scope());
        if (version == null) {
          throw fail("No other versions of " + function.name() + " match signature: " + signature);
        }
        yield call(function, version, frame.closureEnv(), arguments, function.baseline());
      }
      case DynamicCallee(var argumentNames) -> {
        var calleeValue = run(calleeArg);
        if (!(calleeValue instanceof Value.Sexp(var calleeSexp)
            && calleeSexp instanceof CloSXP cloSXP)) {
          throw fail("Not a function: " + calleeValue);
        }

        var argumentSexps =
            arguments.stream()
                .map(
                    argValue -> {
                      if (!(argValue instanceof Value.Sexp(var argSexp))) {
                        throw fail("Dynamic function argument not SEXP: " + argValue);
                      }
                      return argSexp;
                    });
        var namedArguments =
            Streams.zip(
                    Stream.concat(
                        argumentNames.stream(), Stream.generate(OptionalNamedVariable::empty)),
                    argumentSexps,
                    OptionalNamedVariable::taggedElem)
                .collect(SEXPs.toList());

        var result = callClosure(cloSXP, namedArguments);

        // Only record after the call, in case the function is an unregistered stub. Feedback names
        // a callee, and a base closure's name resolves to `BUILTINS`' `.Internal` instead, and an
        // attached function's to nothing.
        if (calleeArg instanceof Read(var calleeReg)) {
          var calleeFunction = Objects.requireNonNull(extractClosure(cloSXP));
          var scopeFeedback = topFrame().scopeFeedback();
          if (GlobalModules.isBaseClosure(calleeFunction) || calleeFunction.owner() == attached) {
            scopeFeedback.recordUnknownCallee(calleeReg);
          } else {
            scopeFeedback.recordCallee(calleeReg, calleeFunction);
          }
        }

        yield result;
      }
    };
  }

  /// Calls `closure` (one of this interpreter's [stubs][#closureStub(Function, EnvSXP)]) like a
  /// dynamic call does: matches `arguments` (where `...` elements are expanded) to its parameters,
  /// then calls its best version, which records the callee's feedback.
  public Value callClosure(CloSXP closure, ListSXP arguments) {
    var function = extractClosure(closure);
    if (function == null) {
      throw fail("Can't call function not in this interpreter: " + closure);
    }

    List<SEXP> matchedArgumentSexps;
    try {
      matchedArgumentSexps = matchArguments(closure.parameters(), arguments);
    } catch (MatchException e) {
      throw fail(e.getMessage());
    }
    return call(
        function, null, closure.env(), Lists.mapLazy(matchedArgumentSexps, Value.Sexp::new));
  }

  /// Evaluates an [Argument] and returns its value, e.g. [#read(Register)] if it's a [Register].
  ///
  /// @throws IllegalStateException If called outside of evaluation.
  public Value run(Argument argument) {
    checkEvaluation();
    return switch (argument) {
      case Constant(var constant) -> constant;
      case Read(var register) -> read(register);
      // `Read` and `Use` are evaluated the same, the only difference is in the type system.
      case Consume(var register) -> read(register);
    };
  }

  /// Lookup the register (on the stack) and crash if it's not defined.
  ///
  /// @throws IllegalStateException If called outside of evaluation.
  public Value read(Register register) {
    checkEvaluation();
    var value = topFrame().get(register);
    if (value == null) {
      throw fail("Uninitialized register: " + register);
    }
    return value;
  }

  /// Mark the binding of `st variable = value` missing if it binds an unsupplied parameter's
  /// default at the closure's entry ([Function#entryParameter]), and clear the mark otherwise.
  private void markMissing(Statement statement, NamedVariable variable, Value value) {
    var frame = topFrame();
    var cfg = Objects.requireNonNull(statement.parentBB()).owner();
    var version = cfg.scope();
    var parameter =
        version.isRoot(cfg)
            ? entryParameters
                .computeIfAbsent(
                    statement,
                    _ -> Optional.ofNullable(frame.function().entryParameter(version, statement)))
                .orElse(null)
            : null;
    var marks = missingMarks.computeIfAbsent(frame.environment(), _ -> new HashMap<>());
    if (parameter != null
        && new Value.Sexp(SEXPs.MISSING_ARG).equals(frame.get(parameter))
        && value instanceof Value.Sexp(var sexp)
        && sexp != SEXPs.MISSING_ARG) {
      marks.put(variable.name(), sexp);
    } else {
      marks.remove(variable.name());
    }
  }

  /// Whether `binding`, the value of `name` in the current environment, has GNU-R's `MISSING`
  /// mark (see [#markMissing]).
  boolean isMarkedMissing(String name, SEXP binding) {
    var marks = missingMarks.get(topFrame().environment());
    return marks != null && marks.get(name) == binding;
  }

  /// Lookup the named variable (in the environment hierarchy) and crash if it's not defined.
  ///
  /// @throws IllegalStateException If called outside of evaluation.
  public SEXP load(NamedVariable nv) {
    // `..n` is a special case.
    if (nv.isDdNum()) {
      var n = nv.ddIndex();

      if (n == 0) {
        throw fail("Error: indexing '...' with non-positive index 0");
      }

      var dotsValue = topFrame().get(NamedVariable.DOTS);
      if (dotsValue == null) {
        throw fail("Error: '" + nv + "' used in an incorrect context, no ... to look in");
      }
      var dotsSexp = ((Value.Sexp) dotsValue).value();

      // Missing value is semantically equivalent to an empty dots list
      if (dotsSexp.equals(SEXPs.MISSING_ARG)) {
        throw fail("Error: the ... list contains fewer than " + n + " element(s)");
      }
      var dots = (DotsListSXP) dotsSexp;
      if (n > dots.size()) {
        throw fail("Error: the ... list contains fewer than " + n + " element(s)");
      }

      return dots.value(n - 1);
    }

    var value = topFrame().get(nv);
    if (value != null) {
      return ((Value.Sexp) value).value();
    }
    var attachedValue = fallback == null ? null : fallback.attachedVariable(nv.name());
    if (attachedValue == null) {
      throw fail("Unbound variable: " + nv.name());
    }
    return attachedValue;
  }

  /// Function lookup
  public @Nullable CloSXP loadFun(NamedVariable variable) {
    return topFrame().getFunction(variable, this::force);
  }

  /// Create a vector of the correct type to hold `values`
  ///
  /// @throws IllegalArgumentException If `names` and `values` are different sizes.
  /// @throws InternalInterpretException If `values` aren't elements of `kind`
  public ListOrVectorSXP<?> mkVector(
      Kind kind, List<OptionalNamedVariable> elementNames, List<Value> elements) {
    if (elementNames.size() != elements.size()) {
      throw new IllegalArgumentException(
          "Element names and values count mismatch: "
              + elementNames.size()
              + " names, "
              + elements.size()
              + " values");
    }

    return switch (kind) {
      case PrimitiveVector(var isScalar, var primitiveKind) -> {
        if (isScalar) {
          throw fail("`box` is required to create typed size-1 vectors (boxed scalars)");
        }

        var attrs = Attributes.NONE;
        if (elementNames.stream().anyMatch(OptionalNamedVariable::isPresent)) {
          attrs =
              attrs.including(
                  "names",
                  SEXPs.string(
                      elementNames.stream()
                          .map(OptionalNamedVariable::name)
                          .toArray(String[]::new)));
        }

        yield switch (primitiveKind) {
          case PrimitiveKind.INTEGER ->
              SEXPs.integer(
                  elements.stream()
                      .mapToInt(
                          value -> {
                            if (!(value instanceof Value.Int(var value1))) {
                              throw fail("Not an int (for int vector): " + value);
                            }
                            return value1;
                          })
                      .toArray(),
                  attrs);
          case PrimitiveKind.REAL ->
              SEXPs.real(
                  elements.stream()
                      .mapToDouble(
                          value -> {
                            if (!(value instanceof Value.Real(var value1))) {
                              throw fail("Not a real (for real vector): " + value);
                            }
                            return value1;
                          })
                      .toArray(),
                  attrs);
          case PrimitiveKind.LOGICAL ->
              SEXPs.logical(
                  elements.stream()
                      .map(
                          value -> {
                            if (!(value instanceof Value.Lgl(var value1))) {
                              throw fail("Not a logical (for logical vector): " + value);
                            }
                            return value1;
                          })
                      .toArray(Logical[]::new),
                  attrs);
          case PrimitiveKind.STRING ->
              SEXPs.string(
                  elements.stream()
                      .map(
                          value -> {
                            if (!(value instanceof Value.Str(var value1))) {
                              throw fail("Not a string (for string vector): " + value);
                            }
                            return value1;
                          })
                      .toArray(String[]::new),
                  attrs);
        };
      }
      case Dots() ->
          Streams.zip(
                  elementNames.stream(),
                  elements.stream()
                      .map(
                          value -> {
                            if (!(value instanceof Value.Sexp(var valueSexp))) {
                              throw fail("Not an SEXP (for dots list): " + value);
                            }
                            return valueSexp;
                          }),
                  OptionalNamedVariable::taggedElem)
              .collect(SEXPs.toDots());
      default -> throw fail("Unsupported vector kind: " + kind);
    };
  }

  /// The `NA` of `vector`'s element type, which is what R's `[` reads outside the vector.
  public Value naElement(ListOrVectorSXP<?> vector) {
    return switch (vector) {
      case LglSXP _ -> new Value.Lgl(Logical.NA);
      case IntSXP _ -> new Value.Int(Constants.NA_INT);
      case RealSXP _ -> new Value.Real(Constants.NA_REAL);
      case StrSXP _ -> new Value.Str(Constants.NA_STRING);
      default -> throw failUnsupported("Out-of-range read on a " + vector.type() + " vector");
    };
  }

  public Value subscriptLoad(ListOrVectorSXP<?> vector, int index) {
    if (index < 0 || index >= vector.size()) {
      throw fail(
          "Subscript index out of bounds: " + index + " for vector of size " + vector.size());
    }

    // Get scalar SEXP from vector SEXP
    return switch (vector) {
      case LglSXP l -> new Value.Lgl(l.get(index));
      case IntSXP i -> new Value.Int(i.get(index));
      case RealSXP r -> new Value.Real(r.get(index));
      case ComplexSXP _ -> throw failUnsupported("Complex scalars");
      case StrSXP s -> new Value.Str(s.get(index));
      case RawSXP _ -> throw failUnsupported("Raw scalars");
      case VecSXP v -> new Value.Sexp(v.get(index));
      case ListSXP l -> new Value.Sexp(l.get(index).value());
      case DotsListSXP d -> new Value.Sexp(d.get(index).value());
      case ExprSXP e -> new Value.Sexp(e.get(index));
    };
  }

  public void subscriptStore(ListOrVectorSXP<?> vector, int index, Value value) {
    if (index < 0 || index >= vector.size()) {
      throw fail(
          "Subscript index out of bounds: " + index + " for vector of size " + vector.size());
    }

    // Set scalar SEXP in vector SEXP
    switch (vector) {
      case LglSXP l -> {
        if (!(value instanceof Value.Lgl(var value1))) {
          throw fail("Not a logical (for logical vector): " + value);
        }
        l.set(index, value1);
      }
      case IntSXP i -> {
        if (!(value instanceof Value.Int(var value1))) {
          throw fail("Not an int (for int vector): " + value);
        }
        i.set(index, value1);
      }
      case RealSXP r -> {
        if (!(value instanceof Value.Real(var value1))) {
          throw fail("Not a real (for real vector): " + value);
        }
        r.set(index, value1);
      }
      case ComplexSXP _ -> throw failUnsupported("Complex scalars");
      case StrSXP s -> {
        if (!(value instanceof Value.Str(var value1))) {
          throw fail("Not a string (for string vector): " + value);
        }
        s.set(index, value1);
      }
      case RawSXP _ -> throw failUnsupported("Raw scalars");
      case VecSXP v -> {
        if (!(value instanceof Value.Sexp(var valueSexp))) {
          throw fail("Not an SEXP (for generic vector): " + value);
        }
        v.set(index, valueSexp);
      }
      case ListSXP l -> {
        if (!(value instanceof Value.Sexp(var valueSexp))) {
          throw fail("Not an SEXP (for list): " + value);
        }
        l.set(index, valueSexp);
      }
      case DotsListSXP d -> {
        if (!(value instanceof Value.Sexp(var valueSexp))) {
          throw fail("Not an SEXP (for dots list): " + value);
        }
        d.set(index, valueSexp);
      }
      case ExprSXP e -> {
        if (!(value instanceof Value.Sexp(var valueSexp))) {
          throw fail("Not an SEXP (for expression vector): " + value);
        }
        e.set(index, valueSexp);
      }
    }
  }

  /// Evaluate a promise that was created by the interpreter.
  public SEXP force(PromSXP promSXP) {
    // If the promise is already forced, return the value.
    var eager = promSXP.boundVal();
    if (eager != null) {
      return eager;
    }

    // Extract the promise.
    var promCode = promises.remove(promSXP);
    if (promCode == null) {
      throw fail("Can't force promise code created outside the interpreter: " + promSXP);
    }

    // If the promise escaped its creating frame, either crash (if it was speculated local) or
    // record the escape as feedback (so the promise won't be speculated local next time).
    if (promCode.escaped) {
      if (promCode.expression.local()) {
        throw fail("forced a speculated-local promise after it escaped");
      }
      recordEscapingPromise(promCode);
    }

    var promExpr = promCode.expression;

    // Record evaluation (before in case it crashes) in the feedback of the scope whose `prom`
    // instruction created this promise (whether or not it escaped its creating frame).
    if (promCode.assignee != null) {
      feedback().get(promCode.scope).recordForce(promCode.assignee);
    }

    // Evaluate the promise, in the environment it captured rather than whichever one its frame is
    // on now (it may have `popenv`'d, or returned altogether if the promise escaped).
    // No restore CFG = can't deopt in promises, at least for now.
    var value =
        promCode.frame.withEnvironment(
            promSXP.env(), () -> run(promCode.frame, promExpr.code(), null));
    if (!(value instanceof Value.Sexp(var valueSexp))) {
      throw fail("Not an SEXP (for promise eval): " + value);
    }

    // Store the result
    promSXP.bind(valueSexp);

    // Sanity check type and return
    checkType(value, promExpr.valueType(), "promise");
    return valueSexp;
  }

  /// A forced promise of `value`, for an argument of a closure that code outside the interpreter
  /// calls and that the caller may not have forced. Its type is that of an unforced promise. In
  /// GNU-R, `outer` passes unforced promises, and the callers that force (`lapply`, `vapply`,
  /// `mapply`, `apply`, `Reduce`) don't force the arguments from their `...`.
  public PromSXP foreignArgument(SEXP value) {
    var promise = SEXPs.promise(value, value, globalEnv);
    foreignArguments.add(promise);
    return promise;
  }

  /// Force if promise, and evaluate children. A symbol is a value (e.g. from `substitute` or
  /// `quote`), so it isn't looked up.
  ///
  /// @throws UnsupportedOperationException if given `LangSXP`; evaluation of those isn't
  /// implemented.
  public Value eval(Value value) {
    if (!(value instanceof Value.Sexp(var valueSexp))) {
      return value;
    }

    return new Value.Sexp(eval(valueSexp));
  }

  private SEXP eval(SEXP valueSexp) {
    return switch (valueSexp) {
      case PromSXP promSxp -> eval(force(promSxp));
      case ListSXP listSxp ->
          listSxp.stream()
              .map(te -> new TaggedElem(te.tag(), eval(te.value())))
              .collect(SEXPs.toList());
      case DotsListSXP dotsSxp ->
          dotsSxp.stream()
              .map(te -> new TaggedElem(te.tag(), eval(te.value())))
              .collect(SEXPs.toDots());
      case LangSXP langSxp ->
          throw failUnsupported("Evaluation of LangSXP not implemented: " + langSxp);
      default -> valueSexp;
    };
  }

  /// Run assumptions in `target` and return true if they all hold.
  private boolean check(Target target) {
    if (!target.phiArgs().isEmpty()) {
      throw fail("checkpoint target has arguments? Can they be in assumptions?");
    }

    for (var stmt : target.bb().statements()) {
      if (!(stmt.expression() instanceof Assume)) {
        break;
      }
      if (!checkAssumption(stmt)) {
        return false;
      }
    }
    return true;
  }

  private boolean checkAssumption(Statement statement) {
    var assumption = ((Assume) statement.expression()).assumption();
    switch (assumption) {
      case AssumeType(var type) -> {
        var value = run(statement.arg(0));
        var actualType = inferType(value, type.ownership());
        return actualType.isSubtypeOf(type);
      }
      case AssumeConstant(var constant) -> {
        var value = run(statement.arg(0));
        return Objects.equals(value, constant);
      }
      case AssumeFunction(var functionRef) -> {
        var function = functionRef.get();

        var value = run(statement.arg(0));
        if (!(value instanceof Value.Sexp(var valueSexp) && valueSexp instanceof CloSXP valueCls)) {
          return false;
        }
        return isStubFor(valueCls, function);
      }
      case AssumeLoadFun(var variable, var functionRef) -> {
        var function = functionRef.get();

        var found = loadFunctionForAssume(variable.name(), topFrame().environment());
        return found != null && isStubFor(found.closure(), function);
      }
      case AssumeLoadVar(var variable, var constant) -> {
        var found = loadVariableForAssume(variable.name(), topFrame().environment());
        return found != null && Objects.equals(found.value(), constant.box());
      }
    }
  }

  /// Simulate deoptless: go to the [Deopt] in `deoptRestoreCfg` at `pc`, assign deopt stack
  /// arguments `deoptStack` values, then "reverse-evaluate" until the checkpoint (pop env for
  /// each [MkEnv]).
  private CFGCursor restoreDeopt(int pc, List<SEXP> deoptStack, @Nullable CFG deoptRestoreCfg) {
    CFGCursor cursor;
    if (deoptRestoreCfg == null) {
      throw fail("can't deopt without restore CFG");
    }

    // Get corresponding deopt BC and run sanity checks
    // Corresponding = same bytecode, and if there are multiple, the one with the dominating
    // predecessor (the other(s) do speculative pure instructions that are redundant in
    // bytecode, but may not be here).
    var deoptBc =
        com.google.common.collect.Streams.stream(bbDfs(deoptRestoreCfg))
            .filter(bb -> bb.jump().expression() instanceof Deopt(var pc1) && pc == pc1)
            .findFirst()
            .orElseThrow(
                () ->
                    fail(
                        "restore CFG has no deopt corresponding to "
                            + pc
                            + "\n"
                            + deoptRestoreCfg));
    if (!(deoptBc.jump().expression() instanceof Deopt)) {
      throw new UnreachableError();
    }
    var argStack = deoptBc.jump().args();
    var checkBc =
        deoptBc.predecessors().stream()
            .findAny()
            .orElseThrow(() -> fail("deopt branch has no predecessors?\n" + deoptRestoreCfg));
    if (!(checkBc.jump().expression() instanceof Checkpoint)) {
      throw fail("deopt branch predecessor is not a checkpoint?\n" + deoptRestoreCfg);
    }
    if (argStack.size() != deoptStack.size()) {
      throw fail(
          "deopt stack size mismatch: expected " + argStack.size() + ", got " + deoptStack.size());
    }

    // The frame still holds the registers of the version we deoptimized *from*. The restore CFG
    // belongs to a different abstraction, so its registers are different objects even where they
    // came from the same bytecode and kept the same name -- each abstraction names its registers in
    // its own namespace. Carry every value across by name, so a baseline register that's live
    // across the checkpoint but isn't part of the bytecode stack the `deopt` carries -- a `[<-`
    // closure looked up before the loop, a `for`'s sequence -- is still there when execution
    // resumes. The bytecode stack is assigned below and wins, being the authoritative restore.
    var valuesByName = new HashMap<String, Value>();
    topFrame().registers().forEach((register, value) -> valuesByName.put(register.name(), value));

    // Only registers that are actually live where we resume. One defined further down the restore
    // CFG, or inside one of its promises, isn't -- and handing it a same-named value from the
    // optimized frame doesn't restore it, it invents a value from an unrelated program point, which
    // an `assume` downstream then reads and fails on.
    var restoreDom = new CfgDominatorTree(deoptRestoreCfg);
    var checkpointIndex = checkBc.statements().size();
    for (var register : deoptRestoreCfg.scope().streamRegisters().toList()) {
      var definingBb = register.definingBB();
      if (definingBb == null || definingBb.owner() != deoptRestoreCfg) {
        continue;
      }
      var definingIndex = register instanceof AssigneeOf a ? a.statement().indexInBB() : -1;
      if (!restoreDom.dominates(definingBb, definingIndex, checkBc, checkpointIndex)) {
        continue;
      }

      var value = valuesByName.get(register.name());
      if (value != null) {
        topFrame().put(register, value);
      }
    }

    // Replace arguments
    for (var i = 0; i < argStack.size(); i++) {
      var arg = argStack.get(i);
      var value = new Value.Sexp(deoptStack.get(i));
      switch (arg) {
        case Constant(var constant) -> {
          if (!value.equals(constant)) {
            throw fail(
                "constant in one restore branch is different than the register in deopt: expected "
                    + constant
                    + ", got "
                    + value);
          }
        }
        case Read(var variable) -> {
          topFrame().put(variable, value);
          recordTypeFeedback(topFrame().scopeFeedback(), variable, value);
        }
        case Consume(var variable) -> {
          topFrame().put(variable, value);
          recordTypeFeedback(topFrame().scopeFeedback(), variable, value);
        }
      }
    }

    // Reverse-evaluate from deopt to checkpoint
    cursor = new CFGCursor(deoptBc, deoptBc.statements().size() - 1);
    while (cursor.instructionIndex() >= 0) {
      var stmt = (Statement) Objects.requireNonNull(cursor.instruction());
      var expression = stmt.expression();
      switch (expression) {
        case MkEnv _ -> {
          try {
            topFrame().popEnv();
          } catch (IllegalStateException e) {
            // There was no pushed env
            throw fail(e.getMessage());
          }
        }
        case Store(var storeType, _) when storeType == StoreType.LOCAL_VAR -> {}
        case Call call when stmt.assignee() != null && isReversiblePureFun(stmt) -> {
          var assigneeValue = topFrame().get(stmt.assignee());
          if (assigneeValue == null) {
            throw fail("deopt box/unbox assignee is uninitialized: " + stmt.assignee());
          }

          // The single call argument (after the elided-closure callee arg at index 0).
          var callArg = stmt.args().get(1);
          var argumentRegister =
              switch (callArg) {
                case Read(var register) -> register;
                case Consume(var register) -> register;
                default ->
                    throw fail("deopt box/unbox argument must be a register, got: " + callArg);
              };

          // Run the inverse (box <-> unbox) of the pure call to recover the argument's value.
          var staticCallee = (StaticFnCallee) call.callee();
          var signature = staticCallee.signature();
          var inverseCallee =
              new StaticFnCallee(
                  staticCallee.functionRef().get() == BOX_FUN ? UNBOX_FUN : BOX_FUN,
                  false,
                  new Signature(
                      ImmutableList.of(signature.returnType()),
                      signature.parameterTypes().getFirst(),
                      signature.effects()));
          var argumentValue =
              Objects.requireNonNull(
                  evalCall(
                      inverseCallee,
                      Constant.ELIDED_CLOSURE,
                      List.of(new Constant(assigneeValue))));
          topFrame().put(argumentRegister, argumentValue);
          recordTypeFeedback(topFrame().scopeFeedback(), argumentRegister, argumentValue);
        }
        default ->
            throw fail(
                "unexpected expression in deopt branch: "
                    + expression
                    + "\nBB:\n"
                    + deoptBc
                    + "CFG:\n"
                    + deoptRestoreCfg);
      }
      cursor.unadvance();
    }
    cursor.moveToEnd(checkBc);
    // Interpreter expects us to be before the next instruction (the checkpoint), not at it.
    cursor.unadvance();
    return cursor;
  }

  private DeoptSnapshot snapshotAtCheckpoint(Target deopt) {
    if (!deopt.phiArgs().isEmpty()) {
      throw fail("Deopt target has phi arguments: " + deopt);
    }

    // Instead of copying the environment, run the deopt branch's stores in it, print the
    // snapshot, and then undo them.
    var undoStores = new ArrayDeque<Runnable>();
    try {
      return snapshotAtCheckpoint(deopt, topFrame().environment(), undoStores);
    } finally {
      undoStores.forEach(Runnable::run);
    }
  }

  private DeoptSnapshot snapshotAtCheckpoint(
      Target deopt, EnvSXP checkpointEnv, ArrayDeque<Runnable> undoStores) {
    var env = checkpointEnv;
    var localRegs = new LinkedHashMap<Register, Value>();
    for (var i = 0; i < deopt.bb().statements().size(); i++) {
      var stmt = deopt.bb().statements().get(i);
      switch (stmt.expression()) {
        case MkEnv _ -> env = new UserEnvSXP(env);
        case Call call when stmt.assignee() != null && isReversiblePureFun(stmt) -> {
          // Substitute already-snapshotted registers with their constant values, then evaluate the
          // (pure box/unbox) call. The callee arg at index 0 is the elided closure.
          var callArgs =
              stmt.args().subList(1, stmt.argCount()).stream()
                  .map(
                      arg ->
                          switch (arg) {
                            case Read(var register) when localRegs.containsKey(register) ->
                                (Argument) new Constant(localRegs.get(register));
                            case Consume(var register) when localRegs.containsKey(register) ->
                                (Argument) new Constant(localRegs.get(register));
                            default -> arg;
                          })
                  .toList();
          localRegs.put(
              stmt.assignee(),
              Objects.requireNonNull(evalCall(call.callee(), stmt.arg(0), callArgs)));
        }
        case Store(var storeType, var variable) when storeType == StoreType.LOCAL_VAR -> {
          var value = runInSnapshotDeopt(stmt.arg(0), localRegs);
          if (!(value instanceof Value.Sexp(var valueSexp))) {
            throw fail("Can't store non-SEXP in environment: " + value);
          }
          var name = variable.name();
          if (env == checkpointEnv) {
            var previous = env.getLocal(name);
            undoStores.push(
                () ->
                    previous.ifPresentOrElse(
                        v -> checkpointEnv.set(name, v), () -> checkpointEnv.remove(name)));
          }
          env.set(name, valueSexp);
        }
        // Only the snapshot's printing sees this promise, and it doesn't print an unforced
        // promise's code.
        case Promise promise when stmt.assignee() != null ->
            localRegs.put(
                stmt.assignee(),
                new Value.Sexp(
                    SEXPs.promise(Objects.requireNonNullElse(promise.expr(), SEXPs.NULL), env)));
        default ->
            throw fail(
                "Unsupported expression in deopt branch at index " + i + ": " + stmt.expression());
      }
    }

    var deoptJump = deopt.bb().jump();
    var pc = ((Deopt) deoptJump.expression()).pc();
    var bcStack =
        deoptJump.args().stream()
            .map(arg -> runInSnapshotDeopt(arg, localRegs))
            .map(
                value -> {
                  if (!(value instanceof Value.Sexp(var sexp))) {
                    throw fail("Deopt stack value not SEXP: " + value);
                  }
                  return sexp;
                })
            .collect(ImmutableList.toImmutableList());

    return new DeoptSnapshot(topFrame().function(), pc, bcStack, env);
  }

  private Value runInSnapshotDeopt(Argument arg, LinkedHashMap<Register, Value> localRegs) {
    return switch (arg) {
      case Read(var register) when localRegs.containsKey(register) -> localRegs.get(register);
      case Consume(var register) when localRegs.containsKey(register) -> localRegs.get(register);
      default -> run(arg);
    };
  }

  private boolean isReversiblePureFun(Statement statement) {
    return statement.expression()
            instanceof Call(StaticFnCallee(var functionRef, var isDispatch, _))
        && !isDispatch
        // args = [elided-closure callee arg, single call arg]
        && statement.argCount() == 2
        && statement.arg(0).equals(Constant.ELIDED_CLOSURE)
        && (functionRef.get() == BOX_FUN || functionRef.get() == UNBOX_FUN);
  }

  private void recordTypeFeedback(AbstractionFeedback feedback, Register variable, Value value) {
    feedback.recordType(variable, inferType(value, Ownership.SHARED));
  }

  /// Compute the runtime signature to select a dispatch version of a function.
  ///
  /// In the process, checks that `arguments` are instances of `explicit`'s parameter types, and
  /// throws [InternalInterpretException] if they don't.
  private Signature computeSignature(
      Abstraction baseline, @Nullable Signature explicit, List<Value> arguments) {
    if (explicit == null) {
      return inferSignature(baseline, arguments);
    }

    if (explicit.parameterTypes().size() != arguments.size()) {
      throw fail(
          "Argument count mismatch (with signature): expected "
              + explicit.parameterTypes().size()
              + ", got "
              + arguments.size());
    }
    var numParameters = arguments.size();

    var argumentTypes = ImmutableList.<Type>builderWithExpectedSize(numParameters);
    var parameterStrictnesses = ImmutableBoolArray.builder(numParameters);
    for (var i = 0; i < numParameters; i++) {
      var parameterType = explicit.parameterTypes().get(i);
      var parameterStrictness = explicit.parameterStrictnesses().get(i);
      var argument = arguments.get(i);

      var argumentType = checkType(argument, parameterType, "argument " + i + " (for signature)");
      argumentTypes.add(argumentType);
      parameterStrictnesses.add(parameterStrictness && !argumentType.isValue());
    }

    // `implicit`'s return type and effects are TOP, since we can't infer anything about them.
    return new Signature(
        argumentTypes.build(),
        parameterStrictnesses.build(),
        explicit.returnType(),
        explicit.effects());
  }

  /// Infer the `value`'s type, check it against `expected`, and return it.
  ///
  /// @throws InternalInterpretException if `value` isn't an instance.
  private Type checkType(Value value, Type expected, String context) {
    var actual = inferType(value, expected.ownership());
    if (!actual.isSubtypeOf(expected)) {
      // Give these shared ownerships in the error message, since ownerships aren't the problem.
      throw fail(
          "Type mismatch in "
              + context
              + ": "
              + value
              + " {:"
              + actual.withOwnership(Ownership.SHARED)
              + "}"
              + " isn't a(n) "
              + expected.withOwnership(Ownership.SHARED));
    }
    return actual;
  }

  private Signature inferSignature(Abstraction baseline, List<Value> arguments) {
    return new Signature(
        arguments.stream()
            .map(a -> inferType(a, Ownership.SHARED))
            .collect(ImmutableList.toImmutableList()),
        baseline.returnType(),
        baseline.effects());
  }

  /// Infer the type of the value, giving it the ownership iff permissible.
  ///
  /// If the type is only well-formed as shared, it's returned as shared regardless of the given
  /// ownership.
  public Type inferType(Value value, Ownership ownership) {
    // We can do better than `Type.of` for promises,
    // since we create promises with stub code.
    if (value instanceof Value.Sexp(var sexp) && sexp instanceof PromSXP promSxp) {
      if (foreignArguments.contains(promSxp)) {
        return Type.promise(Type.ANY_VALUE_SEXP, Effects.REFLECT);
      }
      var promise = promises.get(promSxp);
      if (promise != null) {
        return Type.promise(promise.expression.valueType(), promise.expression.effects());
      }
    }

    var type = value.type();
    // Set ownership only if the type is well-formed with it.
    return type.kind().isWellFormedWithOwnership() ? type.withOwnership(ownership) : type;
  }

  private void checkEvaluation() {
    if (stack.isEmpty()) {
      throw new IllegalStateException("can only be called during evaluation");
    }
  }

  private StackFrame topFrame() {
    if (stack.isEmpty()) {
      throw new IllegalStateException("stack is empty");
    }
    return stack.getLast();
  }

  /// The environment of the current (innermost) call frame, e.g. where a reflective builtin like
  /// `substitute` is being evaluated (builtins don't push their own frame).
  public EnvSXP currentEnvironment() {
    return topFrame().environment();
  }

  /// The environment of the call frame `which` frames relative to the current one, for
  /// `sys.frame(which)` where `which <= 0` (`0` = current frame, `-1` = caller, ...).
  ///
  /// Like GNU-R, this counts the calls below the one whose frame is current: forcing a promise
  /// pushes the frame that created it again, and a fallback pushes a frame before the version it
  /// calls, neither of which is a call.
  ///
  /// @throws InterpretException If `which > 0` (unsupported), or there's no such frame.
  EnvSXP relativeFrameEnvironment(int which) {
    if (which > 0) {
      throw failUnsupported("`sys.frame` with a positive frame number: " + which);
    }
    var calls = stack.stream().filter(f -> !f.isFallback()).distinct().toList();
    var index = calls.indexOf(topFrame()) + which;
    if (index < 0) {
      throw fail("`sys.frame(" + which + ")`: no such frame");
    }
    return calls.get(index).environment();
  }

  /// The environment of `promValue` for `r$x` or `r$x = a`, which are only defined on an unforced
  /// promise.
  private EnvSXP reflectiveEnv(Value promValue) {
    if (!(promValue instanceof Value.Sexp(var promSexp) && promSexp instanceof PromSXP promise)) {
      throw fail("Can't reflectively access a non-promise: " + promValue);
    }
    if (promise.boundVal() != null) {
      throw fail("reflective access to a forced promise");
    }
    var env = promise.env();
    recordReflectiveEnv(env);
    return env;
  }

  /// Records that `env` was reflectively accessed: if it's a tracked user environment (created by
  /// an [MkEnv]), marks its `mkenv` [reflective][AbstractionFeedback#reflectiveEnvs] in its closure
  /// version's feedback.
  ///
  /// @throws InterpretException If `env`'s `mkenv` isn't [MkEnvType#REGULAR], i.e. the compiler
  /// assumed it wouldn't be reflectively accessed but it was.
  public void recordReflectiveEnv(EnvSXP env) {
    var position = userEnvPositions.get(env);
    if (position == null) {
      // Not a tracked user environment (e.g. the global or base environment): nothing to record.
      return;
    }

    if (mkEnvTypeOf(position) != MkEnvType.REGULAR) {
      throw fail(
          "Reflective access to a speculated-non-reflective ("
              + mkEnvTypeOf(position)
              + ") environment created at:\n"
              + position);
    }

    feedback()
        .get(Objects.requireNonNull(position.parentBB()).owner().scope())
        .reflectiveEnvs
        .add(position);
  }

  /// Records that the current statement, a `[<-` or `[[<-` call, grew its vector
  /// ([AbstractionFeedback#growingSubAssigns]).
  public void recordGrowingSubAssign() {
    var call = topFrame().currentStatement();
    feedback()
        .get(Objects.requireNonNull(call.parentBB()).owner().scope())
        .growingSubAssigns
        .add(call);
  }

  /// The [type][MkEnvType] of the [MkEnv] `mkenv` statement.
  static MkEnvType mkEnvTypeOf(Statement mkenv) {
    return ((MkEnv) mkenv.expression()).type();
  }

  private @Nullable AssumeLoadFunLookup loadFunctionForAssume(String name, EnvSXP env) {
    while (!(env instanceof EmptyEnvSXP)) {
      var value = env.getLocal(name).orElse(null);
      if (value != null) {
        if (value instanceof PromSXP promSXP) {
          if (promSXP.boundVal() == null) {
            return null;
          }
          value = promSXP.boundVal();
        }
        if (value instanceof CloSXP cloSXP) {
          return new AssumeLoadFunLookup(env, cloSXP);
        }
      }
      env = env.parent();
    }
    return null;
  }

  /// Whether `closure` is this interpreter's stub for `function`.
  ///
  /// Not plain identity, because [GlobalModules#BASE] and [GlobalModules#BUILTINS] are two separate
  /// parses of the same `builtins.fir`, so every function it defines exists as two distinct
  /// [Function] objects. `GlobalModules`' own initializer treats them as one -- it skips a base
  /// binding whose name is "already defined (shared by `BUILTINS`)" -- and so does the optimizer,
  /// which can speculate on `BUILTINS`' copy of a name the interpreter binds to `BASE`'s. Comparing
  /// by identity there rejects a speculation that is in fact about the same function, every time.
  private boolean isStubFor(CloSXP closure, Function function) {
    var extracted = extractClosure(closure);
    if (extracted == function) {
      return true;
    }
    return extracted != null
        && extracted.name().equals(function.name())
        && isGlobalBuiltin(extracted)
        && isGlobalBuiltin(function);
  }

  /// Whether `function` is one of the two copies of a `builtins.fir` definition.
  private static boolean isGlobalBuiltin(Function function) {
    var owner = function.owner();
    return owner == GlobalModules.BASE || owner == GlobalModules.BUILTINS;
  }

  /// If the closure was produced by [#closureStub(Function, EnvSXP)], returns the [Function].
  public @Nullable Function extractClosure(CloSXP cloSxp) {
    var function = closures.get(cloSxp);
    if (function == null) {
      // Closure wasn't created by this interpreter
      return null;
    }
    // Don't check `GlobalModules.INTRINSICS` because they're never stubs.
    if (module.localFunction(function.name()) != function
        && GlobalModules.BASE.localFunction(function.name()) != function
        && GlobalModules.BUILTINS.localFunction(function.name()) != function
        && attached.localFunction(function.name()) != function) {
      // Closure was removed or is from another interpreter.
      return null;
    }
    return function;
  }

  /// Returns a [CloSXP] wrapping the [Function], which can be function looked-up and dynamically
  /// called by the interpreter.
  public CloSXP closureStub(Function function, EnvSXP enclosingEnv) {
    var codeStub = SEXPs.lang(SEXPs.symbol(".Interpret"), SEXPs.symbol(function.name().name()));
    var sexp = SEXPs.closure(function.formals(), codeStub, enclosingEnv);
    closures.put(sexp, function);
    return sexp;
  }

  /// Returns a [PromSXP] wrapping the [Promise], which can be forced by the interpreter.
  ///
  /// The [PromSXP]'s code is the promise's source expression, or the wrapped value (see
  /// [Promise#wrappedValue()]), or else a stub that [#isPromiseCodeStub(SEXP)] recognizes. An
  /// [eager][Promise#eager] promise is created forced.
  public PromSXP promiseStub(@Nullable Register assignee, Promise promExpr) {
    var wrapped = promExpr.wrappedValue();
    var wrappedSexp =
        wrapped != null && run(wrapped) instanceof Value.Sexp(var value) ? value : null;
    SEXP codeStub;
    if (promExpr.expr() != null) {
      codeStub = promExpr.expr();
    } else if (wrappedSexp != null) {
      codeStub = wrappedSexp;
    } else {
      codeStub =
          SEXPs.lang(
              SEXPs.symbol(".Interpret"),
              SEXPs.lang(SEXPs.symbol("promise"), SEXPs.integer(promExpr.hashCode())));
    }
    var frame = topFrame();
    var sexp =
        SEXPs.promise(
            codeStub,
            promExpr.eager() ? Objects.requireNonNull(wrappedSexp) : SEXPs.UNBOUND_VALUE,
            frame.environment());
    var promCode =
        new PromiseCode(promExpr, frame, assignee, frame.scope(), frame.currentStatement());
    promises.put(sexp, promCode);
    frame.addPromise(promCode);
    return sexp;
  }

  /// Whether `code` is the code of a [PromSXP] that [#promiseStub] made for a promise without a
  /// source expression.
  public static boolean isPromiseCodeStub(SEXP code) {
    return code instanceof LangSXP lang
        && lang.fun() instanceof RegSymSXP fun
        && fun.name().equals(".Interpret")
        && lang.args().size() == 1
        && lang.args().get(0).value() instanceof LangSXP;
  }

  /// Records that the promise created at `promCode`'s position escaped, in its version's feedback
  /// ([AbstractionFeedback#escapingPromises]).
  private void recordEscapingPromise(PromiseCode promCode) {
    var position = promCode.position;
    if (position == null) {
      return;
    }
    feedback()
        .get(Objects.requireNonNull(position.parentBB()).owner().scope())
        .escapingPromises
        .add(position);
  }

  private record AssumeLoadFunLookup(EnvSXP environment, CloSXP closure) {}

  private record AssumeLoadVarLookup(EnvSXP environment, SEXP value) {}

  private @Nullable AssumeLoadVarLookup loadVariableForAssume(String name, EnvSXP env) {
    while (!(env instanceof EmptyEnvSXP)) {
      var value = env.getLocal(name).orElse(null);
      if (value != null) {
        return new AssumeLoadVarLookup(env, value);
      }
      env = env.parent();
    }
    return null;
  }

  @Override
  public InterpretException fail(String message, @Nullable Throwable cause) {
    return new InternalInterpretException(message, cause, stack, globalEnv);
  }

  public InterpretException failUnsupported(String message) {
    return new InternalInterpretUnsupportedException(
        message, null, stack.size() == lazyUnsupportedDepth ? null : stack, globalEnv);
  }

  public String stackToString() {
    return Printer.use(this::printStack);
  }

  public void printStack(Printer p) {
    PrintStack.printStack(p, stack, globalEnv);
  }

  /// Result of executing a jump instruction.
  private sealed interface ControlFlow {
    record Goto(Target next) implements ControlFlow {}

    record Return(Value value) implements ControlFlow {}

    record Deopt(int pc, List<SEXP> stack) implements ControlFlow {}
  }
}
