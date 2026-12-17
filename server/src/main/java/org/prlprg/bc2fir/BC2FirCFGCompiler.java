package org.prlprg.bc2fir;

import static org.prlprg.bc.BCCompiler.MATH1_FUNS;
import static org.prlprg.fir.GlobalModules.BUILTINS;
import static org.prlprg.fir.GlobalModules.INTRINSICS;

import com.google.common.collect.ImmutableList;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.prlprg.bc.BCCompiler;
import org.prlprg.bc.Bc;
import org.prlprg.bc.BcInstr;
import org.prlprg.bc.BcInstr.Add;
import org.prlprg.bc.BcInstr.And;
import org.prlprg.bc.BcInstr.And1st;
import org.prlprg.bc.BcInstr.And2nd;
import org.prlprg.bc.BcInstr.BaseGuard;
import org.prlprg.bc.BcInstr.BrIfNot;
import org.prlprg.bc.BcInstr.CallBuiltin;
import org.prlprg.bc.BcInstr.CallSpecial;
import org.prlprg.bc.BcInstr.CheckFun;
import org.prlprg.bc.BcInstr.Colon;
import org.prlprg.bc.BcInstr.DdVal;
import org.prlprg.bc.BcInstr.DdValMissOk;
import org.prlprg.bc.BcInstr.DecLnk;
import org.prlprg.bc.BcInstr.DecLnkStk;
import org.prlprg.bc.BcInstr.DeclnkN;
import org.prlprg.bc.BcInstr.Div;
import org.prlprg.bc.BcInstr.DoDots;
import org.prlprg.bc.BcInstr.DoLoopBreak;
import org.prlprg.bc.BcInstr.DoLoopNext;
import org.prlprg.bc.BcInstr.DoMissing;
import org.prlprg.bc.BcInstr.Dollar;
import org.prlprg.bc.BcInstr.DollarGets;
import org.prlprg.bc.BcInstr.DotCall;
import org.prlprg.bc.BcInstr.DotsErr;
import org.prlprg.bc.BcInstr.Dup2nd;
import org.prlprg.bc.BcInstr.EndAssign;
import org.prlprg.bc.BcInstr.EndAssign2;
import org.prlprg.bc.BcInstr.EndFor;
import org.prlprg.bc.BcInstr.EndLoopCntxt;
import org.prlprg.bc.BcInstr.Eq;
import org.prlprg.bc.BcInstr.Exp;
import org.prlprg.bc.BcInstr.Expt;
import org.prlprg.bc.BcInstr.Ge;
import org.prlprg.bc.BcInstr.GetBuiltin;
import org.prlprg.bc.BcInstr.GetFun;
import org.prlprg.bc.BcInstr.GetGlobFun;
import org.prlprg.bc.BcInstr.GetIntlBuiltin;
import org.prlprg.bc.BcInstr.GetVar;
import org.prlprg.bc.BcInstr.GetVarMissOk;
import org.prlprg.bc.BcInstr.GetterCall;
import org.prlprg.bc.BcInstr.Gt;
import org.prlprg.bc.BcInstr.IncLnk;
import org.prlprg.bc.BcInstr.IncLnkStk;
import org.prlprg.bc.BcInstr.Invisible;
import org.prlprg.bc.BcInstr.IsCharacter;
import org.prlprg.bc.BcInstr.IsComplex;
import org.prlprg.bc.BcInstr.IsDouble;
import org.prlprg.bc.BcInstr.IsInteger;
import org.prlprg.bc.BcInstr.IsLogical;
import org.prlprg.bc.BcInstr.IsNull;
import org.prlprg.bc.BcInstr.IsNumeric;
import org.prlprg.bc.BcInstr.IsObject;
import org.prlprg.bc.BcInstr.IsSymbol;
import org.prlprg.bc.BcInstr.LdConst;
import org.prlprg.bc.BcInstr.LdFalse;
import org.prlprg.bc.BcInstr.LdNull;
import org.prlprg.bc.BcInstr.LdTrue;
import org.prlprg.bc.BcInstr.Le;
import org.prlprg.bc.BcInstr.Log;
import org.prlprg.bc.BcInstr.LogBase;
import org.prlprg.bc.BcInstr.Lt;
import org.prlprg.bc.BcInstr.MakeClosure;
import org.prlprg.bc.BcInstr.MakeProm;
import org.prlprg.bc.BcInstr.Math1;
import org.prlprg.bc.BcInstr.Mul;
import org.prlprg.bc.BcInstr.Ne;
import org.prlprg.bc.BcInstr.Not;
import org.prlprg.bc.BcInstr.Or;
import org.prlprg.bc.BcInstr.Or1st;
import org.prlprg.bc.BcInstr.Or2nd;
import org.prlprg.bc.BcInstr.Pop;
import org.prlprg.bc.BcInstr.PrintValue;
import org.prlprg.bc.BcInstr.PushArg;
import org.prlprg.bc.BcInstr.PushConstArg;
import org.prlprg.bc.BcInstr.PushFalseArg;
import org.prlprg.bc.BcInstr.PushNullArg;
import org.prlprg.bc.BcInstr.PushTrueArg;
import org.prlprg.bc.BcInstr.SeqAlong;
import org.prlprg.bc.BcInstr.SeqLen;
import org.prlprg.bc.BcInstr.SetTag;
import org.prlprg.bc.BcInstr.SetVar;
import org.prlprg.bc.BcInstr.SetVar2;
import org.prlprg.bc.BcInstr.SetterCall;
import org.prlprg.bc.BcInstr.SpecialSwap;
import org.prlprg.bc.BcInstr.Sqrt;
import org.prlprg.bc.BcInstr.StartAssign;
import org.prlprg.bc.BcInstr.StartAssign2;
import org.prlprg.bc.BcInstr.StartFor;
import org.prlprg.bc.BcInstr.StartLoopCntxt;
import org.prlprg.bc.BcInstr.StepFor;
import org.prlprg.bc.BcInstr.Sub;
import org.prlprg.bc.BcInstr.Switch;
import org.prlprg.bc.BcInstr.UMinus;
import org.prlprg.bc.BcInstr.UPlus;
import org.prlprg.bc.BcInstr.Visible;
import org.prlprg.bc.BcLabel;
import org.prlprg.bc.ConstPool.Idx;
import org.prlprg.bc.LabelName;
import org.prlprg.fir.analyze.type.InferEffects;
import org.prlprg.fir.analyze.type.InferType;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.argument.Argument;
import org.prlprg.fir.ir.argument.Constant;
import org.prlprg.fir.ir.argument.Read;
import org.prlprg.fir.ir.assumption.AssumeConstant;
import org.prlprg.fir.ir.callee.DynamicCallee;
import org.prlprg.fir.ir.callee.StaticFnCallee;
import org.prlprg.fir.ir.cfg.BB;
import org.prlprg.fir.ir.cfg.BBRef;
import org.prlprg.fir.ir.cfg.CFG;
import org.prlprg.fir.ir.cfg.cursor.CFGCursor;
import org.prlprg.fir.ir.cfg.cursor.JumpInsertion;
import org.prlprg.fir.ir.expression.Assume;
import org.prlprg.fir.ir.expression.Cast;
import org.prlprg.fir.ir.expression.Closure;
import org.prlprg.fir.ir.expression.Expression;
import org.prlprg.fir.ir.expression.Force;
import org.prlprg.fir.ir.expression.Load;
import org.prlprg.fir.ir.expression.Load.LoadType;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.expression.MkEnv.MkEnvType;
import org.prlprg.fir.ir.expression.MkVector;
import org.prlprg.fir.ir.expression.PopEnv;
import org.prlprg.fir.ir.expression.Promise;
import org.prlprg.fir.ir.expression.Store;
import org.prlprg.fir.ir.expression.Store.StoreType;
import org.prlprg.fir.ir.instruction.Checkpoint;
import org.prlprg.fir.ir.instruction.Deopt;
import org.prlprg.fir.ir.instruction.Goto;
import org.prlprg.fir.ir.instruction.If;
import org.prlprg.fir.ir.instruction.Jump;
import org.prlprg.fir.ir.instruction.Return;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.ir.instruction.Unreachable;
import org.prlprg.fir.ir.module.Function;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.fir.ir.phi.Target;
import org.prlprg.fir.ir.type.Concreteness;
import org.prlprg.fir.ir.type.Effects;
import org.prlprg.fir.ir.type.Kind;
import org.prlprg.fir.ir.type.Signature;
import org.prlprg.fir.ir.type.Type;
import org.prlprg.fir.ir.value.Value;
import org.prlprg.fir.ir.variable.AssigneeOf;
import org.prlprg.fir.ir.variable.BlockParameter;
import org.prlprg.fir.ir.variable.FunctionParameter;
import org.prlprg.fir.ir.variable.NamedVariable;
import org.prlprg.fir.ir.variable.OptionalNamedVariable;
import org.prlprg.fir.ir.variable.Register;
import org.prlprg.fir.ir.variable.Variable;
import org.prlprg.parseprint.Printer;
import org.prlprg.session.GNURSession;
import org.prlprg.session.RSession;
import org.prlprg.sexp.ArgumentMatcher;
import org.prlprg.sexp.Attributes;
import org.prlprg.sexp.BCodeSXP;
import org.prlprg.sexp.LangSXP;
import org.prlprg.sexp.ListSXP;
import org.prlprg.sexp.NilSXP;
import org.prlprg.sexp.PrimVectorSXP;
import org.prlprg.sexp.RegSymSXP;
import org.prlprg.sexp.SEXP;
import org.prlprg.sexp.SEXPs;
import org.prlprg.sexp.SymSXP;
import org.prlprg.sexp.VecSXP;
import org.prlprg.sexp.parseprint.SEXPPrintOptions;
import org.prlprg.util.Lists;
import org.prlprg.util.Reflection;
import org.prlprg.util.Strings;

/// Stores state to compile a promise or closure's code from GNU-R bytecode into FIŘ.
///
/// This could be a set of functions but they would be *very* large and/or pass around lots of
/// variables. Instead, it's a class and those commonly-passed variables are fields.
public final class BC2FirCFGCompiler {
  // region compiler data
  // - Some of it is constant through the compilation, some changes as instructions are compiled.
  private final @Nullable RSession r;
  private final InferType inferType;
  private final CFG cfg;
  private final Bc bc;
  private final @Nullable ModuleBcOriginMap bytecodes;
  private final @Nullable FunctionBcOrigin origin;
  private final Set<String> unknownCallees;
  private final Map<Integer, BB> bbByLabel = new HashMap<>();
  private final Set<BB> bbsWithPhis = new HashSet<>();
  /// The blocks that a live block jumps to. GNU-R's compiler doesn't count the value of a `break`,
  /// `next` or `return` on its stack, so the code after one has a stack that is one value short,
  /// and it never runs. It's compiled into dead blocks, whose jumps are `unreachable` and so don't
  /// give a block its phis.
  private final Set<BB> liveBbs = new HashSet<>();
  private final Set<BB> deadBbs = new HashSet<>();
  private boolean isDead = false;
  private int bcPos = 0;
  private final CFGCursor cursor;
  private int numDeopts = 0;
  private final List<Argument> stack = new ArrayList<>();
  private final List<Loop> loopStack = new ArrayList<>();
  private final List<ComplexAssign> complexAssignStack = new ArrayList<>();
  private final List<Call> callStack = new ArrayList<>();
  private final Map<NamedVariable, FunctionParameter> parameters = new HashMap<>();
  private @Nullable Set<NamedVariable> storedVariables;

  // endregion compiler data

