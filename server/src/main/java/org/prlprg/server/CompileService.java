package org.prlprg.server;

import com.google.common.cache.Cache;
import com.google.common.cache.CacheBuilder;
import com.google.common.cache.CacheStats;
import com.google.common.collect.ImmutableSet;
import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import com.google.common.util.concurrent.UncheckedExecutionException;
import com.google.protobuf.ByteString;
import io.grpc.Status;
import io.grpc.stub.ServerCallStreamObserver;
import io.grpc.stub.StreamObserver;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.logging.Level;
import java.util.logging.Logger;
import org.jspecify.annotations.Nullable;
import org.prlprg.RVersion;
import org.prlprg.bc.BCCompiler;
import org.prlprg.bc.Bc;
import org.prlprg.bc.BcOptLevel;
import org.prlprg.bc2c.BC2CCompiler;
import org.prlprg.bc2fir.BC2FirClosureCompiler;
import org.prlprg.bc2fir.BcRecordingFeedback;
import org.prlprg.bc2fir.ModuleBcOriginMap;
import org.prlprg.fir.feedback.MockModuleFeedback;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.fir.opt.Optimizations;
import org.prlprg.fir2c.Fir2CCompiler;
import org.prlprg.fir2c.Fir2CSession;
import org.prlprg.fir2c.Option;
import org.prlprg.gen2c.CUnit;
import org.prlprg.gen2c.CompiledModule;
import org.prlprg.rds.RDSReader;
import org.prlprg.rds.RDSWriter;
import org.prlprg.service.NativeClosure;
import org.prlprg.service.RshCompiler;
import org.prlprg.service.RshCompiler.RuntimeVariant;
import org.prlprg.session.GNURSession;
import org.prlprg.sexp.CloSXP;
import org.prlprg.sexp.SEXPs;
import org.prlprg.sexp.VecSXP;
import org.prlprg.util.Pair;
import org.prlprg.util.Triple;
import org.prlprg.util.cc.CCompilationException;

class CompileService extends CompileServiceGrpc.CompileServiceImplBase {
  private static final Logger logger = Logger.getLogger(CompileServer.class.getName());

  private @Nullable GNURSession session = null;

  private final FirModules firModules;

  // Caches of the `Compile` RPC, shared by all clients. The bytecode cache keeps its serialization
  // too. Keys are (hash, bcOpt) and (hash, bcOpt, ccOpt).
  private final Map<Pair<Long, BcOptLevel>, Pair<Bc, ByteString>> bcCache =
      new ConcurrentHashMap<>();
  private final Map<Triple<Long, BcOptLevel, Integer>, NativeClosure> nativeCache =
      new ConcurrentHashMap<>();

  /// Object files by the C they're compiled from, shared by all clients. Two clients that send the
  /// same closure get the same C, since the module id is derived from the request
  /// ([#moduleIdBase]) and the compiler is deterministic.
  private final Cache<ObjectKey, byte[]> objects =
      CacheBuilder.newBuilder()
          .maximumWeight(OBJECT_CACHE_BYTES)
          .weigher((ObjectKey _, byte[] code) -> code.length)
          .recordStats()
          .build();

  private static final long OBJECT_CACHE_BYTES = 64L << 20;

  /// Responses of `CompileFirClosure` whose module has no stub, shared by all clients. Such a
  /// module's session never changes, since no stub can request a version, so a client that claims
  /// the same id gets the same response. The value is empty for a module with stubs: each client
  /// then compiles its own.
  private final Cache<ClosureKey, Optional<Messages.FirClosureResponse>> closures =
      CacheBuilder.newBuilder()
          .maximumWeight(CLOSURE_CACHE_BYTES)
          .weigher(
              (ClosureKey _, Optional<Messages.FirClosureResponse> response) ->
                  64 + response.map(Messages.FirClosureResponse::getSerializedSize).orElse(0))
          .recordStats()
          .build();

  private static final long CLOSURE_CACHE_BYTES = 64L << 20;

  /// What a `CompileFirClosure` response is compiled from: the request's [#requestDigest] and the
  /// state of the headers.
  private record ClosureKey(HashCode request, HashCode headers) {}

