# Lazy versions

A function version's body is only computed when something first needs it. Until then the version
is *unevaluated*: it has a signature, and (unless it's a baseline) a *fallback* that can be run in
its place. This is what lets the compiler create a version for every call it would like to
specialize, and only pay to compile and optimize the ones that actually run.

This document describes the IR, how optimizations create and evaluate lazy versions, how the
interpreter runs them, how the FIŘ-to-C compiler, the compile server and the client turn them
into code that patches itself, and how the client's JIT gets a closure into a module.

## The IR

A version ([`Abstraction`](../src/main/java/org/prlprg/fir/ir/abstraction/Abstraction.java)) is in
one of three states:

- A **stub** has no body at all (`lazyBody()` is `null`, `isStub()`). It prints as `{ ... }`.
  Builtins and intrinsics are stubs; their code is in the runtime.
- An **unevaluated** version has a [`LazyBody`](../src/main/java/org/prlprg/fir/ir/abstraction/LazyBody.java)
  whose CFG hasn't been computed. `body()` computes it (`isEvaluated()` becomes true) by running
  the `LazyBody.Initializer` the version was constructed with, in a fresh empty CFG.
- An **evaluated** version's body is there, as before this change.

The signature (parameters, return type, effects) is never lazy. What the body is computed from
(e.g. bytecode, or another version) must determine it up front.

Evaluating a body that's already being evaluated throws: the initializer must not access the
version's own body. `LazyBody#peek()` returns the CFG while it's being filled, for code (like
`CFG#isPromise()` or feedback copying) that needs to refer to it without evaluating it.

### Fallbacks

An unevaluated version may have a **fallback**: a single-block CFG that adapts the version's
parameters, calls another version of the same function, adapts what that returns, and returns it.
It's what runs when the version is called before it's evaluated (the interpreter's first call, and
the compiled stub's calls until the server answers).

The call is a [`FallbackCallee`](../src/main/java/org/prlprg/fir/ir/callee/FallbackCallee.java),
not a `StaticFnCallee`: it names the callee by signature like a static call, but resolves to the
best matching version *other than the fallback's own* (`Function#guess(Signature, Abstraction)`),
because a copy of the baseline has the baseline's signature and would otherwise call itself. It
also runs in the environment the version was called with, since a fallback has no closure to take
one from.

Evaluating the version discards the fallback (`LazyBody#fallback()` becomes `null`), dropping its
uses of the parameters so that the body's are the only ones. The CFG itself is left intact,
because it may be running: the version is evaluated by a later call, which an earlier call, which
runs the fallback, may still be making (recursion).

The `CFGChecker` requires every unevaluated version except the baseline to have a fallback, and
checks the fallback's shape. `TypeAndEffectChecker` type-checks the fallback like a body. The
baseline is exempt because it's what every fallback ultimately calls, and because the compiler has
the original bytecode to run in its place (see below), so nothing needs a baseline's fallback.

### Printing

Unevaluated versions aren't printed, since the text couldn't say how to evaluate them, and so they
don't parse either. A module printed with unevaluated versions is therefore not the whole module
(a call whose signature only an unevaluated version satisfies, e.g. one with unboxed arguments,
doesn't resolve in it). The exception is an unevaluated baseline, which the function can't go
without: it prints as `{ <unevaluated> }`, which the parser rejects.

`Module#evaluateAll()` evaluates everything, including whatever that adds, for when the whole
module is wanted (e.g. to snapshot it; see [Tests](#tests)).

## What creates lazy versions

### BC→FIŘ

`BC2FirClosureCompiler` adds a function whose baseline is unevaluated: the bytecode is only
compiled into FIŘ when the baseline's body is accessed. That's also when the functions of the
closure's inner closures are added to the module, when the baseline's feedback registers are
recorded in the `ModuleBcOriginMap`, and when unsupported bytecode is reported. The baseline has
no fallback.

### Optimizations

Every optimization that used to copy a version into a new one (`CopyBaseline`,
`CreateBestVersion`, `SpeculateDispatch`, `CreateOwnedParameterVersion`,
`CreateBorrowedParameterVersion`, `Unbox`, `StrictifyPromise`) now creates a lazy copy through
[`LazyCopy`](../src/main/java/org/prlprg/fir/opt/LazyCopy.java). The copy's body is the source's,
copied when first accessed, adapted by an optimization-specific `LazyCopy.Adapter` (e.g. `Unbox`
re-boxes the now-unboxed parameters at the entry and unboxes the return value). The fallback does
the same adaptation around a call to the source's signature. A copy of an unevaluated copy is made
from the nearest evaluated ancestor instead, if at most one of the two adapters isn't
`Adapter.NONE` (that one is the copy's): so evaluating it evaluates nothing in between, and its
fallback calls the ancestor directly.

Optimizations don't evaluate versions: `AbstractionOptimization` runs on evaluated versions only,
and the passes that look at a callee's body (`StrictifyPromise`, `StaticClosure`) treat an
unevaluated one conservatively. The one exception is `Inline`, which evaluates a callee once the
call passes every check that doesn't depend on the callee's body, and does so before it starts
inlining (evaluating can run optimizations on the whole module, this version included). No
optimization removes versions, so an unevaluated copy's source is always there to copy.

### Runs and `runId`

A copy is an unoptimized starting point, so something has to optimize it once it's evaluated.
`Optimization#run` is now told the *top-level* optimization of the run it's part of, and every
optimization has a `runId()` that changes when a run of it as the top-level optimization starts or
ends. `LazyCopy` captures both when it creates the copy. When the copy is evaluated:

- If `topLevel.runId()` is unchanged, the run that created the copy is still going, and it
  optimizes the copy like any other evaluated version. Nothing more to do.
- Otherwise, the top-level optimization is run again on the whole module. That optimizes the
  copy, may create more versions, and leaves versions that were already at a fixpoint alone. It
  isn't re-entered if it's already running (a later run is in the middle of changing the code
  that made it evaluate the copy), since that run optimizes the copy too.

The run waits for the module to be [unpinned](#the-interpreter). `Optimization#evaluateAll`
evaluates and optimizes every unevaluated version of a module in one run instead of one per
version.

## The interpreter

`InternalInterpreter` calls an unevaluated version's fallback for the rest of the top-level call
(however many times the version is called), and evaluates the version once that call returns, so
the next top-level call runs its body. Feedback recorded while running a fallback is discarded,
except the call itself and the parameters' (which the version keeps).

This is the order of events in compiled code with a stub threshold of 1 (what the eval tests use):
a stub's calls run the fallback while the compiler evaluates and optimizes the version, and the
next call after that (in the deterministic mode the tests use) runs it compiled. The interpreter can't do the evaluation in the middle of a top-level
call: it runs the IR directly, and evaluating a version optimizes the module, which would change
the instructions under it. So it *pins* the module (`Module#pin()`) for the duration of a
top-level call, and the runs that evaluating a version triggers are deferred
(`Module#changeWhenUnpinned`) until the module is unpinned, deduplicated per optimization. It
never dispatches to a version that's unevaluated at the time of the call other than to run its
fallback; the interpreter's first top-level call thus runs the fallback, and its second the copy,
optimized.

## FIŘ→C

`Fir2CCompiler` compiles an unevaluated version into a **stub**: a C function with the version's
name and signature that first asks the runtime (`Fir_stub_enter`) whether the compiled version has
arrived and calls it if so, and otherwise runs the fallback, compiled into the stub. The stub's
`Fir_Stub` names the module and the stub to the server. An unevaluated baseline is compiled into
the bytecode-running shim as before (which is why it needs no fallback); one with no bytecode is
evaluated. Fallbacks are a new way into that shim from FIŘ code, so it now binds a FIŘ `dots`
argument (a `DOTSXP`, or `NULL`) the way `applyClosure` binds `...` (a `DOTSXP`, or missing),
which the bytecode expects.

The shim's bytecode creates bytecode closures, not FIŘ closures. So a closure guard (`?-`, and
the `ldf` guard) also accepts a closure whose formals and bytecode body are identical to those that
its function was compiled from (`Fir_is_bytecode_closure_of`). The guarded code then calls the
function's versions with the environment of that closure, which does what its bytecode does.

The runtime (`client/rsh/src/fir2c/runtime.c`) doesn't know how to reach the server, so it takes a
`Fir_StubCompiler` from whoever does (`Fir_set_stub_compiler`). Without one, stubs run their
fallbacks forever. A stub counts its calls (`Fir_Stub.calls`), and call N (the
[threshold](#the-threshold)) sends a request for its version; later calls poll for the answer, and
once it's loaded call the compiled version. In `deterministic` mode (for tests) call N+1 waits for
the answer, so that exactly the first N calls run the fallback. A stub whose version is
[redundant](#redundant-versions) runs its fallback from then on and never requests again
(`FIR_STUB_FALLBACK`).

### The compile server

A module is compiled in pieces, tracked by a
[`Fir2CSession`](../src/main/java/org/prlprg/fir2c/Fir2CSession.java): what the client has of the
module (functions, versions, which of them are stubs), and every version's part of its C names.
The names stay valid even as the versions' signatures (which the names are made from) change, and
every name is prefixed by the session's id so that a client's JIT, which remembers where it found
a name, can load more than one module.

#### Several clients

The server serves several clients at the same time. gRPC runs the requests on a thread pool. Each
client process sends a random id (`client` in `FirClosureRequest` and `FirVersionRequest`).
`CompileFirClosure` refuses an empty id (`INVALID_ARGUMENT`). In `FirVersionRequest`, an empty id
is the anonymous client.

- `FirModules` keys each session by the client and the module id. A session records what one
  client has, so two clients never share a session. A module that is registered for the anonymous
  client (as the test JVM does with `FirModules#freshId`, ids `m<n>`) is visible to every client.
  Only the test harness registers such modules. A module of `CompileFirClosure` always has a
  named client, so a stub from an earlier server run never finds another client's module.
- The module id of `CompileFirClosure` is a hash of the request fields (all but `name`, `client`
  and `loaded`): `h` and 16 hex digits (`CompileService#moduleIdBase`). So the id depends only on
  the request, also across server runs.
- `loaded` has the ids of all modules that the client process received, from any server run. The
  server claims them for the client first (`FirModules#claim`). If the client already has the
  id, `FirModules#claimId` appends a counter (`_1`, `_2`, ...). Thus an id is unique for each
  client, and two clients that send the same closure get the same id. If the compile fails,
  `FirModules#release` frees the new id (not the `loaded` ids), so a retry gets it again.
- `CompileService#compileObject` keeps the object files in a cache (Guava, at most 64 MiB, least
  recently used first out). The key is the SHA-256 of the C text, with the C optimization level,
  the runtime variant and the stats flag. The key also has a hash of the path, size and
  modification time of each header of `rsh` and R (`RshCompiler#headersStamp`), so a changed
  header causes a miss. Concurrent misses for one key wait for one compile. The
  same id and a deterministic compiler give the same C text, so the second client gets the object
  file from the cache. A `CompileFirVersion` patch hits only if the client requested the same
  stubs in the same order. The bytecode-to-C `Compile` RPC uses the cache too, except with
  `no_cache`. A `ClearCache` without hashes removes its entries. It doesn't cancel a compile in
  progress, which stores its (valid) object file afterward.
- The Java front end (BC→FIŘ, optimizations, FIŘ→C) runs again for each client, so each client
  gets its own correct session. Only byte-identical C text shares an object file, so a difference
  in the C causes a miss, not a wrong result. For warm benchmark closures at `-O3`, the front end
  takes 10 to 130 ms, and the C compiler takes 80 to 210 ms.
- The exception is a module without stubs (also in the functions it references). No stub can
  request a version of it, so its session never changes. `CompileService` keeps the responses of
  such modules in a second cache (at most 64 MiB). The key is the SHA-256 of the request fields
  (all but `name` and `client`) and the headers' state, not the module id, so two requests never share a
  response by a collision of ids. A client whose claimed id is the unsuffixed one gets the cached
  response. A suffixed id has other C names, so it takes the normal path. The server registers no
  session for a module without stubs, on either path: a stub request for the module answers
  `NOT_FOUND`, which no stub sends.
  Concurrent misses wait for one front end. For a module with stubs, the cache keeps an empty
  entry, and each client compiles its own session. A `ClearCache` without hashes removes the
  entries. It doesn't cancel a front end in progress, which stores its (valid) response afterward.
- All clients share one `GNURSession`. The first `Init` creates it. A later `Init` with a
  different R version only logs a warning: the server has one R installation, and the version is
  only a label.

The server keeps the sessions of the modules its clients run in
[`FirModules`](../src/main/java/org/prlprg/server/FirModules.java), and serves the
`CompileFirVersion` RPC (`proto/routes.proto`): find the session, evaluate the stub's version
(which optimizes it, as above), and compile a *patch* with `Fir2CCompiler#compileStub`. Before
it plans the patch, it also evaluates the versions of the same function that the version calls
statically, and those that they call, and so on: a chain of specialized versions (e.g. a recursive
function's boxed entry, which calls its unboxed copy) is then compiled in one patch, instead of one
request, patch, and re-implementation of the caller per link. The patch
is a C unit with an initializer that the client calls with the patch's constant pool. It defines
the compiled version and makes its stub call it (`Fir_stub_compiled`), and, following the compiled
version's static calls, whatever else the client doesn't have: new functions, new versions (as
stubs if they're unevaluated). It doesn't redefine what the client already has and is up to date
(see below); that's declared `extern` and resolved by the client's JIT against the code it loaded
before. An answer can therefore have no code at all, when an earlier one already brought the
version.

What the client calls a version by (`Fir_ver_call_...`) is an *entry*: a function pointer that
the client's current *implementation* of the version (`Fir_ver_impl_..._<n>`, each with its own
constants and initializer) is assigned to. A stub is the first implementation; a patch assigns the
entry the compiled one. That's also how a version the client already has compiled is *updated*: a
patch reimplements every version the client has whose IR changed since (`Fir2CSession` keeps a
fingerprint of what each implementation was compiled from), as well as every stub whose version
was evaluated since, not just the one the patch was asked for. A version's IR changes after it's
compiled because evaluating another version re-runs the optimizations on the whole module, and
although the other versions were at a fixpoint, the module has changed under them: callees are
now evaluated (so `Inline` can inline them, and `StrictifyPromise` and `StaticClosure` can look
inside them), and versions have been added (so `OptimizeCallee` can retarget calls, and
`ImproveSignatures` narrow types after them).

An entry has a fixed calling convention, but optimizing a version can narrow what it returns (to
an unboxed scalar). An implementation that returns something else than the version's current
entry gives the version a new entry, which calls compiled from then on use, and the older entries
are assigned an adapter that boxes the new implementation's result, for the client's existing
calls (or unboxes it, for an entry that returns an unboxed scalar and an implementation that
doesn't, which happens when a version goes back to its stub, see below). Calls compiled later also convert what an entry returns if the version's return type has
narrowed since without the version being reimplemented (which doesn't happen in practice).

#### Redundant versions

A version is *redundant* if it isn't a baseline and the optimizations didn't change it since it
was evaluated: its [fingerprint](../src/main/java/org/prlprg/fir/ir/abstraction/Abstraction.java)
(a hash of its text) equals the one `LazyBody` records right after computing the body, before the
optimizations run on it (`LazyBody#evaluatedFingerprint()`). Such a version is the version it was
copied from, adapted, which is what its fallback calls and how, so compiling it would only inline
the fallback's call. The server checks this with what it has of the module (`Fir2CCompiler`)
rather than keeping it in the session, so it's always up to date:

- When a stub asks for a redundant version, the patch doesn't define it, and the answer has
  `fallback` set (`FirVersionResponse`). The patch still brings whatever else the client needs
  (other out-of-date versions, stale functions); if there's nothing else, the answer has no code.
  The client puts the stub in `FIR_STUB_FALLBACK`.
- A stub of a redundant version isn't out of date, even though the version is evaluated: its stub
  stays the client's implementation.
- If a version the client has compiled becomes redundant, the next patch reverts it: it assigns the
  version's entries the stub's implementation (`Fir_ver_impl_..._0`, with an unboxing adapter for
  an entry that returns an unboxed scalar), and calls `Fir_stub_fallback`. The session marks the
  version not compiled (`Fir2CSession#revert`). Only a version the client got as a stub can be
  reverted; one it got compiled (evaluated before the client got it) has no stub.
- If a redundant version stops being redundant, the next patch compiles it like any other stub
  whose version was evaluated, and tells the stub (`Fir_stub_compiled`, which every new
  implementation of a version with a stub calls).
- Dispatch keeps redundant versions, so calling one costs one extra call (to the fallback's
  callee).

A function's dispatch function (what dispatch calls and `Fir_call_dynamic` call, and what
identifies the function to `Fir_assume_function`) and its from-R function (what its closures'
bodies call) choose among the versions the function has, so they're fixed trampolines that
forward, through the function's `Fir_FunctionData`, to a generated implementation
(`Fir_fun_dispatch_f_0`, `Fir_fun_from_r_f_0`, ...). A patch regenerates the implementations of
every function whose versions changed since the client's were generated -- versions added or
removed, an entry added, or a signature changed -- and replaces them (`Fir_fun_set_entries`).
Regenerating refers to every version of the function, so the patch also defines the ones the
client doesn't have (as stubs), and dispatch in the client always sees the same versions the
interpreter would. The session also remembers each version's function, because a version the
client has may since have been removed from its function.

### The client

The `rsh` package registers the `Fir_StubCompiler` (`rsh::rsh_fir_connect(address, port,
deterministic, threshold)`, `client/rsh/src/fir_stubs.cpp`). Requests are sent by one worker
thread, one at a time in the order stubs (and the JIT's closures, see
[below](#how-a-closure-gets-into-a-module)) made them; everything else -- loading the object into
the ORC JIT, deserializing the constants, calling the initializer -- happens on the R thread when a
stub polls.
Answers are loaded in the order they were requested, all of them, so that an answer without code
finds its version already loaded (or, with `fallback`, puts the stub on its fallback). `rsh::rsh_fir_drain()` waits for every request to be answered.

## How a closure gets into a module

### The client's tiers

`rsh::rsh_jit_enable(threshold)` replaces GNU-R's compile hook with `rsh_cmpfun`
(`client/rsh/README.md`). GNU-R's JIT calls the hook on the first or second call of a closure
whose body isn't bytecode. `rsh_cmpfun` compiles the closure to bytecode with GNU-R's compiler.
It returns a closure whose body is a *counting body*: bytecode that runs
`.Call(C_rsh_tier, tier)` (`client/rsh/src/fir_stubs.cpp`). GNU-R copies that body onto the
running closure. `tier` is an external pointer to the state, because GNU-R treats bytecode
constants as immutable. The state holds the bytecode, the formals, the baseline's code, the call counter,
the request state, the closure's name, and the optimized body.

With N the threshold, a closure moves through three tiers (`rsh::rsh_jit_tier(f)` returns the
tier):

1. *Interpreted*: calls 1 to N run the bytecode in GNU-R's interpreter.
2. *Baseline*: from call N+1, the closure runs the baseline. With rcp, the baseline is the
   bytecode that rcp compiled with recording (`Fir_bc_baseline_code`, the code that the bytecode
   baselines of a module run, see [bytecode-baseline-feedback.md](bytecode-baseline-feedback.md)).
   rcp compiles a copy of the bytecode, because it replaces the promise and closure bodies in the
   constant pools of the bytecode that it compiles. So the state's bytecode, which the request
   sends, stays bytecode. Without rcp, the baseline is the bytecode.
3. *Optimized*: after call 2N, the client sends a request for the closure on the stub worker
   thread (see [The client](#the-client)). Later calls poll for the answer. In `deterministic`
   mode, call 2N+1 waits for the answer, so the closure runs optimized from call 2N+1. When the
   answer is loaded, the client calls the module's initializer with the module's constant pool.
   Then it sets the closure's body to an `Rsh_CodeTag` external pointer to the module's from-R
   function. GNU-R's evaluator calls that pointer directly, and GNU-R's JIT skips it.

If the client isn't connected (`rsh_fir_connect`), the closure stays in the baseline. If the
server fails, or loading its answer raises an R error, the closure stays in the baseline: the
counting body runs the baseline's code, and doesn't count or ask again.

### The `CompileFirClosure` RPC

The request (`FirClosureRequest`, `proto/messages.proto`) holds:

- `closure`: the closure with its bytecode body and its environment, serialized with R's
  serialization;
- `client`: the client process's id (see [Several clients](#several-clients));
- `loaded`: the ids of the modules that the client received (see
  [Several clients](#several-clients)). The client's worker fills it immediately before it sends
  the request, and adds the id of each answer it receives. The list is process-wide: `fir_connect`
  to another address makes a new `FirStubClient`, and the list stays;
- `name`: the closure's name (the `name` option of `rsh_cmpfun`, else the function's name in the
  call), only for the server's logs and errors. The module's root function is always `closure`
  (`CompileService#ROOT`), so the name doesn't change the module. The log "Compiled closure
  <name> into module <id>" is the only link from a C name to the R name;
- `recording`: the raw recording of the baseline (see
  [bytecode-baseline-feedback.md](bytecode-baseline-feedback.md#the-raw-recording)), absent
  without rcp;
- `threshold`: the client's threshold;
- `cc_opt`: the C compiler's optimization level.

The server (`CompileService#compileFirClosure`) does these steps:

1. It reads the closure with `RDSReader`. If `Init` didn't run, it first makes a `GNURSession`
   for the R at `R_HOME` (or the vendored R).
2. It compiles the closure into a new module with `BC2FirClosureCompiler`. It uses the client's
   bytecode and doesn't recompile it, because the recording's offsets index that bytecode.
3. It translates the recording into feedback for the module (`BcRecordingFeedback`).
4. It runs `Optimizations#jitOptimizations(threshold)` on the module with that feedback. This
   pipeline has no `SpeculateAssume`, because FIŘ→C code cannot deoptimize. It has no
   `SpecializeNonReflectiveEnv`, because the recording has no evidence of reflection. The
   optimizations create lazy versions as usual. For example, `CopyBaseline` creates a copy of the
   baseline. The copy does not speculate on the feedback.
5. It evaluates the function's versions that exist at this point (the copy), because the closure
   is hot. Optimizing the copy runs `SpeculateDispatch`, which creates a version per rank of the
   recorded parameter types (the most frequent type of each parameter, the second most frequent,
   ...). Those versions stay lazy. The from-R dispatch guards them, so the argument types reach
   the code only through these versions.
6. It makes a `Fir2CSession` for the module, with an id from the request (see
   [Several clients](#several-clients)), and compiles the closure's function with
   `Fir2CCompiler#compile`. The copy is compiled. The specialized versions become
   stubs, which the client asks for with `CompileFirVersion`, as above. If the module has stubs,
   it registers the session in `FirModules`.
7. It compiles the C to an object file (or takes it from the cache), and answers (`FirClosureResponse`) with the module's id,
   the object file, the constant pool, and the C names of the function's initializer and from-R
   function.

Before step 1, it claims the module id. If another client got the same request and the module has
no stub, it answers with that client's response and skips the steps (see
[Several clients](#several-clients)).

### The threshold

The client has one threshold (`Fir_jit_threshold`, default 10). `rsh_jit_enable(threshold)` and
`rsh_fir_connect(..., threshold)` set it. The last call wins. The counting body uses it for the
tiers, and a stub requests its version at call N. The client sends it in the request, and the
server gives it to the optimizations. `SpeculateDispatch` and `OptimizeCallee` use it as the
minimum number of hits of a parameter type. `SpecializeLocalPromise` uses it as the minimum number
of calls.

### Known limits

- Without rcp, the baseline records nothing, so the server gets no feedback and doesn't
  speculate. rcp is only in the RCP variant of GNU-R, on Linux x86-64.
- CI has no RCP build, so CI tests the tiers without feedback.
- There is no deoptimization back to the bytecode. If an assumption fails after the closure is
  optimized, R signals an error ("FIŘ deoptimization triggered at pc=... (unsupported)"). Before
  the error, the deopt branch materializes an elided frame and stores into it. So the JIT inserts
  no `SpeculateAssume` assumption. These assumptions and errors remain:
  - The bc2fir `BASEGUARD` assumption fails when the program shadows a base function.
  - The runtime's value-dependent errors can still fire in a type-specialized version. Examples
    are real `:` bounds and integer `sum` overflow.
- The recording has no evidence of reflection, so the JIT pipeline has no
  `SpecializeNonReflectiveEnv`: it would mark an environment non-reflective because no reflection
  was recorded. Then `ElideEnv`, `ElideDeadStore` and `PromoteStaticallyKnownVariables` would
  remove stores that a reflective read (such as `get`) needs.
- The recording also has no `[` results (an inline `x[i]` is `VECSUBSET`, not `CALL`) and no
  subassign growth. So `CompileService` marks the JIT's feedback without subscripts
  (`MockModuleFeedback#markWithoutSubscripts`). Then `OptimizeCallee` calls the generic `[` for a
  non-constant index, and the generic `[<-` and `[[<-` for each subassign. Otherwise the scalar
  `[` and the in-place `[<-` would signal an error for an index below 1 ("x[0] isn't one
  element", a deopt) or a growth ("Subscript index out of bounds", a runtime assertion).
  `JitTieringTest#subscripts` checks this (red only with a recording).
- The from-R dispatch selects a specialized version only for an evaluated argument. A caller that
  passes a variable passes a promise, so it calls the general copy. Also, the recording types a
  parameter only through a plain `GETVAR`. A parameter that the closure reads only as an index
  (`x[k]`) gets no specialized version.
- The server never removes a module from `FirModules`. It also keeps every id that it gave to
  each client (`FirModules#claimId`), except the ids of failed compiles, and the `loaded` ids of
  each request.
- Two clients share an object file or a response only if they send byte-identical requests
  (apart from `name`, `client` and `loaded`). The
  request has the serialized closure with its environment: a closure in the global environment
  shares, but a closure over a local environment shares only if the environment's data is equal.
  The recording must also be equal. Only a module without stubs shares its response; a module with
  stubs runs the front end for each client. `JitTieringTest#sharedByProcesses` checks the
  response with a module without stubs (no recording, as on macOS), and the object file with a
  module with stubs (a recording).
- Two different requests can get the same id base, if their digests start with the same 16 hex
  digits (one in 2^64 per pair). Then the second gets a suffix, as for a repeat.
- A client that connects to a new server keeps its old worker. If an answer of the old server
  arrives after the new worker sent a request, `loaded` in that request misses the answer's id.
- `loaded` grows with each module that the process receives, and every closure request sends it.
- A process that R forks (for example with `parallel::mclapply`) keeps the client id of its
  parent. Two such processes share their sessions, so one of them can get an answer for what only
  the other has.
- `rsh_compile` and the `Compile` RPC (the bytecode-to-C path) still exist, but the JIT doesn't
  use them.

## Tests

- `FirQuery` and `OptimizedFirQuery` are *transient* (`Query#isTransient`): every load recomputes
  the module, since using it evaluates parts of it. Their snapshots are of a separately computed
  copy with the baselines evaluated (`FirQuery`) or the baseline and best version of every function
  evaluated (`OptimizedFirQuery`, which also evaluates the baselines of the functions that adds,
  so the snapshot parses), and are only compared against.
- `ForcedFirQuery` wraps one of them and evaluates everything. The FIŘ→C compile tests
  (`Fir2CTest#test`, `FirAfterOpt2CTest#test`) snapshot the C of the forced module.
- `EvalQuery` runs the *lazy* module instead (`Fir2CQuery#forEval`), with its stubs connected to
  the in-JVM test server (`FirTestServer`), in a second R process that has `rsh` loaded
  (`GNUR#rshInstance`), calling `main` three times with a stub threshold of 1 (fallback, compiled
  version, what it calls compiled). It saves the module as the run left it (`module.fir` next to the output).
  For a `#? benchmark:` example, whose `main` is only the warmup, `main` runs `threshold + 1` times
  instead, and then the benchmark call runs once; its value is saved (`benchValue.rds`) and
  compared like `main`'s (the `noBenchEval` option skips the call).
  `InterpretQuery` does the same for the interpreter. When rcp is available, `EvalQuery`'s R
  process also returns the raw recordings of the module's baselines (`Fir_serialized_feedback`),
  and `EvalQuery` translates them with `BcRecordingFeedback`, the same code that the server uses.
- `JitTieringTest` runs the tiers end to end. An R process with `rsh` enables the JIT with
  threshold 3 and 5, connects to `FirTestServer` in deterministic mode, and calls a closure. The
  test checks the tier after each group of calls, that the closure runs native code, and that the
  server compiles one module for the closure (registered for a named client if it has stubs). Its `sharedByProcesses` method checks
  that two R processes that run the same script share the work: the response cache for a module
  without stubs, else the module id and the object file. Its `reflection` method checks that a closure that
  reflects on its environment (`get`) returns plain R's values in the optimized tier. Its
  `secondServer` method connects one R process to two servers in turn, and checks that an equal
  closure reaches the optimized tier on the second (with `loaded`, it gets a new id). It doesn't use `GNUR#rshInstance`, because enabling
  GNU-R's JIT would change what the eval tests run.
- `StubThresholdTest` runs one example with the stub threshold 2, and checks that the run leaves
  fewer versions evaluated than with threshold 1.
- `FallbackEquivalentVersionTest` checks [redundant versions](#redundant-versions): the answer for
  one says `fallback` and has no patch, a version the optimizations change is compiled, and a
  compiled version that becomes redundant is reverted (and compiled again when it changes).
- `ServerTests#testCompileFirClosure` sends `CompileFirClosure` a recording, and checks the
  versions that the optimizations create from it: a stub for the recorded parameter type, and no
  `assume` in an evaluated version, also after `CompileFirVersion` evaluates the stub. The
  general copy keeps a regular `mkenv`. `testCompileFirClosureSharedByClients` sends the same
  request for two clients at the same time, and checks the shared id, one C compile, and a session
  for each client. `testCompileFirClosureTwice` checks the counter suffix.
  `testCompileFirClosureIndependentOfEarlierCompiles` sends a benchmark closure (GNU-R bytecode),
  then three others, then (after it empties the response cache) the first again for another
  client, which must hit the object cache. `testCompileFirClosureCached`,
  `testCompileFirClosureWithStubsNotCached` and `testCompileFirClosureCachedTwice` check the
  response cache: a hit runs no front end, no client gets a session for the module, a module
  with stubs is never served from it, and a client that already has the id compiles again.
  `testCompileFirClosureFailureReleasesId` checks that a failure releases only the new id.
  `testModuleIdsAcrossServerRuns` checks that another service gives the same id, a suffix for an
  id in `loaded`, and `NOT_FOUND` for a stub of the earlier run. `testCompileFirClosureNeedsClient`
  checks the refusal of an empty client. `testCompileFirClosureIgnoresName` checks that a request
  under another name gets the cached response or object file.
- `ManualFirServer` (test sources) serves one example for running `eval.R` by hand.
- `VersionBenchmark` (a benchmark, not a test) runs a `#? benchmark:` example's call on the lazy
  module through `EvalQuery`'s path, with the client's default threshold (10). It runs the
  example's main until main runs compiled, and then the call `BENCHMARK_VERSION_RUNS` times (30 by
  default). Per function, it counts the versions that the optimizations created, that the server
  evaluated, that the client has compiled, and that are redundant, and the client's requests,
  compiled implementations, stubs, and patches. Its CSV is a histogram of the functions by the
  first three counts. Its log also has a table of every version (with the optimization that
  created it, `LazyBody#creator()`) and the wall time of each run. Its module and patches are
  compiled with `-DFIR_VERSION_STATS`: every compiled version, and every stub's fallback, counts
  its calls (`Fir_stats_version_counter`, read by `Fir_stats_versions_get`). These counters don't
  change the runtime's layouts, so the module runs on the normal `rsh` runtime, and a build
  without the define has no counting code.

Running these tests needs `rsh` installed in the vendored R (`make -C client/rsh install`), and it
must be reinstalled after changing the runtime, which the tests no longer compile in.