  // region constructor
  /// Create the compiler, but don't compile `bc` into `cfg` yet.
  ///
  /// If `bytecodes` is non-`null`, the GNU-R bytecode of every inner closure is recorded in it.
  ///
  /// If `origin` is non-`null`, `bc` is the bytecode it was recorded for, and the registers of the
  /// instructions the copy-and-patch JIT records feedback for, and the `GETVAR`s that push a
  /// parameter's argument, are recorded in it. It's `null` for promise bodies, whose feedback the
  /// JIT records separately (and which we don't read).
  ///
  /// `unknownCallees` are those of the function whose frame the code runs in (see
  /// [BC2FirClosureCompiler]), which its inner closures get.
  BC2FirCFGCompiler(
      @Nullable RSession r,
      CFGCursor cursor,
      Bc bc,
      @Nullable ModuleBcOriginMap bytecodes,
      @Nullable FunctionBcOrigin origin,
      Set<String> unknownCallees) {
    this.r = r;
    cfg = cursor.cfg();
    inferType = new InferType(cfg.scope());
    this.bc = bc;
    this.bytecodes = bytecodes;
    this.origin = origin;
    this.unknownCallees = unknownCallees;
    this.cursor = cursor;
  }

  // endregion constructor

  // region compile closure entry
  /// Compile initial environment with parameters.
  void compileClosureEntry(List<NamedVariable> parameterNames, List<SEXP> parameterValues) {
    // Create the closure's environment
    cursor.insert(new Statement(new MkEnv(MkEnvType.REGULAR)));

    // Compile parameters
    for (var i = 0; i < parameterNames.size(); i++) {
      var parameter = scope().parameters().get(i);
      var parameterName = parameterNames.get(i);
      var parameterDefault = parameterValues.get(i);
      parameters.put(parameterName, parameter);
      compileParameter(parameter, parameterName, parameterDefault);
    }
  }

  private void compileParameter(
      FunctionParameter parameter, NamedVariable parameterName, SEXP parameterDefault) {
    // Note: We don't use all `CFGCompiler` machinery,
    // e.g. we don't track phis because they're trivial.

    // Declare parameter local named variable (only for documentation unless type is DOTS)
    var parameterVarType = parameter.type().withConcreteness(Concreteness.MAYBE);
    scope().setNamedVariableType(parameterName, parameterVarType);

    // Compile "compute default" if necessary, then "store parameter"
    if (parameterDefault == SEXPs.MISSING_ARG) {
      // The parameter never has a default, so just compile "store provided parameter"
      insert(new Store(StoreType.LOCAL_VAR, parameterName), new Read(parameter));
    } else {
      // Compile "compute default if missing, otherwise store provided parameter"

      // Small optimization: if the parameter is a constant, we don't need to create a promise
      // and branch to store the promise.
      // It's also particularly useful for testing to generate branches to the same BB,
      // since they're an SSA edge case.
      // Not in an S4 generic: S4 dispatch gives a default's promise the method's default
      // (`R_execMethod`), so the default must be a promise, as GNU-R binds it.
      var defaultIsConstant =
          (parameterDefault instanceof NilSXP || parameterDefault instanceof PrimVectorSXP<?>)
              && !mentionsStandardGeneric(bc.consts().getFirst());

      var computeDefaultBb = defaultIsConstant ? null : cfg.addBB();
      var afterBb = cfg.addBB();
      var parameterPhi =
          new BlockParameter(scope().freshName(parameterName.name() + "_orDefault"), Type.ANY_SEXP);

      var parameterIsMissing =
          insertAndReturn(
              parameterName.name() + "_isMissing",
              builtin(
                  "missing",
                  new Signature(ImmutableList.of(Type.ANY_SEXP), Type.BOOLEAN, Effects.NONE),
                  new Read(parameter)));
      cursor.advance();
      if (defaultIsConstant) {
        // Both targets are `afterBb`; the true target's phi is the default, the false target's is
        // the provided parameter.
        cursor.replace(
            new Jump(
                new If(new BBRef(afterBb), new BBRef(afterBb), 1),
                List.of(parameterIsMissing, new Constant(parameterDefault), new Read(parameter))));
      } else {
        cursor.replace(
            new Jump(
                new If(new BBRef(computeDefaultBb), new BBRef(afterBb), 0),
                List.of(parameterIsMissing, new Read(parameter))));

        cursor.moveToStart(computeDefaultBb);
        var defaultParameter = compilePromise(parameterDefault);
        cursor.advance();
        cursor.replace(new Jump(new Goto(new BBRef(afterBb)), List.of(defaultParameter)));
      }

      cursor.moveToStart(afterBb);
      afterBb.appendPhiParameter(parameterPhi);
      insert(new Store(StoreType.LOCAL_VAR, parameterName), new Read(parameterPhi));
    }
  }

  /// Whether `sexp` mentions `standardGeneric`, also in inner functions and promises (which
  /// errs toward true).
  private static boolean mentionsStandardGeneric(SEXP sexp) {
    return switch (sexp) {
      case RegSymSXP symbol -> symbol.name().equals("standardGeneric");
      case LangSXP call ->
          mentionsStandardGeneric(call.fun())
              || call.args().values().stream().anyMatch(BC2FirCFGCompiler::mentionsStandardGeneric);
      case ListSXP list ->
          list.values().stream().anyMatch(BC2FirCFGCompiler::mentionsStandardGeneric);
      case VecSXP vector -> vector.stream().anyMatch(BC2FirCFGCompiler::mentionsStandardGeneric);
      case BCodeSXP code ->
          code.bc().consts().stream().anyMatch(BC2FirCFGCompiler::mentionsStandardGeneric);
      default -> false;
    };
  }

  // endregion compile closure entry

  // region compile bc loop
  /// Actually compile `bc` into `cfg`.
  void compileBc() {
    // Start with a basic block for each section of bytecode separated by a label.
    addBcLabelBBs();

    try {
      var code = bc.code();

      // Translate each bytecode into one or more instructions.
      // Note that some bytecode translate into subgraphs with their own basic blocks.
      for (bcPos = 0; bcPos < code.size(); bcPos++) {
        // Remember: a label in between bytecode indicates another block...
        if (bbByLabel.containsKey(bcPos) && bbByLabel.get(bcPos) != cursor.bb()) {
          var nextBb = bbByLabel.get(bcPos);
          // ...and if there's no explicit jump before the label, an implicit GOTO.
          if (!cursor.isAtLocalEnd()) {
            setJump(goto_(nextBb));
          }
          moveTo(nextBb);
        }

        addBcInstrIrInstrs(code.get(bcPos));
      }
      assertStacksAreEmpty();
    } catch (Throwable e) {
      // If we get a real error, we still want position information when this gets printed.
      throw switch (e) {
        case BC2FirCFGCompilerException e1 -> e1;
        case BC2FirClosureCompilerUnsupportedException e1 ->
            new BC2FirCFGCompilerUnsupportedException(
                "can't compile nested", bc, bcPos, cursor, e1);
        default -> new BC2FirCFGCompilerException("uncaught exception", bc, bcPos, cursor, e);
      };
    }
  }

  // endregion compile bc loop

  // region add BB for each bytecode label
  /// Add a basic block for every label in the bytecode.
  ///
  /// "Label in the bytecode" = relative offset in a jump instruction.
  private void addBcLabelBBs() {
    for (var instr : bc.code()) {
      addBcLabelBBs(instr);
    }
  }

  /// Add a basic block for every label in the instruction, i.e. the relative offset if it's a
  /// jump instruction.
  ///
  /// Multiple instructions may point to the same bytecode position. In that case, after the block
  /// is inserted, subsequent instructions don't insert another block for the same position.
  private void addBcLabelBBs(BcInstr instr) {
    if (!(instr instanceof Record instrAsRecord)) {
      throw new AssertionError("bytecode instructions should all be java records");
    }

    if (instr instanceof Switch(var _, var _, var chrLabelsIdx, var numLabelsIdx)) {
      // `switch` is special, because the labels are encoded in the constant pool.
      var chrLabels = chrLabelsIdx == null ? null : get(chrLabelsIdx);
      var numLabels = numLabelsIdx == null ? null : get(numLabelsIdx);
      if (chrLabels != null) {
        for (var i = 0; i < chrLabels.size(); i++) {
          var labelPos = chrLabels.get(i);
          ensureBbAt(new BcLabel(labelPos));
        }
      }
      if (numLabels != null) {
        for (var i = 0; i < numLabels.size(); i++) {
          var labelPos = numLabels.get(i);
          ensureBbAt(new BcLabel(labelPos));
        }
      }
      return;
    }
    // A guard falls through to its label (the fallback deoptimizes).
    if (instr instanceof BaseGuard) {
      return;
    }

    for (var component : instr.getClass().getRecordComponents()) {
      var clazz = component.getType();
      var labelName = component.getAnnotation(LabelName.class);
      var value = Reflection.getComponentValue(instrAsRecord, component);
      assert clazz == BcLabel.class || labelName == null
          : "only BcLabel fields should be annotated with @LabelName";
      assert clazz != BcLabel.class || labelName != null
          : "BcLabel fields should be annotated with @LabelName";

      if (clazz == BcLabel.class && value != null) {
        ensureBbAt((BcLabel) value);
      }
    }
  }

  /// Adds a basic block and maps it to the given label, if a basic block for the given label
  /// doesn't already exist (otherwise no-op).
  private void ensureBbAt(BcLabel label) {
    int pos = label.target();
    if (!bbByLabel.containsKey(pos)) {
      bbByLabel.put(pos, cfg.addBB());
    }
  }

  // endregion add BB for each bytecode label

