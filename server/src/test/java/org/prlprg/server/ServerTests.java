package org.prlprg.server;

import static org.junit.jupiter.api.Assertions.*;

import com.asarkar.grpc.test.GrpcCleanupExtension;
import com.asarkar.grpc.test.Resources;
import com.google.common.collect.ImmutableSet;
import com.google.protobuf.ByteString;
import io.grpc.ManagedChannel;
import io.grpc.Server;
import io.grpc.Status;
import io.grpc.StatusRuntimeException;
import io.grpc.inprocess.InProcessChannelBuilder;
import io.grpc.inprocess.InProcessServerBuilder;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.prlprg.bc.BCCompiler;
import org.prlprg.bc2fir.BC2FirClosureCompiler;
import org.prlprg.bc2fir.BcRecordingFeedback;
import org.prlprg.bc2fir.ModuleBcOriginMap;
import org.prlprg.fir.feedback.MockModuleFeedback;
import org.prlprg.fir.feedback.ModuleFeedback;
import org.prlprg.fir.ir.ParseUtil;
import org.prlprg.fir.ir.expression.Assume;
import org.prlprg.fir.ir.expression.MkEnv;
import org.prlprg.fir.ir.expression.MkEnv.MkEnvType;
import org.prlprg.fir.ir.module.Function;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.fir.ir.type.Type;
import org.prlprg.fir.ir.variable.Variable;
import org.prlprg.fir.opt.LazyCopy;
import org.prlprg.fir.opt.Optimization;
import org.prlprg.fir2c.Fir2CCompiler;
import org.prlprg.fir2c.Fir2CSession;
import org.prlprg.fir2c.Option;
import org.prlprg.parseprint.Printer;
import org.prlprg.rds.RDSWriter;
import org.prlprg.session.gnur.GNUR;
import org.prlprg.sexp.CloSXP;
import org.prlprg.sexp.RawSXP;
import org.prlprg.sexp.SEXP;
import org.prlprg.sexp.SEXPs;
import org.prlprg.sexp.TaggedElem;
import org.prlprg.sexp.VecSXP;

@ExtendWith(GrpcCleanupExtension.class)
public class ServerTests {

  private @Nullable Server server;
  private @Nullable ManagedChannel channel;
  private CompileServiceGrpc.@Nullable CompileServiceBlockingStub blockingStub;

  private final FirModules firModules = new FirModules();
  private final CompileService service = new CompileService(firModules);

  @BeforeEach
  public void setupServer() throws IOException {
    String serverName = InProcessServerBuilder.generateName();
    server =
        InProcessServerBuilder.forName(serverName)
            .directExecutor()
            .addService(service)
            .build()
            .start();

    channel = InProcessChannelBuilder.forName(serverName).directExecutor().build();
    blockingStub = CompileServiceGrpc.newBlockingStub(channel);
  }

  private final List<Runnable> shutdowns = new ArrayList<>();

  @AfterEach
  public void tearDown() {
    assert server != null;
    server.shutdown();
    shutdowns.forEach(Runnable::run);
  }

  @Test
  void testCompile(Resources resources) throws IOException {
    assert server != null;
    resources.register(server, Duration.ofSeconds(3));
    assert channel != null;
    resources.register(channel, Duration.ofSeconds(3));

    // Init compile server
    var initRequest =
        Messages.InitRequest.newBuilder()
            .setRVersion(Messages.Version.newBuilder().setMajor(4).setMinor(3).setPatch(2).build())
            .setRshVersion(Messages.Version.newBuilder().build())
            .setPlatform("amd64")
            .build();
    assert blockingStub != null;
    assertDoesNotThrow(
        () -> {
          Messages.InitResponse initResponse = blockingStub.init(initRequest);
        });

    // Compile identify function
    var function =
        SEXPs.closure(
            SEXPs.list(new TaggedElem("x", SEXPs.symbol("x"))), SEXPs.symbol("x"), SEXPs.EMPTY_ENV);
    var f =
        Messages.Function.newBuilder()
            .setName("testFunc")
            .setBody(RDSWriter.writeByteString(function))
            .build();
    var compileRequest =
        Messages.CompileRequest.newBuilder()
            .setFunction(f)
            .setTier(Messages.Tier.BASELINE)
            .setBcOpt(0)
            .setContext(Messages.Context.newBuilder().build())
            .build();

    final Messages.CompileResponse[] response = new Messages.CompileResponse[1];
    assertDoesNotThrow(
        () -> {
          assert blockingStub != null;
          response[0] = blockingStub.compile(compileRequest);
        });
    assertNotNull(response[0].getCode());
  }