  /// How many times the front end compiled a closure for `CompileFirClosure`.
  private final AtomicInteger frontEnds = new AtomicInteger();

  /// What an object file is compiled from: the hash of the C, the state of the headers it can
  /// include ([RshCompiler#headersStamp()]), and the compiler options.
  private record ObjectKey(
      HashCode code, HashCode headers, int ccOpt, RuntimeVariant variant, boolean versionStats) {}

  CompileService() {
    this(new FirModules());
  }

  CompileService(FirModules firModules) {
    this.firModules = firModules;
  }

  /// The FIŘ modules whose stubs' requests this serves.
  FirModules firModules() {
    return firModules;
  }

  /// The statistics of the object file cache.
  CacheStats objectCacheStats() {
    return objects.stats();
  }

  /// The statistics of the cache of `CompileFirClosure` responses.
  CacheStats closureCacheStats() {
    return closures.stats();
  }

  /// How many times the front end compiled a closure for `CompileFirClosure`.
  int frontEnds() {
    return frontEnds.get();
  }

  /// Empty the cache of `CompileFirClosure` responses.
  void clearClosureCache() {
    closures.invalidateAll();
  }

  private static String genSymbol(Messages.Function function) {
    // the hash is uint64 (unsigned ) but java does not have unsigned numbers and store it as a long
    // We first need to convert it to a string and interpret it as an unsigned number
    // Java uses 2's complement
    return "gen_" + Long.toUnsignedString(function.getHash());
  }

  // Testing externally: grpcurl -plaintext -d '{"function":{"name": "testFunc"}}' 0.0.0.0:8980
  // CompileService.Compile
  @Override
  public void compile(
      Messages.CompileRequest request,
      StreamObserver<Messages.CompileResponse> plainResponseObserver) {

    ServerCallStreamObserver<Messages.CompileResponse> responseObserver =
        (ServerCallStreamObserver<Messages.CompileResponse>) plainResponseObserver;
    responseObserver.setCompression("gzip"); // Or for all responses? In that case, we just need to
    // add an interceptor.

    // Parse the request
    Messages.Function function = request.getFunction();
    Messages.Tier tier = request.getTier(); // Default is optimized
    if (tier == Messages.Tier.UNRECOGNIZED) {
      tier = Messages.Tier.OPTIMIZED;
    }
    var bcOpt = request.hasBcOpt() ? BcOptLevel.fromValue(request.getBcOpt()) : BcOptLevel.DEFAULT;
    var ccOpt = request.hasCcOpt() ? request.getCcOpt() : 2;
    Messages.Context context = request.getContext(); // null if not provided

    logger.info(
        "Received request to compile function "
            + function.getName()
            + " with hash "
            + Long.toUnsignedString(function.getHash())
            + " at tier "
            + tier
            + " with bytecode level "
            + (request.hasBcOpt() ? bcOpt : "default 2")
            + " and native optimization level "
            + (request.hasCcOpt() ? ccOpt : "default 2")
            + " Serialized size = "
            + request.getSerializedSize());

    if (request.getNoCache()) {
      logger.info("This closure will not be cached and no lookups in the cache will be performed.");
    }

    if (!function.hasBody()) {
      // TODO: send a request to the client to get the body
      responseObserver.onError(
          Status.INVALID_ARGUMENT
              .withDescription("No body sent with the request for function " + function.getName())
              .asRuntimeException());
      return;
    }

    Messages.CompileResponse response;
    try {
      response = compile(function, tier, bcOpt, ccOpt, !request.getNoCache());
    } catch (Exception e) {
      logger.log(Level.WARNING, "Failed to compile function " + function.getName(), e);
      var msg = String.valueOf(e.getMessage());
      responseObserver.onError(
          Status.INTERNAL
              .withDescription(
                  "Cannot compile function "
                      + function.getName()
                      + " at tier "
                      + tier
                      + "; "
                      // gRPC has a max header size of 8KB
                      + msg.substring(0, Math.min(msg.length(), 7000)))
              .asRuntimeException());
      return;
    }

    responseObserver.onNext(response);
    logger.info("Response size : " + response.getSerializedSize());
    responseObserver.onCompleted();
  }