  // region compile instructions
  private void addBcInstrIrInstrs(BcInstr instr) {
    switch (instr) {
      case BcInstr.Return() -> {
        // A `return` in a call's arguments or an operand leaves the rest of the stacks, which
        // GNU-R discards. So the value stack has at least the entries of the enclosing for loops.
        var retVal = pop();
        if (!isDead) {
          var forLoops = loopStack.stream().filter(l -> l.type == LoopType.FOR).count();
          require(
              stack.size() >= 2 * forLoops,
              () -> "stack at return lacks its for loops' entries: " + stack);
        }

        if (returnSetsVisible(retVal)) {
          insert(intrinsic("setVisible"));
        }
        if (!cfg.isPromise()) {
          insert(new PopEnv());
        }
        insert(_ -> new Jump(new Return(), List.of(retVal)));
      }
      case BcInstr.Goto(var label) -> {
        var bb = bbAt(label);
        insert(_ -> goto_(bb));
      }
      case BrIfNot(var _, var label) -> {
        var bb = bbAt(label);
        var cond = pop();
        var condCasted =
            insertAndReturn(
                "_cond",
                builtin(
                    "as.logical",
                    new Signature(
                        ImmutableList.of(Type.ANY_VALUE_SEXP, Type.MISSING),
                        Type.BOOLEAN,
                        Effects.NONE),
                    cond,
                    new Constant(SEXPs.MISSING_ARG)));
        recordFeedbackRegister(condCasted);
        insert(next -> branch(condCasted, next, bb));
      }
      case Pop() -> pop();
      case BcInstr.Dup() -> {
        var value = pop();
        push(value);
        push(value);
      }
      case PrintValue() -> pushInsertThenCp(builtin("print", pop()));
      case StartLoopCntxt(var isForLoop, var end) -> {
        // REACH: Complicated loop contexts.
        // Currently, we only handle simple cases like PIR, where `next` and `break` aren't in
        // promises. To do this (handle the non-promise cases and fail on the promise ones), we
        // maintain a stack of loops (markers, `cond` and `end` blocks) within each `CFGCompiler`.
        // In the simple non-promise cases, we encounter `break` or `next` while the loop stack has
        // an element, which is the innermost loop that we want to break or continue. In a promise,
        // if there is no inner loop, the loop stack is empty, so we know to fail and can report the
        // failure accurately.

        // We already handle `for` loops in `StartFor` (due to the very specific bytecode pattern of
        // for loops), but need to handle `while` and `repeat` since they don't have specific
        // bytecode instructions.
        if (isForLoop) {
          // Specifically, we step over this instruction if we encounter `StartFor`, so it's never
          // compiled directly unless the bytecode is malformed.
          throw fail("StartLoopCntxt: expected to be preceded by StartFor");
        }

        // This takes advantage of the invariant that the loop body is right after
        // `StartLoopCntxt`, so a label should exist here.
        var bodyBb = bbAfterCurrent();
        var endBb = bbAt(end);

        if (!isDead) {
          ensurePhiInputsForStack(endBb);
        }

        pushWhileOrRepeatLoop(bodyBb, endBb);
      }
      case EndLoopCntxt(var isForLoop) -> {
        // We already handle `for` loops in `EndFor` (similar to `StartLoopCntxt`).
        // We don't auto-skip over them though because we don't need to.
        if (!isForLoop) {
          compileEndLoop(LoopType.WHILE_OR_REPEAT);
        }
      }
      case StartFor(var _, var elemName, var step) -> {
        // This takes advantage of invariants expected between `StartFor/StepFor/EndFor` and just
        // compiles the entire for loop logic (everything other than the loop forBody). We then do a
        // weak sanity check that the bytecode upholds these invariants by including `StepFor` in
        // the step branch and `EndFor` in the end branch, although it may break the invariants
        // other ways and simply not be noticed.
        var loopCntxt = bc.code().get(bcPos + 1) instanceof StartLoopCntxt l ? l : null;

        BB forBodyBb;
        BB stepBb;
        BB endBb;
        if (loopCntxt == null) {
          forBodyBb = bbAfterCurrent();
          stepBb = bbAt(step);
          endBb = cfg.addBB();
        } else {
          var stepGoto = bc.code().get(bcPos + 2) instanceof BcInstr.Goto g ? g : null;
          if (stepGoto == null) {
            throw fail(
                "StartFor followed by StartLoopCntxt, expected the StartLoopCntxt to be followed by Goto");
          }
          if (!bbByLabel.containsKey(bcPos + 3)) {
            throw fail(
                "StartFor followed by StartLoopCntxt followed by Goto, expected a label to be immediately after the Goto");
          }
          forBodyBb = bbByLabel.get(bcPos + 3);
          stepBb = bbAt(stepGoto.dest());
          endBb = bbAt(loopCntxt.end());
        }

        // For loop init
        var seq = insertAndReturn("_seq", intrinsic("toForSeq", pop()));
        var length =
            insertAndReturn(
                "_len",
                builtin(
                    "length",
                    new Signature(
                        ImmutableList.of(Type.ANY_VALUE_SEXP), Type.BOXED_INTEGER, Effects.NONE),
                    seq));
        // The initial index is the constant 0; it flows directly into the step block's phi.
        Argument index = new Constant(SEXPs.integer(0));
        // Must be pushed for deopt in body
        push(length);
        push(index);
        setJump(goto_(stepBb));

        // For loop step
        moveTo(stepBb);
        // Increment the index
        index = pop();
        length = top();
        var index1 =
            insertAndReturn(
                "_idx",
                intrinsic(
                    "forIndex",
                    new Signature(
                        ImmutableList.of(Type.BOXED_INTEGER), Type.BOXED_INTEGER, Effects.NONE),
                    index));
        push(index1);
        // Compare the index to the length
        var cond =
            insertAndReturn(
                "_cond",
                builtin(
                    "<",
                    new Signature(
                        ImmutableList.of(Type.BOXED_INTEGER, Type.BOXED_INTEGER),
                        Type.BOXED_LOGICAL,
                        Effects.NONE),
                    length,
                    index1));
        // The index is `NA` after `INT_MAX` trips, and then the loop ends, as GNU-R's.
        var cond1 =
            insertAndReturn(
                "_cond1",
                intrinsic(
                    "naToTrue",
                    new Signature(ImmutableList.of(Type.BOXED_LOGICAL), Type.BOOLEAN, Effects.NONE),
                    cond));
        // Jump to `end` if it's greater (remember, GNU-R indexing is one-based)
        setJump(branch(cond1, endBb, forBodyBb));

        // For loop body
        moveTo(forBodyBb);
        // Extract element at index
        var elem =
            insertAndReturn(
                getStr(elemName),
                builtin(
                    "[[",
                    new Signature(
                        ImmutableList.of(
                            Type.ANY_VALUE_SEXP, Type.BOXED_INTEGER, Type.MISSING, Type.MISSING),
                        Type.ANY_VALUE_SEXP,
                        Effects.REFLECT),
                    seq,
                    index1,
                    new Constant(SEXPs.MISSING_ARG),
                    new Constant(SEXPs.MISSING_ARG)));
        // Store in the element variable
        insert(new Store(StoreType.LOCAL_VAR, getVar(elemName)), elem);
        // Now we compile the rest of the body...
        // When we encounter `StepFor`, we know that the body is over. Note that we may no longer be
        // in `forBodyBb`: that is just the first BB in the for body, there may be more.
        pushForLoop(forBodyBb, stepBb, endBb);

        if (loopCntxt != null) {
          // We already handled the next 2 instructions.
          // The `StartLoopCntxt` could be made into a no-op, but the `Goto` would break this setup
          // because we've already added the goto to `stepBb` and moved to `forBodyBb`.
          bcPos += 2;
        }
      }
      case DoLoopNext() -> {
        // The bytecode compilers don't actually generate these instructions, are they deprecated?
        // Regardless, we can still support them.
        if (cfg.isPromise() && !inLocalLoop()) {
          throw failUnsupported("'next' or 'break' in promise (complex loop context)");
        }
        var stepBb = topLoop().next;
        insert(_ -> goto_(stepBb));
      }
      case DoLoopBreak() -> {
        // The bytecode compilers don't actually generate these instructions, are they deprecated?
        // Regardless, we can still support them.
        if (cfg.isPromise() && !inLocalLoop()) {
          throw failUnsupported("'next' or 'break' in promise (complex loop context)");
        }
        var endBb = topLoop().end;
        insert(_ -> goto_(endBb));
      }
      case StepFor(var body) -> {
        // This is the instruction immediately after the end of the for loop body (excluding `next`
        // and `break`).

        // First do a sanity check
        var loop = topLoop();
        if (loop.type != LoopType.FOR) {
          throw fail("StepFor: expected a for loop");
        }
        var forBodyBb = bbAt(body);
        var stepBb = loop.next;
        var endBb = loop.end;
        if (forBodyBb != loop.forBody) {
          throw fail(
              "StepFor: expected forBody BB "
                  + Objects.requireNonNull(loop.forBody).label()
                  + " but got "
                  + forBodyBb.label());
        }
        if (cursor.bb() != stepBb || cursor.instructionIndex() != -1) {
          throw fail("StepFor: expected to be at start of step BB " + stepBb.label());
        }

        // We must explicitly move to `endBb` because there may not be a label corresponding to it,
        // and we don't want to compile anything else in `stepBb`.
        moveTo(endBb);
      }
      case EndFor() -> {
        compileEndLoop(LoopType.FOR);
        // Pop index and length and push `NULL` (loop's "output")
        pop();
        pop();
        push(new Constant(SEXPs.NULL));
      }
      case Invisible() -> insert(intrinsic("setInvisible"));
      case LdConst(var constant) -> push(new Constant(get(constant)));
      case LdNull() -> push(new Constant(SEXPs.NULL));
      case LdTrue() -> push(new Constant(SEXPs.TRUE));
      case LdFalse() -> push(new Constant(SEXPs.FALSE));
      case GetVar(var name) -> {
        var preStack = ImmutableList.copyOf(stack);
        pushInsert(getStr(name), new Load(LoadType.LOCAL_VAR, getVar(name)));
        tryAddCheckpoint(false, preStack);

        // GNU-R's `getvar` rejects a binding that *is* the missing argument, then forces a promise
        // binding and never checks the forced value (a promise may evaluate to the empty symbol).
        insert(intrinsic("checkMissing", top()));
        insertVisibleBeforeTail();
        pushInsert(getStr(name), new Force(true), pop());
        // The JIT records the type of the value `GETVAR` leaves on the stack, i.e. the forced one.
        recordFeedbackRegister(top());
        recordParameterRead(getVar(name));
        tryAddCheckpoint(true, stack);
      }
      case DdVal(var name) -> {
        var preStack = ImmutableList.copyOf(stack);
        var ddIndex = NamedVariable.ddNum(get(name).ddNum());
        pushInsert(getStr(name), new Load(LoadType.LOCAL_VAR, ddIndex));
        tryAddCheckpoint(false, preStack);

        insert(intrinsic("checkMissing", top()));
        insertVisibleBeforeTail();
        pushInsert(getStr(name), new Force(true), pop());
        tryAddCheckpoint(true, stack);
      }
      case SetVar(var name) -> insert(new Store(StoreType.LOCAL_VAR, getVar(name)), top());
      case GetFun(var name) -> {
        var fun = insertAndReturn(getStr(name), new Load(LoadType.LOCAL_FUN, getVar(name)));
        recordFeedbackRegister(fun);
        pushCall(fun);
        tryAddCheckpoint(true, stack);
      }
      case GetGlobFun(var name) -> {
        var fun = insertAndReturn(getStr(name), new Load(LoadType.GLOBAL_FUN, getVar(name)));
        pushCall(fun);
        tryAddCheckpoint(true, stack);
      }
      case GetBuiltin(var name) -> pushCall(new Builtin(get(name).name()));
      case GetIntlBuiltin(var name) -> {
        // `Fir2CCompiler` calls these builtins via their base closures, which aren't the
        // `.Internal`: `stop` and `warning` have the closures' parameters in `builtins.fir`.
        var builtin = new Builtin(get(name).name());
        var function = builtin.function();
        var arity = Objects.requireNonNull(GNURSession.readFunTab().get(builtin.name())).arity();
        if (function.userProperties().readsContext()
            || (arity != -1 && arity != function.parameterNames().size())) {
          throw failUnsupported(".Internal(" + builtin.name() + "(...)) runs the base closure");
        }
        pushCall(builtin);
      }
      case CheckFun() -> {
        var fun = pop();
        insert(checkFun(fun));
        var funName = fun.variable() == null ? Register.DEFAULT_NAME : fun.variable().name();
        var castedFun = insertAndReturn(funName, new Cast(Type.CLOSURE), fun);
        pushCall(castedFun);
      }
      case MakeProm(var code) -> {
        var prom = compilePromise(this.get(code));
        pushCallArg(prom);
      }
      case DoMissing() -> pushMissingCallArg();
      case SetTag(var tag) -> {
        if (tag != null) {
          setNameOfLastCallArg(
              get(tag)
                  .reifyString()
                  .orElseThrow(() -> fail("SetTag: tag must be a regular symbol or string")));
        }
      }
      case DoDots() -> {
        pushCallArg(insertAndReturn("_ddd", new Load(LoadType.LOCAL_VAR, NamedVariable.DOTS)));
        // This is specially interpreted by FIŘ:
        // it determines that the call's arguments can't be statically matched.
        // That only happens when `...` is a literal argument,
        // and technically we could express this in our type system by separating the types
        // "any - dots" and "any", where every value except literal `...` is the former,
        // but that's much more work than this hack.
        setNameOfLastCallArg("...");
      }
      case PushArg() -> pushCallArg(pop());
      case PushConstArg(var constant) -> {
        if (get(constant) instanceof SymSXP || get(constant) instanceof LangSXP) {
          throw fail("what? " + get(constant));
        }
        pushCallArg(new Constant(get(constant)));
      }
      case PushNullArg() -> pushCallArg(new Constant(SEXPs.NULL));
      case PushTrueArg() -> pushCallArg(new Constant(SEXPs.TRUE));
      case PushFalseArg() -> pushCallArg(new Constant(SEXPs.FALSE));
      case BcInstr.Call(var _) -> {
        compileCall();
        // The JIT records the type of the value `CALL` leaves on the stack, i.e. the call's result
        // (`CALLBUILTIN` isn't recorded).
        recordFeedbackRegister(top());
      }
      case CallBuiltin(var _) -> compileCall();
      case CallSpecial(var astId) -> {
        var ast = get(astId);
        if (!(ast.fun() instanceof RegSymSXP builtinSymbol)) {
          throw fail("CallSpecial: expected a symbol (builtin id) function");
        }
        var builtinName = builtinSymbol.name();
        // Note that some of these are constant symbols and language objects, they should be treated
        // like `eval`. GNU-R just passes `CDR(call)`, with its tags, to the builtin (`rep` reads
        // `each`).
        var argNames =
            ast.args().names().stream()
                .map(OptionalNamedVariable::ofString)
                .collect(ImmutableList.toImmutableList());
        var args =
            ast.args().stream()
                .map(arg -> new Constant(arg.value()))
                .collect(ImmutableList.<Argument>toImmutableList());
        // REACH: Like `compileCall`, we must insert a dynamic call, because we don't have the
        // formal parameters of all specials, and some arguments may be `...`.
        var loadFun =
            insertAndReturn(builtinName, new Load(LoadType.BASE_FUN, Variable.named(builtinName)));
        insertVisibleBeforeTail();
        pushInsertThenCp(
            new Built(
                new org.prlprg.fir.ir.expression.Call(new DynamicCallee(argNames)),
                prependArg(loadFun, args)));
      }
      case MakeClosure(var arg) -> {
        var fb = get(arg);
        var forms = (ListSXP) fb.get(0);
        var body = fb.get(1);
        var ast = fb.size() > 2 ? fb.get(2) : null;
        var cloSxp =
            SEXPs.closure(
                forms, body, SEXPs.EMPTY_ENV, ast == null ? null : Attributes.srcref(ast));

        // This causes snapshots to fail if we change how SEXPs are printed.
        // We just need to update them because the generated names are different.
        // `String#hashCode` is stable, so it shouldn't fail otherwise.
        var cloHash = Printer.toString(cloSxp, SEXPPrintOptions.FULL).hashCode();
        var generatedName = "%s_%x".formatted(inferDescriptiveName(""), cloHash);

        var code =
            BC2FirClosureCompiler.compileInner(
                r, module(), generatedName, cloSxp, bytecodes, unknownCallees);

        pushInsert(new Closure(false, code));
      }
      case UMinus(var _) -> pushInsertThenCp(builtin("-", pop(), new Constant(SEXPs.MISSING_ARG)));
      case UPlus(var _) -> pushInsertThenCp(builtin("+", pop(), new Constant(SEXPs.MISSING_ARG)));
      case Sqrt(var _) -> pushInsertThenCp(mkUnop("sqrt"));
      case Add(var _) -> pushInsertThenCp(mkBinop("+"));
      case Sub(var _) -> pushInsertThenCp(mkBinop("-"));
      case Mul(var _) -> pushInsertThenCp(mkBinop("*"));
      case Div(var _) -> pushInsertThenCp(mkBinop("/"));
      case Expt(var _) -> pushInsertThenCp(mkBinop("^"));
      case Exp(var _) -> pushInsertThenCp(mkUnop("exp"));
      case Eq(var _) -> pushInsertThenCp(mkBinop("=="));
      case Ne(var _) -> pushInsertThenCp(mkBinop("!="));
      case Lt(var _) -> pushInsertThenCp(mkBinop("<"));
      case Le(var _) -> pushInsertThenCp(mkBinop("<="));
      case Ge(var _) -> pushInsertThenCp(mkBinop(">="));
      case Gt(var _) -> pushInsertThenCp(mkBinop(">"));
      // Bytecode `AND`/`OR` are the vector operators; `AND1ST`/`OR1ST` etc. are the scalar ones.
      case And(var _) -> pushInsertThenCp(mkBinop("&"));
      case Or(var _) -> pushInsertThenCp(mkBinop("|"));
      case Not(var _) -> pushInsertThenCp(mkUnop("!"));
      case DotsErr() -> insert(stop("'...' used in an incorrect context"));
      case StartAssign(var name) -> {
        var lhs = insertAndReturn("_lhs", new Load(LoadType.LOCAL_VAR, getVar(name)));
        var rhs = top();
        pushComplexAssign(false, get(name), lhs, rhs);
      }
      case EndAssign(var name) -> {
        var lhs = popComplexAssign(false, get(name));
        insert(new Store(StoreType.LOCAL_VAR, getVar(name)), lhs);
      }
      case Dollar(var _, var member) -> {
        var memberArg = new Constant(get(member));
        var target = pop();
        pushInsertThenCp(builtin("$", target, memberArg));
      }
      case DollarGets(var _, var member) -> {
        var rhs = pop();
        var memberArg = new Constant(get(member));
        var target = pop();
        pushInsertThenCp(builtin("$<-", target, memberArg, rhs));
      }
      case IsNull() -> pushInsertCond(builtin("is.null", pop()));
      case IsLogical() -> pushInsertCond(builtin("is.logical", pop()));
      case IsInteger() -> pushInsertCond(builtin("is.integer", pop()));
      case IsDouble() -> pushInsertCond(builtin("is.double", pop()));
      case IsComplex() -> pushInsertCond(builtin("is.complex", pop()));
      case IsCharacter() -> pushInsertCond(builtin("is.character", pop()));
      case IsSymbol() -> pushInsertCond(builtin("is.symbol", pop()));
      case IsObject() -> pushInsertCond(builtin("is.object", pop()));
      case IsNumeric() -> pushInsertCond(builtin("is.numeric", pop()));
      case And1st(var _, var shortCircuit) -> {
        var shortCircuitBb = bbAt(shortCircuit);
        pushInsertCond(logicalOperand("'x'", "&&"));
        var cond =
            insertAndReturn(
                "_cond",
                intrinsic(
                    "naToTrue",
                    new Signature(ImmutableList.of(Type.BOXED_LOGICAL), Type.BOOLEAN, Effects.NONE),
                    top()));
        insert(next -> branch(cond, next, shortCircuitBb));
      }
      case And2nd(var _) -> {
        pushInsertCond(logicalOperand("'y'", "&&"));
        pushInsertCond(mkBinop("&&"));
        insert(this::goto_);
      }
      case Or1st(var _, var shortCircuit) -> {
        var shortCircuitBb = bbAt(shortCircuit);
        pushInsertCond(logicalOperand("'x'", "||"));
        var cond =
            insertAndReturn(
                "_cond",
                intrinsic(
                    "naToFalse",
                    new Signature(ImmutableList.of(Type.BOXED_LOGICAL), Type.BOOLEAN, Effects.NONE),
                    top()));
        insert(next -> branch(cond, shortCircuitBb, next));
      }
      case Or2nd(var _) -> {
        pushInsertCond(logicalOperand("'y'", "||"));
        pushInsertCond(mkBinop("||"));
        insert(this::goto_);
      }
      case GetVarMissOk(var name) -> {
        var preStack = ImmutableList.copyOf(stack);
        pushInsert(getStr(name), new Load(LoadType.LOCAL_VAR, getVar(name)));
        tryAddCheckpoint(false, preStack);

        insertVisibleBeforeTail();
        pushInsertThenCp(getStr(name), new Force(true), pop());
      }
      case DdValMissOk(var name) -> {
        var preStack = ImmutableList.copyOf(stack);
        var ddIndex = get(name).ddNum();
        pushInsert(getStr(name), new Load(LoadType.LOCAL_VAR, NamedVariable.ddNum(ddIndex)));
        tryAddCheckpoint(false, preStack);

        insertVisibleBeforeTail();
        pushInsertThenCp(getStr(name), new Force(true), pop());
      }
      case Visible() -> insert(intrinsic("setVisible"));
      case SetVar2(var name) -> insert(new Store(StoreType.SUPER_VAR, getVar(name)), top());
      case StartAssign2(var name) -> {
        // GNU-R has "cells" and stores the assign on the main stack.
        // But we don't have cells, and since we're compiling, we can store the assignment on its
        // own stack.
        var lhs = insertAndReturn("_lhs", new Load(LoadType.SUPER_VAR, getVar(name)));
        var rhs = top();
        pushComplexAssign(true, get(name), lhs, rhs);
      }
      case EndAssign2(var name) -> {
        var lhs = popComplexAssign(true, get(name));
        insert(new Store(StoreType.SUPER_VAR, getVar(name)), lhs);
      }
      case SetterCall(var _, var _) -> {
        // GNU-R has to wrap these call args in evaluated promises depending on the call type,
        // but presumably this is something we abstract. This is also what `valueExpr` is for,
        // which is why it's unused.
        var rhs = pop();
        var lhs = pop();
        replaceFirstCallArg(lhs);
        pushCallArg(rhs);
        setNameOfLastCallArg("value");
        compileCall();
      }
      case GetterCall(var _) -> {
        // GNU-R has to wrap this call arg in an evaluated promise depending on the call type,
        // but presumably this is something we abstract.
        replaceFirstCallArg(peek(1));
        compileCall();
      }
      case SpecialSwap() -> {
        var value = pop();
        var value2 = pop();
        push(value);
        push(value2);
      }
      case Dup2nd() -> {
        var value = pop();
        var value2 = top();
        push(value);
        push(value2);
      }
      case Switch(var _, var namesIdx, var chrLabelsIdx, var numLabelsIdx) -> {
        var names = namesIdx == null ? null : get(namesIdx);
        var chrLabels = chrLabelsIdx == null ? null : get(chrLabelsIdx);
        var numLabels = numLabelsIdx == null ? null : get(numLabelsIdx);

        var value = pop();

        var isVector =
            insertAndReturn(
                "_cond", builtin("is.vector", value, new Constant(SEXPs.string("any"))));
        var isVector1 =
            insertAndReturn(
                "_cond1",
                intrinsic(
                    "naToFalse",
                    new Signature(ImmutableList.of(Type.BOXED_LOGICAL), Type.BOOLEAN, Effects.NONE),
                    isVector));
        var isVectorBb = cfg.addBB();
        var isNotVectorBb = cfg.addBB();
        setJump(branch(isVector1, isVectorBb, isNotVectorBb));

        moveTo(isNotVectorBb);
        insert(stop("EXPR must be a length 1 vector"));
        setJump(new Jump(new Unreachable()));

        moveTo(isVectorBb);
        var isFactor =
            insertAndReturn(
                "_cond",
                builtin(
                    "inherits",
                    new Signature(
                        ImmutableList.of(Type.ANY_VALUE_SEXP, Type.STRING, Type.BOOLEAN),
                        Type.BOOLEAN,
                        Effects.NONE),
                    value,
                    new Constant(new Value.Str("factor")),
                    new Constant(new Value.Bool(false))));
        var isFactorBb = cfg.addBB();
        var afterFactorBb = cfg.addBB();
        setJump(branch(isFactor, isFactorBb, afterFactorBb));

        moveTo(isFactorBb);
        insert(
            warning(
                "EXPR is a \"factor\", treated as integer.\n Consider using 'switch(as.character( * ), ...)' instead."));
        setJump(goto_(afterFactorBb));

        moveTo(afterFactorBb);
        var isString =
            insertAndReturn(
                "_cond",
                builtin(
                    "is.character",
                    new Signature(
                        ImmutableList.of(Type.ANY_VALUE_SEXP), Type.BOOLEAN, Effects.NONE),
                    value));
        var stringBb = cfg.addBB();
        var asIntegerBb = cfg.addBB();
        setJump(branch(isString, stringBb, asIntegerBb));

        moveTo(stringBb);
        if (names == null) {
          if (numLabels == null) {
            insert(stop("bad numeric 'switch' offsets"));
            setJump(new Jump(new Unreachable()));
          } else if (numLabels.isScalar()) {
            insert(warning("'switch' with no alternatives"));
            setJump(goto_(new BcLabel(numLabels.get(0))));
          } else {
            insert(stop("numeric EXPR required for 'switch' without named alternatives"));
            setJump(new Jump(new Unreachable()));
          }
        } else {
          if (chrLabels == null) {
            insert(stop("bad character 'switch' offsets"));
            setJump(new Jump(new Unreachable()));
          } else if (names.size() != chrLabels.size()) {
            insert(stop("bad 'switch' names"));
            setJump(new Jump(new Unreachable()));
          } else {
            for (var i = 0; i < chrLabels.size() - 1; i++) {
              var name = names.get(i);
              var ifMatch = bbAt(new BcLabel(chrLabels.get(i)));
              var asString = insertAndReturn("_idx", new Cast(Type.BOXED_STRING), value);
              var asString1 =
                  insertAndReturn(
                      "_idx1",
                      intrinsic(
                          "unbox",
                          new Signature(
                              ImmutableList.of(Type.BOXED_STRING), Type.STRING, Effects.NONE),
                          asString));
              var cond =
                  insertAndReturn(
                      "_cond",
                      builtin(
                          "==",
                          new Signature(
                              ImmutableList.of(Type.STRING, Type.STRING),
                              Type.BOOLEAN,
                              Effects.NONE),
                          asString1,
                          new Constant(new Value.Str(name))));
              insert(next -> branch(cond, ifMatch, next));
            }
            // `switch` just goes to the last label regardless of whether it matches.
            var lastBb = bbAt(new BcLabel(chrLabels.last()));
            setJump(goto_(lastBb));
          }
        }

        moveTo(asIntegerBb);
        if (numLabels == null) {
          insert(stop("bad numeric 'switch' offsets"));
          setJump(new Jump(new Unreachable()));
        } else if (numLabels.isScalar()) {
          insert(warning("'switch' with no alternatives"));
          setJump(goto_(new BcLabel(numLabels.get(0))));
        } else {
          var asInteger =
              insertAndReturn(
                  "_idx",
                  builtin(
                      "as.integer",
                      new Signature(
                          ImmutableList.of(Type.ANY_VALUE_SEXP, Type.MISSING),
                          Type.INTEGER,
                          Effects.NONE),
                      value,
                      new Constant(SEXPs.MISSING_ARG)));
          for (var i = 0; i < numLabels.size() - 1; i++) {
            var ifMatch = bbAt(new BcLabel(numLabels.get(i)));
            var cond =
                insertAndReturn(
                    "_cond",
                    builtin(
                        "==",
                        new Signature(
                            ImmutableList.of(Type.INTEGER, Type.INTEGER),
                            Type.BOOLEAN,
                            Effects.NONE),
                        asInteger,
                        new Constant(new Value.Int(i + 1))));
            insert(next -> branch(cond, ifMatch, next));
          }
          // `switch` just goes to the last label regardless of whether it matches.
          var lastBb = bbAt(new BcLabel(numLabels.last()));
          setJump(goto_(lastBb));
        }

        // We called `setJump`, so we can't encounter any bytecode before a label.
        // In practice, there has always a label after this instruction,
        // but take note in case we get bytecode where this doesn't hold.
      }
      // GNU-R's group dispatch needs the argument count to match the source call `log(x)`.
      case Log(var _) -> pushInsertThenCp(builtin("log", pop(), new Constant(SEXPs.MISSING_ARG)));
      case LogBase(var _) -> pushInsertThenCp(mkBinop("log"));
      case Math1(var _, var funId) -> pushInsertThenCp(mkUnop(MATH1_FUNS.get(funId)));
      case DotCall(var _, var numArgs) -> {
        if (stack.size() < numArgs + 1) {
          throw fail("stack underflow");
        }
        var funAndArgs = stack.subList(stack.size() - numArgs - 1, stack.size());
        var fun = funAndArgs.getFirst();
        var argValues = ImmutableList.copyOf(funAndArgs.subList(1, funAndArgs.size()));
        funAndArgs.clear();

        // Insert dots list for arguments (the `.Call` arguments are unnamed).
        var dots =
            insertAndReturn(
                "_vargs",
                new Built(
                    new MkVector(
                        new Kind.Dots(), java.util.Collections.nCopies(argValues.size(), null)),
                    argValues));

        pushInsertThenCp(builtin(".Call", fun, dots, new Constant(SEXPs.MISSING_ARG)));
      }
      case Colon(var _) -> pushInsertThenCp(mkBinop(":"));
      case SeqAlong(var _) -> pushInsertThenCp(builtin("seq_along", pop()));
      case SeqLen(var _) -> pushInsertThenCp(builtin("seq_len", pop()));
      case BaseGuard(var exprIdx, var _) -> {
        // The guard is an assumption: if the function isn't the base one, deoptimize to the
        // `BASEGUARD`, which then evaluates the call. The two loads are safe to do again.
        var fun = Variable.named(((RegSymSXP) get(exprIdx).fun()).name());
        var sym = insertAndReturn("_sym", new Load(LoadType.LOCAL_FUN, fun));
        var base = insertAndReturn("_base", new Load(LoadType.BASE_FUN, fun));
        var guard =
            insertAndReturn(
                "_guard",
                builtin(
                    "==",
                    new Signature(
                        ImmutableList.of(Type.CLOSURE, Type.CLOSURE), Type.BOOLEAN, Effects.NONE),
                    sym,
                    base));
        tryAddCheckpoint(false, stack);
        insert(new Assume(new AssumeConstant(new Value.Bool(true))), guard);
      }
      // Inlined subscripts. GNU-R dispatches on an object vector in the start instruction (and then
      // jumps to its label), otherwise the next instruction runs the default subscript on the
      // evaluated arguments. The builtin's baseline does both, so the start instruction is a no-op
      // and the label is only reached by falling through.
      case BcInstr.StartSubsetN _,
          BcInstr.StartSubset2N _,
          BcInstr.StartSubassignN _,
          BcInstr.StartSubassign2N _ -> {}
      case BcInstr.VecSubset _ -> compileSubset("[", 1);
      case BcInstr.MatSubset _ -> compileSubset("[", 2);
      case BcInstr.SubsetN(var _, var n) -> compileSubset("[", n);
      case BcInstr.VecSubset2 _ -> compileSubset("[[", 1);
      case BcInstr.MatSubset2 _ -> compileSubset("[[", 2);
      case BcInstr.Subset2N(var _, var n) -> compileSubset("[[", n);
      case BcInstr.VecSubassign _ -> compileSubassign("[<-", 1);
      case BcInstr.MatSubassign _ -> compileSubassign("[<-", 2);
      case BcInstr.SubassignN(var _, var n) -> compileSubassign("[<-", n);
      case BcInstr.VecSubassign2 _ -> compileSubassign("[[<-", 1);
      case BcInstr.MatSubassign2 _ -> compileSubassign("[[<-", 2);
      case BcInstr.Subassign2N(var _, var n) -> compileSubassign("[[<-", n);
      // The default-dispatch forms build the call's arguments with `PUSHARG`s etc., like a builtin
      // call. The vector (and the value) stay on the stack until the call, like in GNU-R.
      case BcInstr.StartSubset(var ast, var _) -> startDfltSubscript("[", ast, top());
      case BcInstr.StartSubset2(var ast, var _) -> startDfltSubscript("[[", ast, top());
      case BcInstr.StartSubassign(var ast, var _) ->
          startDfltSubscript("[<-", ast, stack.get(stack.size() - 2));
      case BcInstr.StartSubassign2(var ast, var _) ->
          startDfltSubscript("[[<-", ast, stack.get(stack.size() - 2));
      case BcInstr.DfltSubset(), BcInstr.DfltSubset2() -> {
        var call = popCall();
        pop();
        compileCall(call);
      }
      case BcInstr.DfltSubassign(), BcInstr.DfltSubassign2() -> {
        var rhs = pop();
        pop();
        pushCallArg(rhs);
        setNameOfLastCallArg("value");
        compileCall();
      }
      case IncLnk(), DecLnk(), DeclnkN(var _), IncLnkStk(), DecLnkStk() -> {}
      default -> throw failUnsupported(instr.getClass().getSimpleName());
    }
  }