  // TODO: factorize this test and the testCompile above
  @Test
  void testCompileNoCache(Resources resources) throws Exception {
    assert server != null;
    resources.register(server, Duration.ofSeconds(3));
    assert channel != null;
    resources.register(channel, Duration.ofSeconds(3));

    // Init compile server
    var initRequest =
        Messages.InitRequest.newBuilder()
            .setRVersion(Messages.Version.newBuilder().setMajor(4).setMinor(3).setPatch(2).build())
            .setRshVersion(Messages.Version.newBuilder().build())
            .setPlatform("amd64")
            .build();
    assert blockingStub != null;
    assertDoesNotThrow(
        () -> {
          Messages.InitResponse initResponse = blockingStub.init(initRequest);
        });

    // Compile identify function
    var function =
        SEXPs.closure(
            SEXPs.list(new TaggedElem("x", SEXPs.symbol("x"))), SEXPs.symbol("x"), SEXPs.EMPTY_ENV);
    var f =
        Messages.Function.newBuilder()
            .setName("testFunc")
            .setBody(RDSWriter.writeByteString(function))
            .build();
    var compileRequest =
        Messages.CompileRequest.newBuilder()
            .setFunction(f)
            .setTier(Messages.Tier.BASELINE)
            .setBcOpt(0)
            .setNoCache(true)
            .setContext(Messages.Context.newBuilder().build())
            .build();

    final Messages.CompileResponse[] response = new Messages.CompileResponse[1];
    assertDoesNotThrow(
        () -> {
          assert blockingStub != null;
          response[0] = blockingStub.compile(compileRequest);
        });
    assertFalse(response[0].getCode().isEmpty());
  }

  private static Messages.CompileRequest compileRequest(
      long hash, ByteString body, Messages.Tier tier) {
    return Messages.CompileRequest.newBuilder()
        .setFunction(Messages.Function.newBuilder().setName("f").setHash(hash).setBody(body))
        .setTier(tier)
        .build();
  }

  private static ByteString closureBody(String parameter) throws IOException {
    return RDSWriter.writeByteString(
        SEXPs.closure(
            SEXPs.list(new TaggedElem(parameter, SEXPs.symbol(parameter))),
            SEXPs.symbol(parameter),
            SEXPs.EMPTY_ENV));
  }

  /// An `OPTIMIZED` request compiles the bytecode a `BASELINE` request for the same hash cached,
  /// without compiling the body again (here it can't: it's not a closure).
  @Test
  void testCompileOptimizedReusesBaseline() throws IOException {
    assert blockingStub != null;
    var baseline =
        blockingStub.compile(compileRequest(42, closureBody("x"), Messages.Tier.BASELINE));
    assertFalse(baseline.getCode().isEmpty());

    var notAClosure = RDSWriter.writeByteString(SEXPs.integer(1));
    var optimized = blockingStub.compile(compileRequest(42, notAClosure, Messages.Tier.OPTIMIZED));
    assertFalse(optimized.getCode().isEmpty());
    assertTrue(optimized.hasConstants());

    var error =
        assertThrows(
            StatusRuntimeException.class,
            () -> blockingStub.compile(compileRequest(43, notAClosure, Messages.Tier.OPTIMIZED)));
    assertEquals(Status.Code.INTERNAL, error.getStatus().getCode());
    var noBody =
        assertThrows(
            StatusRuntimeException.class,
            () ->
                blockingStub.compile(
                    Messages.CompileRequest.newBuilder()
                        .setFunction(Messages.Function.newBuilder().setName("f"))
                        .build()));
    assertEquals(Status.Code.INVALID_ARGUMENT, noBody.getStatus().getCode());
  }

