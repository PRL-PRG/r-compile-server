package org.prlprg.fir.ir.module;

import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.SortedSet;
import java.util.TreeSet;
import java.util.WeakHashMap;
import java.util.stream.Stream;
import org.jetbrains.annotations.Unmodifiable;
import org.jetbrains.annotations.UnmodifiableView;
import org.jspecify.annotations.Nullable;
import org.prlprg.fir.ir.Comments;
import org.prlprg.fir.ir.abstraction.Abstraction;
import org.prlprg.fir.ir.abstraction.LazyBody;
import org.prlprg.fir.ir.argument.Read;
import org.prlprg.fir.ir.cfg.BB;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.expression.PopEnv;
import org.prlprg.fir.ir.expression.Store;
import org.prlprg.fir.ir.expression.Store.StoreType;
import org.prlprg.fir.ir.instruction.Statement;
import org.prlprg.fir.ir.properties.FunctionUserProperties;
import org.prlprg.fir.ir.type.Kind;
import org.prlprg.fir.ir.type.Repr;
import org.prlprg.fir.ir.type.Signature;
import org.prlprg.fir.ir.type.Type;
import org.prlprg.fir.ir.variable.FunctionParameter;
import org.prlprg.fir.ir.variable.NamedVariable;
import org.prlprg.fir.ir.variable.Register;
import org.prlprg.fir.parseprint.IrPrintContext;
import org.prlprg.parseprint.PrintMethod;
import org.prlprg.parseprint.Printer;
import org.prlprg.sexp.ListSXP;
import org.prlprg.sexp.SEXPs;
import org.prlprg.sexp.TaggedElem;

public final class Function {
  /// Versions that have been added to functions, so we can ensure the same version isn't added
  /// to multiple.
  ///
  /// Weak, so that it doesn't keep every module ever made alive.
  private static final Set<Abstraction> PAIRED_VERSIONS =
      Collections.synchronizedSet(Collections.newSetFromMap(new WeakHashMap<>()));

  // Backlink
  private final Module owner;

  // Data
  private final FunctionUserProperties userProperties = new FunctionUserProperties();
  private final Comments comments;
  private final NamedVariable name;
  private final List<NamedVariable> parameterNames;
  private @Nullable ListSXP formals;
  private @Nullable Abstraction baseline;
  /// Stored by identity, in insertion order; [#versions()] derives the sorted (dispatch-order)
  /// view on demand.
  ///
  /// Not itself a [TreeSet], because [Abstraction#compareTo] reads the version's parameter types,
  /// effects and return type — all of which optimizations mutate in place *while the version is in
  /// this set* (e.g. `Unbox` calls [Abstraction#setReturnType]). A sorted set can't see those
  /// mutations, so its elements end up filed under stale keys, and every comparator-driven
  /// operation (`contains`, `headSet`, `tailSet`, iteration order) silently misbehaves. The
  /// baseline is ordered last, which likewise can't be a fixed key because [#baseline] is only
  /// assigned after some versions may already have been added.
  private final Set<Abstraction> versions = new LinkedHashSet<>();

  Function(Module owner, NamedVariable name, List<NamedVariable> parameterNames) {
    comments = new Comments();
    this.owner = owner;
    this.name = name;
    this.parameterNames = List.copyOf(parameterNames);
  }

  /// Set the function's baseline.
  ///
  /// @throws IllegalStateException If it has already been set.
  public void addBaseline(Abstraction newBaseline) {
    if (baseline != null) {
      throw new IllegalStateException("Baseline already set");
    }
    baseline = newBaseline;
    addVersion(newBaseline);
  }

  static List<FunctionParameter> computeBaselineParameters(List<NamedVariable> parameterNames) {
    var baselineParamNames = new HashSet<String>(parameterNames.size());
    return parameterNames.stream()
        .map(
            paramName -> {
              var baselineParamName = resemblance(paramName, baselineParamNames);
              var paramType = paramName.equals(NamedVariable.DOTS) ? Type.DOTS : Type.ANY_SEXP;
              baselineParamNames.add(baselineParamName);
              return new FunctionParameter(baselineParamName, paramType);
            })
        .toList();
  }

  /// A register name which resembles `nv` but is syntactically valid and not in `existing`.
  private static String resemblance(NamedVariable nv, Set<String> existing) {
    var base = Register.resemblance(nv.name());

    var result = base;
    var disambiguator = 1;
    while (existing.contains(result)) {
      result = base + disambiguator;
      disambiguator++;
    }

    return result;
  }

  public Module owner() {
    return owner;
  }

  public FunctionUserProperties userProperties() {
    return userProperties;
  }

  public Comments comments() {
    return comments;
  }

  public NamedVariable name() {
    return name;
  }

  public @Unmodifiable List<NamedVariable> parameterNames() {
    return parameterNames;
  }