  /// Compile `VECSUBSET`, `MATSUBSET`, or `SUBSET_N` (or their `[[` versions): pop `n` indices and
  /// the vector, and push the subscript's result.
  private void compileSubset(String builtinName, int n) {
    var indices = popN(n);
    var vector = pop();
    pushCall(new Builtin(builtinName));
    pushCallArg(vector);
    indices.forEach(this::pushCallArg);
    compileCall();
  }

  /// Compile `VECSUBASSIGN`, `MATSUBASSIGN`, or `SUBASSIGN_N` (or their `[[<-` versions): pop `n`
  /// indices, the value, and the vector, and push the assigned vector.
  private void compileSubassign(String builtinName, int n) {
    var indices = popN(n);
    var rhs = pop();
    var vector = pop();
    pushCall(new Builtin(builtinName));
    pushCallArg(vector);
    indices.forEach(this::pushCallArg);
    pushCallArg(rhs);
    setNameOfLastCallArg("value");
    compileCall();
  }

  /// Compile `STARTSUBSET`, `STARTSUBASSIGN`, or their `[[` versions: begin a call of the builtin
  /// whose first argument is `vector`, with the tag of the source's first argument.
  private void startDfltSubscript(String builtinName, Idx<LangSXP> ast, Argument vector) {
    var source = get(ast);
    pushCall(new Builtin(builtinName));
    topCall().source = source;
    pushCallArg(vector);
    var tag = source.args().names().getFirst();
    if (!tag.isEmpty()) {
      setNameOfLastCallArg(tag);
    }
  }