  /// Clients send `Compile` requests concurrently, for the same functions and for different ones.
  @Test
  void testCompileConcurrently() throws Exception {
    assert blockingStub != null;
    var responses =
        concurrently(
            IntStream.range(0, 16)
                .<Callable<Messages.CompileResponse>>mapToObj(
                    i ->
                        () ->
                            blockingStub.compile(
                                compileRequest(
                                    100 + i % 4,
                                    closureBody("x" + i % 4),
                                    i % 2 == 0 ? Messages.Tier.BASELINE : Messages.Tier.OPTIMIZED)))
                .toList());
    for (var i = 0; i < responses.size(); i++) {
      assertFalse(responses.get(i).getCode().isEmpty(), "response " + i);
      assertEquals(responses.get(i % 8).getCode(), responses.get(i).getCode(), "response " + i);
    }
  }

  /// Run `tasks` on as many threads, and return their results.
  private static <T> List<T> concurrently(List<Callable<T>> tasks) throws Exception {
    try (var pool = Executors.newFixedThreadPool(tasks.size())) {
      var results = new ArrayList<T>();
      for (var future : pool.invokeAll(tasks)) {
        results.add(future.get());
      }
      return results;
    }
  }

  /// A stub's request for its version (see `server/doc/lazy-versions.md`).
  @Test
  void testCompileFirVersion(Resources resources) throws Exception {
    assert server != null;
    resources.register(server, Duration.ofSeconds(3));
    assert channel != null;
    resources.register(channel, Duration.ofSeconds(3));
    assert blockingStub != null;

    var module =
        ParseUtil.parseModule(
            """
            fun main() {
              () -+> V {
                r: V = f< v1(I) --> V >(<int 41>);
                return r;
              }
            }

            fun f(x) {
              (x:*) -+> V {
                v: V = force? x;
                return v;
              }
              (x:v(I)) --> V {
                r: v(I) = `+`< v(I),v(I) --> v(I) >(x, <int 1>);
                return r;
              }
            }
            """);
    var f = Objects.requireNonNull(module.localFunction(Variable.named("f")));
    var source = f.versions().first();
    var noOptimization =
        new Optimization() {
          @Override
          public boolean runWithoutRecording(
              Optimization topLevel, ModuleFeedback feedback, Function function) {
            return false;
          }
        };
    LazyCopy.create(
        noOptimization,
        noOptimization,
        new MockModuleFeedback(module),
        f,
        source,
        List.of(Type.BOXED_INTEGER));
    var session =
        new Fir2CSession(
            firModules.freshId(),
            module,
            GNUR.instance().getSession(),
            null,
            ImmutableSet.of(Option.COMPILE_REFERENCED_FUNCTIONS));
    firModules.register("", session, 0, false);
    Fir2CCompiler.compile(
        session, Objects.requireNonNull(module.localFunction(Variable.named("main"))));
    assertEquals(1, session.stubs().size());

    // A module registered without a client is visible to every client.
    var request =
        Messages.FirVersionRequest.newBuilder()
            .setClient("someone")
            .setModule(session.id())
            .setStub(0)
            .build();
    var redundant = blockingStub.compileFirVersion(request);
    var copy = session.stubs().getFirst();
    assertTrue(copy.isEvaluated());
    assertTrue(
        redundant.getFallback() && !redundant.hasCode(),
        "optimizing changed nothing, so the stub keeps its fallback");

    // Once the version changes (say a later optimization run changes it), it's compiled.
    copy.comments().add(" optimized");
    var response = blockingStub.compileFirVersion(request);
    assertTrue(response.hasCode() && !response.getCode().isEmpty(), "an object file");
    assertTrue(response.hasConstants());
    assertTrue(response.getInit().startsWith("Fir_" + session.id() + "_patch_init_"));
    assertFalse(response.getFallback());

    // Asking again: the client already has the version.
    var again = blockingStub.compileFirVersion(request);
    assertFalse(again.hasCode());
    assertFalse(again.getFallback());

    var unknown =
        assertThrows(
            StatusRuntimeException.class,
            () ->
                blockingStub.compileFirVersion(
                    Messages.FirVersionRequest.newBuilder().setModule("nope").setStub(0).build()));
    assertEquals(Status.Code.NOT_FOUND, unknown.getStatus().getCode());
  }