  /// The GNU-R formals of the closures of this function: [#parameterNames()] with their default
  /// expressions, or with the missing argument when the function has none (e.g. it didn't come
  /// from a GNU-R closure). FIŘ code computes the defaults itself, so these are only for what
  /// inspects the closure (`formals()`, `match.arg`, printing).
  public ListSXP formals() {
    return formals != null
        ? formals
        : parameterNames.stream()
            .map(nv -> new TaggedElem(nv.name(), SEXPs.MISSING_ARG))
            .collect(SEXPs.toList());
  }

  /// Set the default expressions of the parameters (see [#formals()]).
  ///
  /// @throws IllegalArgumentException If `formals` doesn't have one element per parameter name.
  public void setFormals(ListSXP formals) {
    if (formals.size() != parameterNames.size()) {
      throw new IllegalArgumentException(
          "Formals " + formals + " don't match parameter names " + parameterNames);
    }
    this.formals = formals;
  }

  /// The parameter that `store`, a statement of a CFG of `version` that runs at the closure's
  /// entry, binds there: the parameter's first store into the version's own environment, whose
  /// value is the parameter, the phi that merges it with its default (see `bc2fir`'s
  /// `compileParameter`), or anything if the version types the parameter missing (its default, or
  /// the missing argument). GNU-R marks the binding of an unsupplied parameter (`MISSING`), which
  /// `missing` and S4 dispatch read until it is assigned again.
  ///
  /// Limit: `ElideDeadStore` and `PromoteStaticallyKnownVariables` can leave one store, before a
  /// deopt or a region exit, of a value that the code assigned later (`n <- 5`, or the default
  /// phi again). In a version that types the parameter missing, or with the phi, it is marked
  /// though GNU-R's binding isn't. Nothing reads the mark there today: a reader of the
  /// environment blocks both passes, and C code can't deopt. It becomes wrong if a pass moves
  /// such a store where a reader of the mark (`missing`, S4 dispatch) can see it.
  public @Nullable FunctionParameter entryParameter(Abstraction version, Statement store) {
    if (!(store.expression() instanceof Store(var storeType, var variable))
        || storeType != StoreType.LOCAL_VAR) {
      return null;
    }
    var index = parameterNames.indexOf(variable);
    if (index < 0) {
      return null;
    }
    var parameter = version.parameters().get(index);
    var cfg = Objects.requireNonNull(store.parentBB()).owner();
    var value = store.arg(0);
    var isEntryValue =
        parameter.type().kind() instanceof Kind.Missing
            || value.equals(new Read(parameter))
            || (!formals().get(index).value().equals(SEXPs.MISSING_ARG)
                && value instanceof Read(var phi)
                && cfg.bbs().stream()
                    .anyMatch(
                        bb -> {
                          var phiIndex = bb.phiParameters().indexOf(phi);
                          return phiIndex >= 0
                              && bb.phiArguments(phiIndex).stream()
                                  .anyMatch(as -> as.contains(new Read(parameter)));
                        }));
    return isEntryValue && isFirstStoreInOwnEnv(store, variable) ? parameter : null;
  }

  /// Whether no path from `store`'s CFG's first `mkenv` to `store` stores `variable` into that
  /// environment, or makes another environment that is still current at `store` (an inlined
  /// callee's). A `mkenv` and its `popenv` before `store` are skipped, with the stores between.
  private static boolean isFirstStoreInOwnEnv(Statement store, NamedVariable variable) {
    var storeBb = Objects.requireNonNull(store.parentBB());
    var ownMkEnv =
        storeBb.owner().entry().statements().stream()
            .filter(s -> s.expression() instanceof MkEnv)
            .findFirst()
            .orElse(null);
    if (ownMkEnv == null) {
      return false;
    }
    // A block, the index of the statement to scan back from, and the number of `popenv`s seen
    // since `store` whose `mkenv` isn't seen yet.
    record Position(BB bb, int index, int depth) {}
    var visited = new HashSet<Map.Entry<BB, Integer>>();
    var worklist = new ArrayDeque<Position>();
    worklist.add(new Position(storeBb, storeBb.statements().indexOf(store), 0));
    var maxDepth = storeBb.owner().bbs().stream().mapToInt(bb -> bb.statements().size()).sum();
    while (!worklist.isEmpty()) {
      var next = worklist.poll();
      var bb = next.bb();
      var depth = next.depth();
      var reachedOwnMkEnv = false;
      for (var i = next.index() - 1; i >= 0 && !reachedOwnMkEnv; i--) {
        var statement = bb.statements().get(i);
        var expression = statement.expression();
        if (expression instanceof PopEnv) {
          depth++;
        } else if (expression instanceof MkEnv && depth > 0) {
          depth--;
        } else if (expression instanceof MkEnv) {
          if (statement != ownMkEnv) {
            return false;
          }
          reachedOwnMkEnv = true;
        } else if (depth == 0
            && expression instanceof Store(var type, var stored)
            && type == StoreType.LOCAL_VAR
            && stored.equals(variable)) {
          return false;
        }
      }
      if (reachedOwnMkEnv) {
        continue;
      }
      if (bb.isEntry() || depth > maxDepth) {
        return false;
      }
      for (var predecessor : bb.predecessors()) {
        if (visited.add(Map.entry(predecessor, depth))) {
          worklist.add(new Position(predecessor, predecessor.statements().size(), depth));
        }
      }
    }
    return true;
  }