  /// Pop the top `n` values, in the order they were pushed.
  private List<Argument> popN(int n) {
    var values = List.copyOf(stack.subList(stack.size() - n, stack.size()));
    for (var i = 0; i < n; i++) {
      pop();
    }
    return values;
  }

  private Built mkUnop(String builtinName) {
    return builtin(builtinName, pop());
  }

  private Built mkBinop(String builtinName) {
    var rhs = pop();
    var lhs = pop();
    return builtin(builtinName, lhs, rhs);
  }

  private Argument compilePromise(SEXP codeSexp) {
    Bc bc;
    // The source expression: a promise bytecode's first constant (see `BCCompiler`), or the AST.
    SEXP expr;
    if (codeSexp instanceof BCodeSXP bcSxp) {
      bc = bcSxp.bc();
      expr = bc.consts().getFirst();
    } else {
      expr = codeSexp;
      if (r == null) {
        throw failUnsupported("No RSession, and promise has non-bytecode body: " + codeSexp);
      }

      var astThunk = SEXPs.closure(SEXPs.list(), codeSexp, r.globalEnv());
      bc =
          new BCCompiler(astThunk, r)
              .compile()
              .orElseThrow(() -> failUnsupported("promise has uncompilable AST body: " + codeSexp));
    }

    var cfg = new CFG(scope());
    new BC2FirCFGCompiler(r, new CFGCursor(cfg), bc, bytecodes, null, unknownCallees).compileBc();

    return insertAndReturn(
        "_p", new Promise(Type.ANY_VALUE_SEXP, Effects.REFLECT, cfg, false, expr, false));
  }