  /// A closure the client's JIT sends once its bytecode ran often enough, with what the bytecode
  /// recorded: the module is optimized with the recording, so it has a version for the recorded
  /// parameter type, which is a stub until the client calls it. No version assumes anything,
  /// because the compiled code can't deoptimize, and the general copy keeps its environment,
  /// because the recording has no evidence that it isn't reflected on.
  @Test
  void testCompileFirClosure(Resources resources) throws Exception {
    assert server != null;
    resources.register(server, Duration.ofSeconds(3));
    assert channel != null;
    resources.register(channel, Duration.ofSeconds(3));
    assert blockingStub != null;

    var response = compileFirClosure(addOneRequest(), "a");
    var entry =
        Objects.requireNonNull(firModules.get("a", response.getModule()), "module registered");
    assertFalse(response.getCode().isEmpty(), "an object file");
    assertEquals("Fir_" + response.getModule() + "_fun_init_closure", response.getInit());
    assertEquals("Fir_" + response.getModule() + "_fun_from_r_closure", response.getFromR());

    // `CopyBaseline`'s copy is evaluated, and there is a version for the recorded parameter type,
    // which is a stub until the client calls it.
    var session = entry.session();
    var function =
        Objects.requireNonNull(session.module().localFunction(Variable.named(CompileService.ROOT)));
    assertTrue(
        function.versions().stream().anyMatch(v -> v != function.baseline() && v.isEvaluated()),
        () -> "the baseline's copy must be compiled, not a stub: " + function.versions());
    var specialized =
        function.versions().stream()
            .filter(v -> Printer.toString(v.signature()).equals("v1(R) -+> V"))
            .findFirst()
            .orElseThrow(
                () ->
                    new AssertionError(
                        "no version for the recorded parameter type: " + function.versions()));
    assertFalse(specialized.isEvaluated(), "the specialized version must be unevaluated");
    assertEquals(List.of(specialized), session.stubs(), "the specialized version is the only stub");
    assertNoEvaluatedAssume(function);
    var general =
        function.versions().stream()
            .filter(
                v ->
                    v != function.baseline()
                        && v.isEvaluated()
                        && v.signature()
                            .parameterTypes()
                            .equals(function.baseline().signature().parameterTypes()))
            .findFirst()
            .orElseThrow(() -> new AssertionError("no general copy: " + function.versions()));
    var envTypes =
        general
            .streamCfgs()
            .flatMap(cfg -> cfg.bbs().stream())
            .flatMap(bb -> bb.statements().stream())
            .flatMap(
                stmt ->
                    stmt.expression() instanceof MkEnv(var type) ? Stream.of(type) : Stream.of())
            .toList();
    assertEquals(
        List.of(MkEnvType.REGULAR),
        envTypes,
        "the general copy must keep a regular environment:\n" + function);

    // When the client calls the stub, the specialized version is evaluated.
    blockingStub.compileFirVersion(
        Messages.FirVersionRequest.newBuilder()
            .setClient("a")
            .setModule(session.id())
            .setStub(0)
            .build());
    assertTrue(specialized.isEvaluated());
    assertNoEvaluatedAssume(function);
  }