  /// Compile `function` to bytecode (`BASELINE`) or to native code (`OPTIMIZED`), from the caches
  /// if `useCache`.
  private Messages.CompileResponse compile(
      Messages.Function function, Messages.Tier tier, BcOptLevel bcOpt, int ccOpt, boolean useCache)
      throws Exception {
    var response = Messages.CompileResponse.newBuilder().setTier(tier).setHash(function.getHash());
    if (tier != Messages.Tier.OPTIMIZED) {
      var bc = bytecode(function, bcOpt, useCache);
      // Without bytecode, the code field stays empty.
      return bc == null ? response.build() : response.setCode(bc.second()).build();
    }

    var nativeKey = Triple.of(function.getHash(), bcOpt, ccOpt);
    var cached = useCache ? nativeCache.get(nativeKey) : null;
    if (cached == null) {
      var bc = bytecode(function, bcOpt, useCache);
      if (bc == null) {
        throw new IllegalArgumentException("The function has no bytecode to compile");
      }
      // Name should be fully decided by the client?
      var name = genSymbol(function);
      var module = BC2CCompiler.compile(bc.first(), name, false);
      var code =
          useCache
              ? compileObject(module.code(), "bc2c", ccOpt, RuntimeVariant.DIRECT_BC2C, false)
              : compileObject(
                  module.code().toString(), "bc2c", ccOpt, RuntimeVariant.DIRECT_BC2C, false);
      cached =
          new NativeClosure(
              ByteString.copyFrom(code), name, RDSWriter.writeByteString(module.constantPool()));
      if (useCache) {
        nativeCache.put(nativeKey, cached);
      }
    } else {
      logger.info("Found " + function.getName() + " in native cache. No recompilation.");
    }
    return response.setCode(cached.code()).setConstants(cached.constantPool()).build();
  }

  /// `function`'s bytecode and its serialization, from the cache if `useCache`, or `null` if it
  /// has none.
  private @Nullable Pair<Bc, ByteString> bytecode(
      Messages.Function function, BcOptLevel bcOpt, boolean useCache) throws IOException {
    var key = Pair.of(function.getHash(), bcOpt);
    var cached = useCache ? bcCache.get(key) : null;
    if (cached != null) {
      logger.info("Found " + function.getName() + " in bytecode cache. No recompilation.");
      return cached;
    }
    var bc = compileBcClosure(function.getBody(), bcOpt);
    if (bc.isEmpty()) {
      logger.warning("Empty bytecode for function " + function.getName() + ". Not caching.");
      return null;
    }
    cached = Pair.of(bc.get(), RDSWriter.writeByteString(SEXPs.bcode(bc.get())));
    if (useCache) {
      bcCache.put(key, cached);
    }
    return cached;
  }

  /// Compile the version a stub stands for (see `server/doc/lazy-versions.md`).
  ///
  /// Requests for the same module are served one at a time: compiling a version changes the
  /// module, and what the client has of it.
  @Override
  public void compileFirVersion(
      Messages.FirVersionRequest request,
      StreamObserver<Messages.FirVersionResponse> responseObserver) {
    var entry = firModules.get(request.getClient(), request.getModule());
    if (entry == null) {
      responseObserver.onError(
          Status.NOT_FOUND
              .withDescription(
                  "No FIR module registered as " + request.getModule() + " for this client")
              .asRuntimeException());
      return;
    }

    logger.info(
        "Received request to compile stub "
            + request.getStub()
            + " of FIR module "
            + request.getModule());

    var response = Messages.FirVersionResponse.newBuilder();
    try {
      var session = entry.session();
      Fir2CCompiler.StubAnswer answer;
      synchronized (session) {
        answer = Fir2CCompiler.compileStub(session, request.getStub());
      }

      response.setFallback(answer.fallback());
      var patch = answer.patch();
      if (patch != null) {
        response.setCode(
            ByteString.copyFrom(
                compileObject(
                    patch.code(),
                    "fir_patch",
                    entry.ccOpt(),
                    RuntimeVariant.FIR2C,
                    entry.versionStats())));
        response.setConstants(RDSWriter.writeByteString(patch.constantPool()));
        response.setInit(patch.init());
      }
    } catch (Exception e) {
      logger.log(Level.WARNING, "Failed to compile FIR version", e);
      var msg = String.valueOf(e.getMessage());
      responseObserver.onError(
          Status.INTERNAL
              .withDescription(
                  "Cannot compile stub "
                      + request.getStub()
                      + " of FIR module "
                      + request.getModule()
                      + "; "
                      // gRPC has a max header size of 8KB
                      + msg.substring(0, Math.min(msg.length(), 7000)))
              .asRuntimeException());
      return;
    }

    responseObserver.onNext(response.build());
    responseObserver.onCompleted();
  }