  /// Returns the function's baseline.
  ///
  /// @throws IllegalStateException If the function was constructed without a baseline and it
  /// wasn't set.
  public Abstraction baseline() {
    if (baseline == null) {
      throw new IllegalStateException("baseline not yet set");
    }
    return baseline;
  }

  /// This function's versions in dispatch order: most specific first, the baseline last
  public @UnmodifiableView SortedSet<Abstraction> versions() {
    var sorted =
        new TreeSet<>(
            Comparator.<Abstraction>comparingInt(v -> v == baseline ? 1 : 0)
                .thenComparing(Comparator.naturalOrder()));
    sorted.addAll(versions);
    assert sorted.size() == versions.size() : "equal non-identical versions shouldn't be possible";
    return Collections.unmodifiableSortedSet(sorted);
  }

  /// A function can only be dispatched if its baseline's parameter and return types are SEXPs
  public boolean canDispatch() {
    return baseline().parameters().stream()
            .allMatch(param -> param.type().kind().repr() == Repr.SEXP)
        && baseline().returnType().kind().repr() == Repr.SEXP;
  }

  /// Gets the *worst* version whose parameters are more permissive than `signature`, and whose
  /// return value is *not disjoint*
  public @Nullable Abstraction guessWorst(Signature signature) {
    for (var version : versions().reversed()) {
      if (signature.hasNarrowerParameters(version.signature())
          && (version.signature().returnType().isSubtypeOf(signature.returnType())
              || signature.returnType().isSubtypeOf(version.signature().returnType()))) {
        return version;
      }
    }
    return null;
  }

  /// Gets the best version whose signature can be substituted with `signature` in a call, i.e.
  /// the best version with more permissive parameters and more restrictive effects/return.
  public @Nullable Abstraction guess(Signature signature) {
    return guess(signature, null);
  }

  /// [#guess(Signature)], but never returns `excluded`.
  ///
  /// This is how a [FallbackCallee][org.prlprg.fir.ir.callee.FallbackCallee] in `excluded`'s
  /// fallback is resolved.
  public @Nullable Abstraction guess(Signature signature, @Nullable Abstraction excluded) {
    for (var version : versions()) {
      if (version != excluded
          && signature.hasNarrowerParameters(version.signature())
          && version.signature().hasNarrowerPostconditions(signature)) {
        return version;
      }
    }
    return null;
  }

  /// Gets all versions with a stricter precondition and postcondition than `version`.
  ///
  /// @throws IllegalArgumentException If `version` isn't in this function.
  public Stream<Abstraction> improvementsOver(Abstraction version) {
    if (!versions.contains(version)) {
      throw new IllegalArgumentException("Version not found: " + version);
    }

    return versions().headSet(version).reversed().stream()
        .filter(
            other ->
                other.signature().hasNarrowerParameters(version.signature())
                    && other.signature().hasNarrowerPostconditions(version.signature()));
  }

  /// Construct a new version, immediately add it to this function, and return it
  public Abstraction addVersion(List<FunctionParameter> params, boolean isStub) {
    var version = new Abstraction(owner, params, isStub);
    addVersion(version);
    return version;
  }

  /// Construct a new version whose body is computed by `body` when it's first accessed,
  /// immediately add it to this function, and return it
  public Abstraction addVersion(List<FunctionParameter> params, LazyBody.Initializer body) {
    var version = new Abstraction(owner, params, body);
    addVersion(version);
    return version;
  }

  /// Add an existing version.
  ///
  /// @throws IllegalStateException If the version is from a different module.
  /// @throws IllegalStateException If the version is in another function.
  public void addVersion(Abstraction version) {
    owner.record(
        "Function#addVersion",
        List.of(this, version),
        () -> {
          if (version.module() != owner) {
            throw new IllegalArgumentException("Can't add version in different module");
          }
          if (!PAIRED_VERSIONS.add(version)) {
            throw new IllegalArgumentException(
                versions.contains(version)
                    ? "Version was already added to this function"
                    : "Version belongs to another function");
          }
          versions.add(version);
        });
  }

  public void removeVersion(Abstraction version) {
    owner.record(
        "Function#removeVersion",
        List.of(this, version),
        () -> {
          if (version == baseline) {
            throw new IllegalArgumentException("Can't remove baseline");
          }

          if (!versions.remove(version)) {
            throw new IllegalArgumentException("Version not in this function");
          }
          var removed = PAIRED_VERSIONS.remove(version);
          assert removed : "version was in a function but not in `PAIRED_VERSIONS`";
        });
  }

  @Override
  public String toString() {
    return Printer.toString(this);
  }

  /// A function can be printed without any surrounding information, so this forwards to
  /// [IrPrintContext] and callers can just `p.print(function)`.
  @PrintMethod
  private void print(Printer p) {
    p.withContext(new IrPrintContext()).print(this);
  }
}