  /// The request of a client's JIT for `addOne <- function(x) x + 1`, whose `x` was a real scalar
  /// in all 10 recorded calls.
  private static Messages.FirClosureRequest addOneRequest() throws IOException {
    var R = GNUR.instance();
    var source = (CloSXP) R.eval("function(x) x + 1");
    var bc =
        new BCCompiler(source, R.getSession())
            .compile()
            .orElseThrow(() -> new AssertionError("example didn't compile"));
    var closure = SEXPs.closure(source.parameters(), SEXPs.bcode(bc), source.env());

    // The offset the JIT records `x`'s `GETVAR` under, from a throwaway compile of the closure.
    var bytecodes = new ModuleBcOriginMap();
    var throwaway = new Module();
    var baseline =
        BC2FirClosureCompiler.compile(R.getSession(), throwaway, "addOne", closure, bytecodes)
            .baseline();
    var offsets =
        BcRecordingFeedback.feedbackOffsets(
            baseline, Objects.requireNonNull(bytecodes.get("addOne")));
    assertEquals(1, offsets.size(), "only `x`'s `GETVAR` is recorded: " + offsets);
    var offset = offsets.firstEntry().getKey();
    var register = offsets.firstEntry().getValue();

    // `x` was a real scalar in all 10 calls.
    var recording =
        recording(
            10,
            group(List.of(), List.of(), List.of(), "taken", "not_taken"),
            group(List.of(offset), List.of(10), List.of(1 << 28), "counters", "types"),
            SEXPs.vec(SEXPs.integer(), SEXPs.integer(), SEXPs.vec())
                .withNames(List.of("bcids", "counters", "callees")));
    var feedbackText =
        BcRecordingFeedback.print(
            throwaway, bytecodes, List.of(new BcRecordingFeedback.Recording("addOne", recording)));
    assertEquals(
        """
        feedback {
          addOne< %s > = 10x
          [
            reg %s :v1(R) (10x)
            reg x :v1(R)[v1(R) 10x] (10x)
          ]
        }"""
            .formatted(Printer.toString(baseline.signature()), register),
        feedbackText);

    return Messages.FirClosureRequest.newBuilder()
        .setClosure(RDSWriter.writeByteString(closure))
        .setName("addOne")
        .setRecording(RDSWriter.writeByteString(recording))
        .setThreshold(3)
        .setCcOpt(0)
        .build();
  }

  /// Two clients that send the same closure at the same time get the same module id, and one C
  /// compile. Each has its own session, which its stub requests evaluate.
  @Test
  void testCompileFirClosureSharedByClients() throws Exception {
    assert blockingStub != null;
    var request = addOneRequest();
    var before = service.objectCacheStats();
    var clients = List.of("a", "b");
    var responses =
        concurrently(
            clients.stream()
                .<Callable<Messages.FirClosureResponse>>map(
                    client ->
                        () ->
                            blockingStub.compileFirClosure(
                                request.toBuilder().setClient(client).build()))
                .toList());
    var module = responses.getFirst().getModule();
    assertEquals(module, responses.getLast().getModule());
    assertEquals(responses.getFirst().getCode(), responses.getLast().getCode());
    var stats = service.objectCacheStats().minus(before);
    assertEquals(2, stats.requestCount(), stats::toString);
    assertEquals(1, stats.loadCount(), stats::toString);

    var sessions =
        clients.stream()
            .map(client -> Objects.requireNonNull(firModules.get(client, module)).session())
            .toList();
    assertNotSame(sessions.getFirst(), sessions.getLast());
    for (var i = 0; i < clients.size(); i++) {
      assertFalse(sessions.get(i).stubs().getFirst().isEvaluated());
      var version =
          blockingStub.compileFirVersion(
              Messages.FirVersionRequest.newBuilder()
                  .setClient(clients.get(i))
                  .setModule(module)
                  .setStub(0)
                  .build());
      assertTrue(version.hasCode());
      assertTrue(sessions.get(i).stubs().getFirst().isEvaluated());
    }

    var unknown =
        assertThrows(
            StatusRuntimeException.class,
            () ->
                blockingStub.compileFirVersion(
                    Messages.FirVersionRequest.newBuilder()
                        .setClient("c")
                        .setModule(module)
                        .setStub(0)
                        .build()));
    assertEquals(Status.Code.NOT_FOUND, unknown.getStatus().getCode());
  }