  /// Compile a closure that ran its bytecode often enough into a new FIŘ module, optimized with
  /// what the bytecode recorded, and answer with the module's first piece (see
  /// `server/doc/lazy-versions.md`).
  @Override
  public void compileFirClosure(
      Messages.FirClosureRequest request,
      StreamObserver<Messages.FirClosureResponse> responseObserver) {
    // The anonymous client's modules are visible to every client (see `FirModules#get`).
    if (request.getClient().isEmpty()) {
      responseObserver.onError(
          Status.INVALID_ARGUMENT
              .withDescription("CompileFirClosure needs a client")
              .asRuntimeException());
      return;
    }
    logger.info(
        "Received request to compile closure "
            + request.getName()
            + " to FIR"
            + (request.hasRecording() ? " with a recording" : ""));

    Messages.FirClosureResponse response;
    try {
      response = compileFirClosure(request);
    } catch (Exception e) {
      logger.log(Level.WARNING, "Failed to compile closure to FIR", e);
      var msg = String.valueOf(e.getMessage());
      responseObserver.onError(
          Status.INTERNAL
              .withDescription(
                  "Cannot compile closure "
                      + request.getName()
                      + " to FIR; "
                      // gRPC has a max header size of 8KB
                      + msg.substring(0, Math.min(msg.length(), 7000)))
              .asRuntimeException());
      return;
    }

    responseObserver.onNext(response);
    responseObserver.onCompleted();
  }

  /// Compile `code` into an object file, and return its contents, which may come from the cache.
  ///
  /// @param versionStats Whether to compile with `-DFIR_VERSION_STATS` (see [FirModules.Entry]).
  private byte[] compileObject(
      CUnit code, String prefix, int ccOpt, RuntimeVariant variant, boolean versionStats)
      throws Exception {
    var text = code.toString();
    var key =
        new ObjectKey(
            Hashing.sha256().hashString(text, StandardCharsets.UTF_8),
            RshCompiler.headersStamp(),
            ccOpt,
            variant,
            versionStats);
    return get(objects, key, () -> compileObject(text, prefix, ccOpt, variant, versionStats));
  }

  /// `cache`'s value for `key`, which `loader` computes if absent, with the loader's exception
  /// unwrapped (for example to keep the C compiler's error text).
  private static <K, V> V get(Cache<K, V> cache, K key, Callable<V> loader) throws Exception {
    try {
      return cache.get(key, loader);
    } catch (ExecutionException | UncheckedExecutionException e) {
      throw e.getCause() instanceof Exception cause ? cause : e;
    }
  }

  private static byte[] compileObject(
      String code, String prefix, int ccOpt, RuntimeVariant variant, boolean versionStats)
      throws IOException, InterruptedException, CCompilationException {
    var inputFile = Files.createTempFile(prefix, ".c");
    try {
      var outputFile = Files.createTempFile(prefix, ".o");
      try {
        Files.writeString(inputFile, code);
        var builder = RshCompiler.getInstance(ccOpt, variant).createBuilder(inputFile, outputFile);
        if (versionStats) {
          builder.flag("-DFIR_VERSION_STATS");
        }
        builder.flag("-c").compile();
        return Files.readAllBytes(outputFile);
      } finally {
        Files.deleteIfExists(outputFile);
      }
    } finally {
      Files.deleteIfExists(inputFile);
    }
  }

  /// A hash of the fields of `request` that the module's code depends on: all but `name`, `client`
  /// and `loaded`.
  static HashCode requestDigest(Messages.FirClosureRequest request) {
    var hasher = Hashing.sha256().newHasher();
    for (var bytes : List.of(request.getClosure(), request.getRecording())) {
      hasher.putInt(bytes.size()).putBytes(bytes.asReadOnlyByteBuffer());
    }
    return hasher
        .putBoolean(request.hasRecording())
        .putInt(request.getThreshold())
        .putInt(request.getCcOpt())
        .hash();
  }