  /// End the previously-compiled for loop instruction (the latest
  /// [#pushWhileOrRepeatLoop(BB, BB)] or [#pushForLoop(BB,BB,BB)]): pop its data, assert that
  /// the loop is of the correct type, and that the cursor is right after its end.
  private void compileEndLoop(LoopType type) {
    var loop = popLoop();
    if (loop.type != type) {
      throw fail("expected a " + type + " loop");
    }
    if (isDead) {
      return;
    }
    if ((cursor.bb() != loop.end
            // If there is a `break` instruction in a for loop, there will be a label at `EndFor`,
            // so `loop.end` will only consist of a `Goto` to the "real" end BB. This is allowed,
            // and this long inverted AND-chain checks if it's the case.
            && !(loop.end.statements().isEmpty()
                && loop.end.jump().expression() instanceof Goto(var loopEndTarget)
                && loopEndTarget.get() == cursor.bb()))
        || cursor.instructionIndex() != -1) {
      throw fail("compileEndLoop: expected to be at start of end BB " + loop.end.label());
    }
  }

  private void compileCall() {
    compileCall(popCall());
  }

  private void compileCall(Call call) {
    var names =
        call.args.stream()
            .map(arg -> arg.name == null ? "" : arg.name)
            .map(OptionalNamedVariable::ofString)
            .collect(ImmutableList.toImmutableList());
    var quote =
        call.fun instanceof Call.Fun.Builtin(var builtin)
            && builtin.function().userProperties().liteSpecial();
    var args =
        call.args.stream()
            .map(arg -> quote ? quoteLanguage(arg.node) : arg.node)
            .collect(ImmutableList.toImmutableList());
    Built callInstr =
        switch (call.fun) {
          case Call.Fun.Dynamic(var fun) ->
              new Built(
                  new org.prlprg.fir.ir.expression.Call(new DynamicCallee(names)),
                  prependArg(fun, args));
          case Call.Fun.Builtin(var builtin) -> {
            var builtinFun = builtin.function();
            var parameterNames = Lists.mapLazy(builtinFun.parameterNames(), NamedVariable::name);
            var argNames = Lists.mapLazy(names, OptionalNamedVariable::name);
            try {
              if (quote && !isPositional(builtin.name, argNames)) {
                throw new IllegalArgumentException("subscript arguments aren't positional");
              }
              var matches = ArgumentMatcher.matchArgumentNames(parameterNames, argNames);
              var arguments =
                  parameterNames.stream()
                      .map(
                          paramName -> {
                            if (paramName.equals("...")) {
                              var dotsValues =
                                  matches.dddIndices().stream()
                                      .map(args::get)
                                      .collect(ImmutableList.<Argument>toImmutableList());
                              var dotsNames =
                                  matches.dddIndices().stream()
                                      .map(i -> names.get(i).orNull())
                                      .collect(java.util.stream.Collectors.toList());
                              return insertAndReturn(
                                  "vargs",
                                  new Built(new MkVector(new Kind.Dots(), dotsNames), dotsValues));
                            }

                            var paramMatch = matches.arguments().get(paramName);
                            return paramMatch != null
                                ? args.get(paramMatch)
                                : new Constant(SEXPs.MISSING_ARG);
                          })
                      .collect(ImmutableList.<Argument>toImmutableList());

              yield new Built(
                  new org.prlprg.fir.ir.expression.Call(
                      new StaticFnCallee(builtinFun, true, builtinFun.baseline().signature())),
                  prependArg(Constant.ELIDED_CLOSURE, arguments));
            } catch (IllegalArgumentException | MatchException e) {
              // We can't statically match the arguments,
              // and FIR builtins require statically matched arguments,
              // so we fallback to a dynamic call.
              // In some cases, we may be able to optimize this away.
              //
              // Technically we could handle more builtins this way,
              // deferring the argument matching to the optimizer,
              // However, "internal" builtins aren't all in base,
              // so we must handle at least those via the above case.
              // If an "internal" builtin not in base takes a `...` or illegally-named argument,
              // this will cause a runtime error;
              // hopefully, in all cases an error would happen anyways.
              var loadFun =
                  insertAndReturn(
                      builtin.name, new Load(LoadType.BASE_FUN, Variable.named(builtin.name)));
              yield new Built(
                  new org.prlprg.fir.ir.expression.Call(new DynamicCallee(names)),
                  prependArg(loadFun, args));
            }
          }
        };
    // A dynamic callee sets `R_Visible`, unless it becomes a builtin with inline code.
    if (callInstr.expression() instanceof org.prlprg.fir.ir.expression.Call(DynamicCallee _)) {
      insertVisibleBeforeTail();
    }
    pushInsertThenCp(callInstr);
    if (call.source != null) {
      ((AssigneeOf) ((Read) top()).variable()).statement().setSource(call.source);
    }
  }

  /// Whether matching the arguments of a call of the subscript builtin `name` keeps their order.
  /// The primitive takes its arguments by position, except `drop` and `exact`, and the value is the
  /// last argument. `[<-` and `[[<-` match the subscripts after the first to their `...`, which
  /// follows `value` (`fir2c` passes `value` last again), so `value` must be the last argument and
  /// named, unless it's the third of three.
  private static boolean isPositional(String name, List<String> argNames) {
    if (name.endsWith("<-")) {
      var unnamed = argNames.subList(0, Math.max(argNames.size() - 1, 0));
      var last = argNames.isEmpty() ? "" : argNames.getLast();
      return unnamed.stream().allMatch(String::isEmpty)
          && (last.equals("value") || (last.isEmpty() && argNames.size() <= 3));
    }
    return argNames.stream().allMatch(n -> n.isEmpty() || n.equals("drop") || n.equals("exact"));
  }

  /// A lite special evaluates its arguments, so a constant whose evaluation isn't itself (a symbol
  /// or a call) is passed quoted. The other arguments are values: registers, and constants that
  /// evaluate to themselves.
  private static Argument quoteLanguage(Argument argument) {
    return argument instanceof Constant(Value.Sexp(var sexp))
            && (sexp instanceof RegSymSXP || sexp instanceof LangSXP)
        ? new Constant(SEXPs.lang(SEXPs.symbol("quote"), sexp))
        : argument;
  }

  /// Record that the feedback the copy-and-patch JIT records for the bytecode instruction being
  /// compiled describes `argument`'s register (see [FunctionBcOrigin]).
  ///
  /// Does nothing if we aren't recording bytecode origins.
  private void recordFeedbackRegister(Argument argument) {
    assert argument instanceof Read
        : "a recorded bytecode instruction must compile into a register, got: " + argument;
    if (origin == null) {
      return;
    }

    var read = (Read) argument;
    var register = read.variable();
    origin.recordFeedbackRegister(bcPos, register.name());
  }

  /// Record that the `GETVAR` being compiled pushes `variable`'s argument, if `variable` is a
  /// parameter and the bytecode never stores to it (see [FunctionBcOrigin#parameterReads()]).
  ///
  /// Does nothing if we aren't recording bytecode origins.
  private void recordParameterRead(NamedVariable variable) {
    var parameter = parameters.get(variable);
    if (origin == null || parameter == null || storedVariables().contains(variable)) {
      return;
    }
    origin.recordParameterRead(bcPos, parameter.name());
  }

  /// The local variables the bytecode stores to: by assignment, complex assignment, or as a `for`
  /// loop's element.
  private Set<NamedVariable> storedVariables() {
    if (storedVariables == null) {
      storedVariables =
          bc.code().stream()
              .<Idx<RegSymSXP>>mapMulti(
                  (instruction, out) -> {
                    switch (instruction) {
                      case SetVar(var name) -> out.accept(name);
                      case EndAssign(var name) -> out.accept(name);
                      case StartFor(_, var name, _) -> out.accept(name);
                      default -> {}
                    }
                  })
              .map(this::getVar)
              .collect(Collectors.toSet());
    }
    return storedVariables;
  }

  // endregion compile instructions

  // region checkpoints
  private void pushInsertThenCp(Built built) {
    pushInsert(built);
    tryAddCheckpoint(true, stack);
  }

  private void pushInsertThenCp(String name, Expression expression, Argument... args) {
    pushInsert(name, expression, args);
    tryAddCheckpoint(true, stack);
  }

  /// Add a checkpoint at the current FIŘ position, before or after the current bytecode
  /// position
  ///
  /// - If `afterBcInstr = false`, `stack` must be the stack before the bytecode was compiled,
  ///   and every FIŘ instruction emitted for the bytecode so far must be pure or safe to do
  ///   again.
  /// - If `afterBcInstr = true`, `stack` must be the current stack, and no more FIŘ
  ///   instructions can be emitted for this bytecode instruction.
  private void tryAddCheckpoint(boolean afterBcInstr, List<Argument> stack) {
    var deoptBcPos = afterBcInstr ? bcPos + 1 : bcPos;
    var deopt = cfg.addBB("D" + numDeopts++);
    deopt.setJump(new Jump(new Deopt(deoptBcPos), ImmutableList.copyOf(stack)));

    // Don't add phis because they're never necessary.
    // Don't use `insert` because it adds phis.
    var success = cfg.addBB();
    cursor
        .bb()
        .setJump(new Jump(new Checkpoint(new BBRef(success), new BBRef(deopt), 0), List.of()));
    cursor.moveToStart(success);
    bbsWithPhis.add(success);
  }

  // endregion checkpoints

  // region get BB for bytecode label or position
  /// Returns the basic block corresponding to the given label
  ///
  /// Specifically, this returns the block inserted by [#ensureBbAt(BcLabel)], which was created
  /// before we started "actually" compiling the bytecode instructions, and this is called while
  /// actually compiling the instructions.
  private BB bbAt(BcLabel label) {
    int pos = label.target();
    assert bbByLabel.containsKey(pos) : "no BB at position " + pos;
    return bbByLabel.get(pos);
  }

  /// Gets the basic block immediately after the current bytecode instruction.
  ///
  /// Specifically, returns the BB in `bbByLabel` mapped to the position immediately after,
  /// creating it if this mapping doesn't exist.
  private BB bbAfterCurrent() {
    return bbByLabel.computeIfAbsent(bcPos + 1, _ -> cfg.addBB());
  }

  // endregion get BB for bytecode label or position

  // region `moveTo` and phis
  /// Move the cursor to the basic block and replace all stack arguments with its phi parameters.
  ///
  /// A block that no live block jumps to is dead, and gets phis for the current stack if it has
  /// none.
  private void moveTo(BB bb) {
    isDead = !liveBbs.contains(bb);
    if (isDead) {
      deadBbs.add(bb);
      if (!bbsWithPhis.contains(bb)) {
        ensurePhiInputsForStack(bb);
      }
    }
    if (!bbsWithPhis.contains(bb)) {
      throw fail("moved to BB before adding phis: " + bb.label());
    }

    // Move cursor
    cursor.moveToStart(bb);

    // Replace stack with phis
    stack.clear();
    for (var phiParameter : bb.phiParameters()) {
      stack.add(new Read(phiParameter));
    }
  }

  /// A jump target to the given [BB] with all variables on the stack as arguments.
  private Target target(BB bb) {
    // A dead block's jump becomes `unreachable` (see `setJump`).
    if (!isDead) {
      ensurePhiInputsForStack(bb);
    }
    return new Target(bb, ImmutableList.copyOf(stack));
  }