  /// The closure's name doesn't change the module: a second client that sends the closure under
  /// another name gets the cached response (without stubs) or object file (with stubs).
  @Test
  void testCompileFirClosureIgnoresName() throws Exception {
    for (var request :
        List.of(addOneRequest().toBuilder().clearRecording().build(), addOneRequest())) {
      var frontEnds = service.frontEnds();
      var first = compileFirClosure(request, "a");
      var loads = service.objectCacheStats().loadCount();
      var second = compileFirClosure(request.toBuilder().setName("other").build(), "b");
      assertEquals(first, second);
      assertEquals(loads, service.objectCacheStats().loadCount(), "no second C compile");
      assertEquals(frontEnds + (request.hasRecording() ? 2 : 1), service.frontEnds());
    }
  }

  /// A request's result doesn't depend on what the server compiled before: a closure that other
  /// clients' closures were compiled between gets the same module id and object file.
  @Test
  void testCompileFirClosureIndependentOfEarlierCompiles() throws Exception {
    assert blockingStub != null;
    var d = benchmarkRequest("bench_shootout_spectralnorm.R", "spectralnorm", true);
    var first = blockingStub.compileFirClosure(d.toBuilder().setClient("x").build());
    var loads = service.objectCacheStats().loadCount();

    for (var other :
        List.of(
            benchmarkRequest("bench_awf_mandelbrot.R", "mandelbrot", true),
            benchmarkRequest("bench_scalar_fib_rec.R", "run", true),
            benchmarkRequest("bench_shootout_nbody.R", "execute", true))) {
      blockingStub.compileFirClosure(other.toBuilder().setClient(other.getName()).build());
    }
    assertTrue(service.objectCacheStats().loadCount() > loads);

    loads = service.objectCacheStats().loadCount();
    service.clearClosureCache();
    var again = blockingStub.compileFirClosure(d.toBuilder().setClient("y").build());
    assertEquals(first.getModule(), again.getModule());
    assertEquals(loads, service.objectCacheStats().loadCount(), "the object file of `x`'s request");
  }

  /// The request a client's JIT sends for the function `name` of a benchmark example: GNU-R's
  /// bytecode if `bytecode` (else an AST body, which the server compiles with [BCCompiler]),
  /// serialized by R like the client does, in the global environment, without a recording.
  private static Messages.FirClosureRequest benchmarkRequest(
      String example, String name, boolean bytecode) throws IOException {
    var source = Files.readString(Path.of("src/test/resources/org/prlprg/examples/R/" + example));
    var definitions = source.substring(0, source.indexOf("#? benchmark:"));
    var closure =
        (RawSXP)
            GNUR.instance()
                .eval(
                    """
                    local({
                      %s
                      f <- %s
                      # `environment<-` drops the bytecode, so compile after it.
                      environment(f) <- globalenv()
                      if (%3$s) f <- compiler::cmpfun(f)
                      stopifnot((typeof(.Internal(bodyCode(f))) == "bytecode") == %3$s)
                      serialize(f, NULL, xdr = TRUE, version = 2)
                    })"""
                        .formatted(definitions, name, bytecode ? "TRUE" : "FALSE"));
    return Messages.FirClosureRequest.newBuilder()
        .setClosure(ByteString.copyFrom(closure.data()))
        .setName(name)
        .setThreshold(10)
        .setCcOpt(3)
        .build();
  }

  /// A client that sends the same closure again gets a new module: it already has the first.
  @Test
  void testCompileFirClosureTwice() throws Exception {
    assert blockingStub != null;
    var request = addOneRequest().toBuilder().setClient("a").build();
    var first = blockingStub.compileFirClosure(request).getModule();
    var second = blockingStub.compileFirClosure(request).getModule();
    assertEquals(first + "_1", second);
  }

  private static void assertNoEvaluatedAssume(Function function) {
    var assumes =
        function.versions().stream()
            .filter(v -> v.isEvaluated())
            .flatMap(v -> v.streamCfgs())
            .flatMap(cfg -> cfg.bbs().stream())
            .flatMap(bb -> bb.statements().stream())
            .filter(stmt -> stmt.expression() instanceof Assume)
            .toList();
    assertEquals(List.of(), assumes, "no evaluated version may assume:\n" + function);
  }

  private static VecSXP recording(int calls, SEXP branch, SEXP varCall, SEXP fun) {
    return (VecSXP)
        SEXPs.vec(SEXPs.integer(calls), branch, varCall, fun)
            .withNames(List.of("calls", "branch", "var_call", "fun"));
  }