  /// The id of the module for the request with `digest`, before [FirModules#claimId] makes it
  /// unique for the client.
  static String moduleIdBase(HashCode digest) {
    // Not `m`, which starts the ids of `FirModules#freshId`.
    return "h" + digest.toString().substring(0, 16);
  }

  /// Claim the module id for `request`, and answer from [#closures] if possible, else compile.
  private Messages.FirClosureResponse compileFirClosure(Messages.FirClosureRequest request)
      throws Exception {
    var digest = requestDigest(request);
    var base = moduleIdBase(digest);
    // The client has these ids from earlier server runs too.
    firModules.claim(request.getClient(), request.getLoadedList());
    var id = firModules.claimId(request.getClient(), base);
    try {
      // A suffixed id gives other C names, so only the base id's response is shared.
      if (!id.equals(base)) {
        return compileFirClosure(request, id).response();
      }
      var own = new AtomicReference<Messages.FirClosureResponse>();
      var cached =
          get(
              closures,
              new ClosureKey(digest, RshCompiler.headersStamp()),
              () -> {
                var compiled = compileFirClosure(request, id);
                own.set(compiled.response());
                return compiled.hasStubs() ? Optional.empty() : Optional.of(compiled.response());
              });
      if (own.get() != null) {
        return own.get();
      }
      if (cached.isPresent()) {
        logger.info("Found closure " + request.getName() + " in the closure cache");
        return cached.get();
      }
      return compileFirClosure(request, id).response();
    } catch (Throwable e) {
      // The client got nothing, so a retry gets the same id.
      firModules.release(request.getClient(), id);
      throw e;
    }
  }

  /// The name of the root function of every `CompileFirClosure` module, so that the closure's name
  /// doesn't change the module.
  static final String ROOT = "closure";

  /// A response of `CompileFirClosure`, and whether its module has stubs.
  private record CompiledClosure(Messages.FirClosureResponse response, boolean hasStubs) {}

  /// Run the front end and the C compiler for `request`, and register the module as `id` if it has
  /// stubs. A module without stubs needs no session: no stub can ask for a version of it.
  private CompiledClosure compileFirClosure(Messages.FirClosureRequest request, String id)
      throws Exception {
    frontEnds.incrementAndGet();
    var rSession = session();
    if (!(RDSReader.readByteString(rSession, request.getClosure()) instanceof CloSXP closure)) {
      throw new IllegalArgumentException("Not a closure");
    }
    // The client's bytecode, not recompiled: the recording's offsets index it.
    var module = new Module();
    var bytecodes = new ModuleBcOriginMap();
    var function = BC2FirClosureCompiler.compile(rSession, module, ROOT, closure, bytecodes);

    var recording =
        request.hasRecording()
            ? BcRecordingFeedback.translate(
                module,
                bytecodes,
                List.of(
                    new BcRecordingFeedback.Recording(
                        ROOT, (VecSXP) RDSReader.readByteString(rSession, request.getRecording()))))
            : null;
    var feedback = recording == null ? new MockModuleFeedback(module) : recording;
    // The JIT records neither `[` results nor subassign growth.
    feedback.markWithoutSubscripts();
    Optimizations.jitOptimizations(request.getThreshold()).run(feedback, module);
    // The closure is hot, so its versions that exist now (the baseline's copy) are compiled, not
    // stubs. Evaluating them optimizes them, which creates the versions that specialize on the
    // feedback; those start as stubs.
    for (var version : List.copyOf(function.versions())) {
      if (version != function.baseline()) {
        version.body();
      }
    }

    var fir2cSession =
        new Fir2CSession(
            id, module, rSession, bytecodes, ImmutableSet.of(Option.COMPILE_REFERENCED_FUNCTIONS));
    CompiledModule compiled;
    synchronized (fir2cSession) {
      compiled = Fir2CCompiler.compile(fir2cSession, function);
    }

    var code =
        compileObject(
            compiled.code(), "fir_closure", request.getCcOpt(), RuntimeVariant.FIR2C, false);

    var response =
        Messages.FirClosureResponse.newBuilder()
            .setModule(fir2cSession.id())
            .setCode(ByteString.copyFrom(code))
            .setConstants(RDSWriter.writeByteString(compiled.constantPool()))
            .setInit(Fir2CCompiler.functionInitCName(fir2cSession, function))
            .setFromR(Fir2CCompiler.functionFromRCName(fir2cSession, function))
            .build();
    var stubs = fir2cSession.stubs().size();
    if (stubs > 0) {
      firModules.register(request.getClient(), fir2cSession, request.getCcOpt(), false);
    }
    logger.info(
        "Compiled closure "
            + request.getName()
            + " into module "
            + id
            + " with "
            + stubs
            + " stubs");
    return new CompiledClosure(response, stubs > 0);
  }