  /// Ensure the given block has phis for each stack argument in the current block.
  ///
  /// If the block hasn't been given to [#ensurePhiInputsForStack(BB)] before, phis will be added
  /// (one for each stack argument), otherwise they will be checked (if there's a different
  /// number, a "broken invariant" exception is raised).
  private void ensurePhiInputsForStack(BB bb) {
    // Ensure the BB has phis for each stack value.
    if (bbsWithPhis.add(bb)) {
      for (var arg : stack) {
        var type = inferType.of(arg);
        assert type != null : "argument on stack is an undeclared register";

        var phiName = arg.variable() == null ? Register.DEFAULT_NAME : arg.variable().name();
        var phi = new BlockParameter(scope().freshName(phiName), type);
        bb.appendPhiParameter(phi);
      }
    } else {
      // Check number of phis equals number of arguments.
      var numParameters = bb.phiParameters().size();
      var numArguments = stack.size();
      if (numParameters != numArguments) {
        throw fail(
            "BB stack mismatch: "
                + bb.label()
                + " has "
                + numParameters
                + " phis but we have "
                + numArguments
                + " arguments");
      }

      // Union phi types
      for (var i = 0; i < numParameters; i++) {
        var phi = bb.phiParameters().get(i);
        var arg = stack.get(i);

        var oldType = phi.type();
        var argType = inferType.of(arg);
        assert argType != null : "argument on stack is an undeclared register";

        phi.setType(
            oldType.union(
                argType,
                desc -> {
                  throw new AssertionError(desc + " mismatch between phi arguments");
                }));
      }
    }
  }

  // endregion `moveTo` and phis

  // region insertions
  /// Insert a statement that executes a built operation (expression + arguments) and discards the
  /// result.
  private void insert(Built built) {
    cursor.insert(newStatement(built.expression(), built.args()));
  }

  /// Insert a statement that executes the expression with the given arguments and discards the
  /// result.
  private void insert(Expression expression, Argument... args) {
    cursor.insert(newStatement(expression, List.of(args)));
  }

  /// Insert a statement that executes a built operation (expression + arguments), assigns its
  /// result to a fresh register, and return a read of that register.
  private Argument insertAndReturn(String name, Built built) {
    return insertAndReturn(name, built.expression(), built.args());
  }

  /// Insert a statement that executes the expression with the given arguments, assigns its result
  /// to a fresh register, and return a read of that register.
  private Argument insertAndReturn(String name, Expression expression, Argument... args) {
    return insertAndReturn(name, expression, List.of(args));
  }

  private Argument insertAndReturn(String name, Expression expression, List<Argument> args) {
    var statement = newStatement(expression, args);
    cursor.insert(statement);
    var type = inferType.of(statement);
    var assignee =
        statement.setAssignee(scope().freshName(name), type == null ? Type.ANY_SEXP : type);
    return new Read(assignee);
  }

  /// A statement for the expression. A non-intrinsic call gets the current instruction's source
  /// call, if it has one.
  private Statement newStatement(Expression expression, List<Argument> args) {
    var statement = new Statement(expression, args);
    if (expression instanceof org.prlprg.fir.ir.expression.Call(var callee)
        && !(callee instanceof StaticFnCallee s && s.function().owner() == INTRINSICS)
        && bcPos < bc.code().size()
        && bc.code().get(bcPos) instanceof BcInstr.HasAst h
        && h.ast() != null) {
      statement.setSource(get(h.ast()));
    }
    return statement;
  }

  /// Insert a jump, then move to the next block (given to `computeJump`).
  private void insert(JumpInsertion computeJump) {
    var newBb = cfg.addBB();

    var jump = computeJump.compute(newBb);
    setJump(jump);

    if (cursor.bb().successors().contains(newBb)) {
      moveTo(newBb);
    } else if (bbByLabel.containsKey(bcPos + 1)) {
      // Don't actually create the block, since we'll just move to the next one.
      // If we DO create the block, we get a stack imbalance, because we're coming from a
      // different position.
      cfg.removeBB(newBb);
    } else {
      // The code after the jump is dead (see `liveBbs`), but it's still compiled, because it
      // continues the loops, calls and assignments that the live code started. Cleanup removes it.
      moveTo(newBb);
    }
  }

  /// Insert a jump.
  ///
  /// Afterward, you can't call any overloads of `insert` or [#setJump(Jump)] until [#moveTo(BB)].
  private void setJump(Jump jump) {
    cursor.advance();
    if (isDead) {
      cursor.replace(new Jump(new Unreachable()));
      return;
    }
    cursor.replace(jump);
    for (var successor : cursor.bb().successors()) {
      if (deadBbs.contains(successor)) {
        throw fail("live jump to " + successor.label() + ", which was compiled as dead");
      }
      liveBbs.add(successor);
    }
  }

  /// Whether a `return` of `value` sets `R_Visible` on. In GNU-R's bytecode, the instruction that
  /// makes the value sets it, except `INVISIBLE` and `VISIBLE`, a call (whose callee sets it), and
  /// a variable read (which sets it before its force, [#insertVisibleBeforeTail]). A builtin that
  /// sets it on gets the write here too, because a specialized call doesn't set it.
  private boolean returnSetsVisible(Argument value) {
    var def = value instanceof Read(AssigneeOf a) ? a.statement() : null;
    if (!visibilityWriteNeeded(def)) {
      return false;
    }
    if (bbByLabel.containsKey(bcPos)) {
      return true;
    }
    switch (bc.code().get(bcPos - 1)) {
      case Invisible _, Visible _, GetVar _, DdVal _, GetVarMissOk _, DdValMissOk _ -> {
        return false;
      }
      default -> {}
    }
    if (def == null
        || !(def.expression() instanceof org.prlprg.fir.ir.expression.Call(var callee))) {
      return true;
    }
    if (!(callee instanceof StaticFnCallee s)) {
      return false;
    }
    var function = s.function();
    var entry = GNURSession.readFunTab().get(function.name().name());
    return function.owner() == INTRINSICS
        || (function.owner() == BUILTINS && entry != null && entry.visibility() == 0);
  }

  /// Sets `R_Visible` on before the force or the call that makes the result, if the next
  /// instruction returns it.
  private void insertVisibleBeforeTail() {
    var next = bcPos + 1;
    if (next < bc.code().size()
        && bc.code().get(next) instanceof BcInstr.Return
        && !bbByLabel.containsKey(next)
        && visibilityWriteNeeded(null)) {
      insert(intrinsic("setVisible"));
    }
  }

  /// Whether the result needs its own write of `R_Visible`. A promise's forcer (a variable read)
  /// sets it on before the force, so a promise body needs a write only if a statement before the
  /// one that makes its result (`except`) can set it off.
  private boolean visibilityWriteNeeded(@Nullable Statement except) {
    return !cfg.isPromise()
        || cfg.bbs().stream()
            .flatMap(bb -> bb.statements().stream())
            .anyMatch(s -> s != except && InferEffects.maySetInvisible(s));
  }

  // endregion insertions

  // region stacks

  // - Since we're converting from stack-based, temporal bytecode to SSA form, we use the virtual
  //   stacks to keep track of data from previous instructions that affects future instructions
  //   (specifically, that data is what's "pushed", when the future instructions use the data it's
  //   read, and when the data no longer affects further future instructions it's popped).

  /// Assert that all stacks are empty, for when the bytecode has ended.
  private void assertStacksAreEmpty() {
    require(
        stack.isEmpty(),
        () -> "stack isn't empty at end of function: [" + Strings.join(", ", stack) + "]");
    require(
        loopStack.isEmpty(),
        () -> "loop stack isn't empty at end of function: [" + Strings.join(", ", loopStack) + "]");
    require(
        complexAssignStack.isEmpty(),
        () ->
            "complex assign stack isn't empty at end of function: ["
                + Strings.join(", ", complexAssignStack)
                + "]");
    require(
        callStack.isEmpty(),
        () -> "call stack isn't empty at end of function: [" + Strings.join(", ", callStack) + "]");
  }

  /// Check if the next instruction is a store, and if so, return the name of the stored
  /// variable. Otherwise `fallback`.
  public String inferDescriptiveName(String fallback) {
    if (bcPos + 1 >= bc.code().size()) {
      return fallback;
    }
    var next = bc.code().get(bcPos + 1);
    return switch (next) {
      case SetVar(var name) -> getStr(name);
      case SetVar2(var name) -> getStr(name);
      default -> fallback;
    };
  }

  /// Insert a statement that executes a built operation and assigns its result to a fresh
  /// register, and push the register onto the stack.
  private void pushInsert(Built built) {
    pushInsert(inferDescriptiveName(Register.DEFAULT_NAME), built);
  }

  private void pushInsert(String name, Built built) {
    push(insertAndReturn(name, built));
  }

  /// Insert a statement that executes the expression with the given arguments and assigns its
  /// result to a fresh register, and push the register onto the stack.
  private void pushInsert(Expression expression, Argument... args) {
    pushInsert(inferDescriptiveName(Register.DEFAULT_NAME), expression, args);
  }

  private void pushInsert(String name, Expression expression, Argument... args) {
    push(insertAndReturn(name, expression, args));
  }

  /// [#pushInsert(Built)] but with a different default name (`_cond`), for conditionals.
  private void pushInsertCond(Built built) {
    pushInsert(inferDescriptiveName("_cond"), built);
  }

  /// Push a value onto the "virtual stack" so that the next call to [#pop()] or
  /// [#top()] will return it.
  ///
  /// The bytecode is stack-based and IR is SSA-form. To convert properly, when the compiler
  /// encounters `BcInstr.Ld...` and other instructions that push real values onto the
  /// interpreter stack, it pushes the node that stores their abstract value ([Argument]) onto
  /// the "virtual stack"; and when the compiler encounters [Pop] and other instructions
  /// that read/pop real values from the interpreter stack, it reads/pops the corresponding
  /// abstract values from the "virtual stack" and passes them as arguments to the IR
  /// instructions those bytecode instructions that pop values compile into.
  ///
  /// Also, stack nodes are replaced by phi nodes whenever the compiler moves to a new basic
  /// block: see [#moveTo(BB)] for details.
  private void push(Argument value) {
    stack.add(value);
  }

  /// Pop a variable from the "virtual stack" that was pushed by the last call to
  /// [#push(Argument)].
  ///
  /// The bytecode is stack-based and IR is SSA-form, see [#push(Argument)] for more
  /// explanation.
  private Argument pop() {
    if (stack.isEmpty() && isDead) {
      return new Constant(SEXPs.NULL);
    }
    require(!stack.isEmpty(), () -> "node stack underflow");
    return stack.removeLast();
  }

  /// Get the node on the top of the "virtual stack" that was pushed by the last call to
  /// [#push(Argument)], without popping.
  ///
  /// The bytecode is stack-based and IR is SSA-form, see [#push(Argument)] for more
  /// explanation.
  private Argument top() {
    return peek(0);
  }

  /// The node `depth` below the top of the "virtual stack", without popping.
  private Argument peek(int depth) {
    if (stack.size() <= depth && isDead) {
      return new Constant(SEXPs.NULL);
    }
    require(stack.size() > depth, () -> "no node on stack at depth " + depth);
    return stack.get(stack.size() - 1 - depth);
  }

  /// Add data that will be referenced by later for loop instructions (via [#topLoop()] and
  /// [#popLoop()].
  private void pushWhileOrRepeatLoop(BB next, BB end) {
    loopStack.add(new Loop(LoopType.WHILE_OR_REPEAT, null, next, end));
  }