  private static SEXP group(
      List<Integer> bcids, List<Integer> first, List<Integer> second, String... names) {
    return SEXPs.vec(SEXPs.integer(bcids), SEXPs.integer(first), SEXPs.integer(second))
        .withNames(List.of("bcids", names[0], names[1]));
  }

  @Test
  void testInit(Resources resources) throws Exception {
    assert server != null;
    resources.register(server, Duration.ofSeconds(3));
    assert channel != null;
    resources.register(channel, Duration.ofSeconds(3));

    var initRequest =
        Messages.InitRequest.newBuilder()
            .setRVersion(Messages.Version.newBuilder().setMajor(4).setMinor(3).setPatch(2).build())
            .setRshVersion(Messages.Version.newBuilder().build())
            .setPlatform("amd64")
            .build();
    assertDoesNotThrow(
        () -> {
          assert blockingStub != null;
          Messages.InitResponse response = blockingStub.init(initRequest);
        });
  }

  /// A module without stubs runs the front end once: concurrent and later clients get the same
  /// response. No client gets a session, since no stub can ask for a version. A `ClearCache`
  /// without hashes empties the cache.
  @Test
  void testCompileFirClosureCached() throws Exception {
    assert blockingStub != null;
    var request = addOneRequest().toBuilder().clearRecording().build();
    var frontEnds = service.frontEnds();
    var responses =
        concurrently(
            List.of("a", "b").stream()
                .<Callable<Messages.FirClosureResponse>>map(
                    client ->
                        () ->
                            blockingStub.compileFirClosure(
                                request.toBuilder().setClient(client).build()))
                .toList());
    assertEquals(responses.getFirst(), responses.getLast());
    assertEquals(frontEnds + 1, service.frontEnds());
    // Only a module with stubs is registered.
    assertEquals(Set.of(), firModules.keys(), "the module must have no stub");

    assertEquals(responses.getFirst(), compileFirClosure(request, "c"));
    assertEquals(frontEnds + 1, service.frontEnds());

    blockingStub.clearCache(Messages.ClearCacheRequest.getDefaultInstance());
    compileFirClosure(request, "d");
    assertEquals(frontEnds + 2, service.frontEnds());
  }

  /// A module with stubs is never served from the cache: each client gets its own session.
  @Test
  void testCompileFirClosureWithStubsNotCached() throws Exception {
    var request = addOneRequest();
    var frontEnds = service.frontEnds();
    for (var client : List.of("a", "b")) {
      var module = compileFirClosure(request, client).getModule();
      var entry = Objects.requireNonNull(firModules.get(client, module));
      assertFalse(entry.session().stubs().isEmpty(), "the module must have a stub");
    }
    assertEquals(frontEnds + 2, service.frontEnds());
  }

  /// A client that already has the id of a module without stubs gets a fresh compile, under a new
  /// id. Another client that sends the request two times, under other names, gets both responses
  /// from the cache.
  @Test
  void testCompileFirClosureCachedTwice() throws Exception {
    var request = addOneRequest().toBuilder().clearRecording().build();
    var frontEnds = service.frontEnds();
    var first = compileFirClosure(request, "a");
    var second = compileFirClosure(request, "a");
    assertEquals(first.getModule() + "_1", second.getModule());
    assertEquals(frontEnds + 2, service.frontEnds());

    assertEquals(first, compileFirClosure(request.toBuilder().setName("p").build(), "b"));
    assertEquals(second, compileFirClosure(request.toBuilder().setName("q").build(), "b"));
    assertEquals(frontEnds + 2, service.frontEnds());
  }

  /// A failed compile releases the id it claimed, so a retry gets the same id.
  @Test
  void testCompileFirClosureFailureReleasesId() throws Exception {
    assert blockingStub != null;
    var request =
        Messages.FirClosureRequest.newBuilder()
            .setClosure(RDSWriter.writeByteString(SEXPs.integer(1)))
            .setName("notAClosure")
            .setClient("a")
            .addLoaded("x")
            .build();
    var error =
        assertThrows(StatusRuntimeException.class, () -> blockingStub.compileFirClosure(request));
    assertEquals(Status.Code.INTERNAL, error.getStatus().getCode());
    var base = CompileService.moduleIdBase(CompileService.requestDigest(request));
    assertEquals(base, firModules.claimId("a", base));
    assertEquals("x_1", firModules.claimId("a", "x"), "the loaded id stays claimed");
  }