  @Override
  public void init(
      Messages.InitRequest request, StreamObserver<Messages.InitResponse> responseObserver) {

    // Parse the request
    Messages.Version rshVersion = request.getRshVersion();
    Messages.Version RVersion = request.getRVersion();
    String platform = request.getPlatform();

    var packages = request.getPackageHashList();

    logger.info(
        "Received init request with R version "
            + RVersion
            + "and Rsh version "
            + rshVersion
            + " and platform "
            + platform);
    logger.info("Received package hashes: " + packages);

    // TODO: Lookup to see if we have this version of R installed or not.
    // The server has one R installation, which every client shares, so the version is only a label
    // (the base namespace's version, which R ignores when it reads a namespace).
    var version = convertVersion(RVersion);
    synchronized (this) {
      if (session == null) {
        session = newSession(version);
      } else if (!session.rVersion().equals(version)) {
        logger.warning(
            "A client has R " + version + ", but the session is for R " + session.rVersion());
      }
    }

    // TODO: Look into our cache if we have the packages.
    // Request the packages for those we do not have hashes for.

    responseObserver.onNext(Messages.InitResponse.newBuilder().build());
    responseObserver.onCompleted();
  }

  @Override
  public void clearCache(
      Messages.ClearCacheRequest request,
      StreamObserver<Messages.ClearCacheResponse> responseObserver) {
    logger.info("Clearing cache");

    var hashes = request.getHashesList();
    // If no specific hashes, we clean the entire cache
    if (hashes.isEmpty()) {
      bcCache.clear();
      nativeCache.clear();
      objects.invalidateAll();
      clearClosureCache();
    } else {
      for (var hash : hashes) {
        logger.info("Clearing cache entry for hash " + hash);
        bcCache.entrySet().removeIf(entry -> entry.getKey().first().equals(hash));
        nativeCache.entrySet().removeIf(entry -> entry.getKey().first().equals(hash));
      }
    }
    responseObserver.onNext(Messages.ClearCacheResponse.newBuilder().build());
    responseObserver.onCompleted();
  }

  /// The R session, which the first [#init] creates, or one for the latest R version if none ran.
  private synchronized GNURSession session() {
    if (session == null) {
      session = newSession(RVersion.LATEST_AWARE);
    }
    return session;
  }

  /// A session for the R at `R_HOME`, or the vendored R if it's unset.
  private static GNURSession newSession(RVersion version) {
    // TODO: detect where R is installed
    var rHomeEnv = System.getenv("R_HOME");
    var rHomePath = rHomeEnv == null ? RshCompiler.R_DIRECTORY : Path.of(rHomeEnv);
    if (logger.isLoggable(Level.FINE)) {
      logger.fine("Creating an R session using R from `" + rHomePath.toAbsolutePath() + "'");
    }
    return new GNURSession(version, rHomePath, rHomePath.resolve("library"));
  }

  private RVersion convertVersion(Messages.Version version) {
    return new RVersion(version.getMajor(), version.getMinor(), version.getPatch());
  }

  private Optional<Bc> compileBcClosure(ByteString body, BcOptLevel optimizationLevel)
      throws IOException {
    if (!(RDSReader.readByteString(session(), body) instanceof CloSXP closure)) {
      throw new IllegalArgumentException("Not a closure");
    }
    var compiler = new BCCompiler(closure, session());
    compiler.setOptimizationLevel(optimizationLevel);
    return compiler.compile();
  }
}