  /// Add data that will be referenced by later for loop instructions (via [#topLoop()] and
  /// [#popLoop()].
  private void pushForLoop(BB forBody, BB step, BB end) {
    loopStack.add(new Loop(LoopType.FOR, forBody, step, end));
  }

  /// Whether we're currently compiling a loop i.e. there's a loop on the loop stack.
  ///
  /// "Local" because promises and `eval` are weird and can reference the loop of the environment
  /// they are provided, which is a long-jump in GNU-R. We don't currently support compiling this.
  private boolean inLocalLoop() {
    return !loopStack.isEmpty();
  }

  /// Reference data from a previously-compiled for loop instruction (the latest
  /// [#pushWhileOrRepeatLoop(BB,BB)] or [#pushForLoop(BB,BB,BB)]).
  private Loop topLoop() {
    require(!loopStack.isEmpty(), () -> "no for loop on stack");
    return loopStack.getLast();
  }

  /// Reference data from a previously-compiled for loop instruction (the latest
  /// [#pushWhileOrRepeatLoop(BB,BB)] or [#pushForLoop(BB,BB,BB)]), and remove it.
  private Loop popLoop() {
    require(!loopStack.isEmpty(), () -> "for loop stack underflow");
    return loopStack.removeLast();
  }

  /// Add data for `StartAssign(2)?` that will be referenced by `EndAssign(2)?` (via
  /// [#popComplexAssign(boolean,RegSymSXP)]).
  ///
  /// GNU-R stores the complex assign values on the main stack, but we also store them on their
  /// own stack for understandability at the cost of negligible performance (same with calls).
  /// GNU-R also stores a "cell" for the lhs value, which has a flag to determine if its in an
  /// assignment, for ref-counting purposes. TODO how we handle ref-counting because it will
  /// probably be much different, but we will probably abstract it so that we don't have to do
  /// anything here even in the future.
  private void pushComplexAssign(boolean isSuper, RegSymSXP name, Argument lhs, Argument rhs) {
    complexAssignStack.add(new ComplexAssign(isSuper, name, rhs));
    push(lhs);
    push(rhs);
  }

  /// Get the current complex assign (the one that was pushed by the last call to
  /// [#pushComplexAssign(boolean,RegSymSXP, Argument, Argument)]), assert that the given
  /// `isSuper` and `name` match its own, and remove it from the stack.
  private Argument popComplexAssign(boolean isSuper, RegSymSXP name) {
    require(!complexAssignStack.isEmpty(), () -> "complex assign stack underflow");
    var assign = complexAssignStack.removeLast();

    if (!name.equals(assign.name)) {
      throw fail(
          "complex assign stack mismatch: expected "
              + (isSuper ? "super" : "regular")
              + " assign for "
              + name
              + " but got "
              + (assign.isSuper ? "super" : "regular")
              + " assign for "
              + assign.name);
    }
    if (isSuper != assign.isSuper) {
      throw fail(
          "complex assign stack mismatch: expected "
              + (isSuper ? "super" : "regular")
              + " assign, but stack has "
              + (assign.isSuper ? "super" : "regular")
              + " assign");
    }

    return pop();
  }

  /// Begin a new call of the given function (abstract value).
  private void pushCall(Argument fun) {
    callStack.add(new Call(new Call.Fun.Dynamic(fun)));
  }

  /// Begin a new call of the given function (statically known builtin).
  private void pushCall(Builtin fun) {
    callStack.add(new Call(new Call.Fun.Builtin(fun)));
  }

  /// Get the current call (the one that was pushed by the last call to `pushCall`).
  private Call topCall() {
    require(!callStack.isEmpty(), () -> "no call on stack");
    return callStack.getLast();
  }

  /// Pop the current call (the one that was pushed by the last call to `pushCall`).
  private Call popCall() {
    require(!callStack.isEmpty(), () -> "call stack underflow");
    return callStack.removeLast();
  }

  /// Assume the first argument on the current call stack is `NULL`, then replace it.
  ///
  /// This is required for [GetterCall] and [SetterCall]. See also [#pushCallArg(Argument)],
  /// which appends the argument.
  private void replaceFirstCallArg(Argument value) {
    if (!Objects.equals(topCall().args.getFirst(), new Call.Arg(new Constant(SEXPs.NULL)))) {
      throw fail("expected first call arg to be NULL, got: " + topCall().args.getFirst());
    }

    topCall().args.set(0, new Call.Arg(value));
  }

  /// Push a value onto the current call stack ([#topCall()]).
  ///
  /// GNU-R maintains a the call function and arguments list on the stack, but we store them
  /// separately. Either way generates the same IR, but this way makes errors clearer, e.g.
  /// forgetting to push a call raises a specific error earlier instead of a stack mismatch
  /// later.
  private void pushCallArg(Argument value) {
    topCall().args.add(new Call.Arg(value));
  }

  /// Push the missing value onto the "call arguments list".
  ///
  /// @see #pushCallArg(Argument)
  private void pushMissingCallArg() {
    topCall().args.add(Call.Arg.missing());
  }

  /// Set the name of the last argument on the "call arguments list".
  ///
  /// @see #pushCallArg(Argument)
  private void setNameOfLastCallArg(String name) {
    var args = topCall().args;
    var last = args.removeLast();
    args.add(new Call.Arg(last.node(), name));
  }

  // endregion stacks

  // region expression constructors
  // - These build a `Built` (a [Call] expression plus its flat argument list). For static callees
  //   (builtins/intrinsics), the argument at index 0 is the elided closure-with-env.
  private Built builtin(String name, Argument... args) {
    return builtin(name, null, args);
  }

  private Built builtin(String name, @Nullable Signature staticSignature, Argument... args) {
    var function =
        Objects.requireNonNull(
            BUILTINS.localFunction(Variable.named(name)), "missing builtin " + name);
    var callee =
        staticSignature == null
            ? new StaticFnCallee(function, true, function.baseline().signature())
            : new StaticFnCallee(function, false, staticSignature);
    return new Built(
        new org.prlprg.fir.ir.expression.Call(callee),
        prependArg(Constant.ELIDED_CLOSURE, List.of(args)));
  }

  private Built intrinsic(String name, Argument... args) {
    return intrinsic(name, null, args);
  }

  private Built intrinsic(String name, @Nullable Signature staticSignature, Argument... args) {
    var function =
        Objects.requireNonNull(
            INTRINSICS.localFunction(Variable.named(name)), "missing intrinsic " + name);
    var callee =
        new StaticFnCallee(
            function,
            false,
            staticSignature == null ? function.baseline().signature() : staticSignature);
    return new Built(
        new org.prlprg.fir.ir.expression.Call(callee),
        prependArg(Constant.ELIDED_CLOSURE, List.of(args)));
  }

  /// Pop the operand of `&&` or `||` and cast it to one logical with GNU-R's checks.
  private Built logicalOperand(String arg, String op) {
    return intrinsic(
        "logicalOperand", pop(), new Constant(new Value.Str(arg)), new Constant(new Value.Str(op)));
  }

  /// An operation that raises an error with the given message.
  private Built stop(String message) {
    return builtin(
        "stop",
        new Constant(SEXPs.dots(SEXPs.string(message))),
        new Constant(SEXPs.logical(true)),
        new Constant(SEXPs.NULL));
  }

  /// An operation that raises a warning with the given message.
  private Built warning(String message) {
    return builtin(
        "warning",
        new Constant(SEXPs.dots(SEXPs.string(message))),
        new Constant(SEXPs.logical(true)),
        new Constant(SEXPs.logical(false)),
        new Constant(SEXPs.logical(false)),
        new Constant(SEXPs.NULL));
  }

  /// Stub for function guard (TODO what does [BcInstr.CheckFun] do again?), which can fallback
  /// to an intrinsic but usually gets caught and turned into [DynamicCallee].
  private Built checkFun(Argument fun) {
    return intrinsic("checkFun", fun);
  }

  /// A flat argument list with `head` prepended to `tail`.
  private static ImmutableList<Argument> prependArg(Argument head, List<? extends Argument> tail) {
    return ImmutableList.<Argument>builder().add(head).addAll(tail).build();
  }

  // endregion expression constructors

  // region jump constructors
  private Jump goto_(BB bb) {
    var t = target(bb);
    return new Jump(new Goto(t.bbRef()), t.phiArgs());
  }

  private Jump goto_(BcLabel label) {
    return goto_(bbAt(label));
  }

  private Jump branch(Argument condition, BB trueBb, BB falseBb) {
    var tt = target(trueBb);
    var tf = target(falseBb);
    var args =
        ImmutableList.<Argument>builder()
            .add(condition)
            .addAll(tt.phiArgs())
            .addAll(tf.phiArgs())
            .build();
    return new Jump(new If(tt.bbRef(), tf.bbRef(), tt.phiArgs().size()), args);
  }

  // endregion jump constructors

  // region misc getters
  private Abstraction scope() {
    return cfg.scope();
  }

  private Module module() {
    return cfg.module();
  }

  /// Get the [SEXP] in the constant pool corresponding to the given index.
  private <S extends SEXP> S get(Idx<S> idx) {
    return bc.consts().get(idx);
  }

  /// Get the symbol in the constant pool as a string.
  private String getStr(Idx<RegSymSXP> idx) {
    return get(idx).name();
  }

  /// Get the symbol in the constant pool as a named variable.
  private NamedVariable getVar(Idx<RegSymSXP> idx) {
    return Variable.named(get(idx).name());
  }

  // endregion misc getters

  // region exceptions
  private void require(boolean condition, Supplier<String> message) {
    if (!condition) {
      throw fail(message.get());
    }
  }

  private BC2FirCFGCompilerUnsupportedException failUnsupported(String message) {
    return new BC2FirCFGCompilerUnsupportedException(message, bc, bcPos, cursor, null);
  }

  private BC2FirCFGCompilerException fail(String message) {
    return new BC2FirCFGCompilerException(message, bc, bcPos, cursor);
  }

  // endregion exceptions

  // region compiler data types
  // - ADTs to organize the compiler data.
  /// Stores information about a loop being compiled which is shared between multiple instructions.
  private record Loop(LoopType type, @Nullable BB forBody, BB next, BB end) {}

  /** Whether a loop is a GNU-R "while" or "for" loop. */
  private enum LoopType {
    WHILE_OR_REPEAT,
    FOR
  }

  /// A pending complex assignment.
  private record ComplexAssign(boolean isSuper, RegSymSXP name, Argument originalRhs) {}

  /// A call currently being built.
  ///
  /// The function is set on construction, but the argument stack is built after.
  private static class Call {
    private final Fun fun;
    private final List<Arg> args = new ArrayList<>();
    /// The call's source, if the instruction that compiles it doesn't have it.
    private @Nullable LangSXP source;

    public Call(Fun fun) {
      this.fun = fun;
    }

    sealed interface Fun {
      record Dynamic(Argument function) implements Fun {}

      record Builtin(BC2FirCFGCompiler.Builtin builtin) implements Fun {}
    }

    /// Stores information about a call argument: the [Argument] node and optional name.
    private record Arg(Argument node, @Nullable String name) {
      static Arg missing() {
        return new Arg(new Constant(SEXPs.MISSING_ARG), null);
      }

      Arg(Argument node) {
        this(node, null);
      }
    }

    @Override
    public String toString() {
      return "Call{" + "fun=" + fun + ", args=" + args + '}';
    }
  }

  private record Builtin(String name) {
    Function function() {
      return Objects.requireNonNull(
          BUILTINS.localFunction(Variable.named(name)), "missing builtin: " + name);
    }
  }

  /// A built operation: an [Expression] together with its flat argument list, ready to be wrapped
  /// in a [Statement].
  private record Built(Expression expression, ImmutableList<Argument> args) {}

  // endregion compiler data types
}