  /// A module id depends only on the request, so another server run gives the same id. A client
  /// that sends the id in `loaded` gets a new one, and a stub of the earlier run's module isn't
  /// found.
  @Test
  void testModuleIdsAcrossServerRuns() throws Exception {
    var request = addOneRequest();
    var id = compileFirClosure(request, "a").getModule();
    assertEquals(
        id,
        blockingStub(new CompileService()).compileFirClosure(withClient(request, "a")).getModule());

    var restarted = blockingStub(new CompileService());
    var again =
        restarted.compileFirClosure(withClient(request, "a").toBuilder().addLoaded(id).build());
    assertEquals(id + "_1", again.getModule());
    var stale =
        assertThrows(
            StatusRuntimeException.class,
            () ->
                restarted.compileFirVersion(
                    Messages.FirVersionRequest.newBuilder()
                        .setClient("a")
                        .setModule(id)
                        .setStub(0)
                        .build()));
    assertEquals(Status.Code.NOT_FOUND, stale.getStatus().getCode());
  }

  /// A closure request without a client is refused: the anonymous client's modules are visible to
  /// every client.
  @Test
  void testCompileFirClosureNeedsClient() throws Exception {
    assert blockingStub != null;
    var error =
        assertThrows(
            StatusRuntimeException.class, () -> blockingStub.compileFirClosure(addOneRequest()));
    assertEquals(Status.Code.INVALID_ARGUMENT, error.getStatus().getCode());
  }

  /// A stub of a new in-process server for `service`, which [#tearDown] shuts down.
  private CompileServiceGrpc.CompileServiceBlockingStub blockingStub(CompileService service)
      throws IOException {
    var name = InProcessServerBuilder.generateName();
    var server =
        InProcessServerBuilder.forName(name).directExecutor().addService(service).build().start();
    var channel = InProcessChannelBuilder.forName(name).directExecutor().build();
    shutdowns.add(server::shutdown);
    shutdowns.add(channel::shutdown);
    return CompileServiceGrpc.newBlockingStub(channel);
  }

  private static Messages.FirClosureRequest withClient(
      Messages.FirClosureRequest request, String client) {
    return request.toBuilder().setClient(client).build();
  }

  private Messages.FirClosureResponse compileFirClosure(
      Messages.FirClosureRequest request, String client) {
    assert blockingStub != null;
    return blockingStub.compileFirClosure(withClient(request, client));
  }

  /// GNU-R's bytecode doesn't count the value of `break` or `return` on its stack, so the code
  /// after one (fannkuch has both) has a short stack.
  @Test
  void testCompileFirClosureGnurBytecodeAfterBreakAndReturn() throws Exception {
    assert blockingStub != null;
    var response =
        compileFirClosure(
            benchmarkRequest("bench_shootout_fannkuchredux.R", "fannkuch", true), "a");
    assertFalse(response.getModule().isEmpty());
  }

  /// A closure without bytecode, which the server compiles with [BCCompiler], whose code after a
  /// `break` or `return` is the same as GNU-R's.
  @Test
  void testCompileFirClosureJavaBytecodeAfterBreakAndReturn() throws Exception {
    assert blockingStub != null;
    for (var other :
        List.of(
            benchmarkRequest("bench_awf_mandelbrot.R", "mandelbrot", false),
            benchmarkRequest("bench_scalar_fib_rec.R", "run", false),
            benchmarkRequest("bench_shootout_nbody.R", "execute", false))) {
      compileFirClosure(other, "a");
    }
    var response =
        compileFirClosure(
            benchmarkRequest("bench_shootout_fannkuchredux.R", "fannkuch", false), "a");
    assertFalse(response.getModule().isEmpty());
  }
}
