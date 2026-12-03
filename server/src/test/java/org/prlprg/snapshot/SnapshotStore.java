package org.prlprg.snapshot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Function;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.opentest4j.TestAbortedException;
import org.prlprg.TestConfig;
import org.prlprg.examples.Example;
import org.prlprg.util.Files;
import org.prlprg.util.Paths;

/// Stores and manages snapshots for every [Example]/[Query] combination, in memory and on disk.
///
/// Memory only holds the snapshots of the last example each thread used: a test uses one example
/// at a time, and the snapshots of every example don't fit. Other snapshots are loaded from disk.
/// Memory is per thread so that a test never gets an object another test is using (a test may
/// modify what it loads, e.g. optimize a module).
///
/// Thread-safe. One thread at a time reads, computes or writes a snapshot on disk, so tests that
/// need the same snapshot at once compute it once.
public class SnapshotStore {
  private final ThreadLocal<Memory> memory = ThreadLocal.withInitial(Memory::new);

  /// The snapshots this run saved to disk. They are loaded even if [TestConfig#IGNORE_SNAPSHOTS]
  /// matches their query, because it only ignores the snapshots of previous runs.
  private final Set<Path> savedThisRun = ConcurrentHashMap.newKeySet();

  /// The lock of each snapshot path that was used, which a thread holds while it reads, computes or
  /// writes the snapshot there. Static because every store uses the same paths.
  ///
  /// A thread that holds a path's lock while it computes the snapshot takes the locks of the
  /// snapshots that one depends on, so this doesn't deadlock as long as the dependencies between
  /// queries have no cycle (a query that depends on itself would also recurse forever).
  private static final ConcurrentHashMap<Path, ReentrantLock> LOCKS = new ConcurrentHashMap<>();

  public SnapshotStore() {}

  /// Compute and check `query`.
  ///
  /// `query` itself is always computed, but its dependencies are cached.
  ///
  /// `query` is then checked by:
  /// - Asserting equality against [Query#oracle(Example, SnapshotStore)], if `query` has one.
  ///   `query` isn't computed twice, so this doesn't test determinism; `DeterminismTest` does, for
  ///   a few queries.
  /// - [Query#verifyExtra(Object, Example, SnapshotStore)].
  /// - If there's a snapshot from a previous run,
  ///   [Query#verifyNoRegression(Object, Object, Example, SnapshotStore)].
  ///
  /// Finally, `query` is saved to disk, *only unless*:
  /// - `example` has the option `dontSaveSnapshots`
  /// - OR [Query#verifyNoRegression(Object, Object, Example, SnapshotStore)] fails, and
  ///   [TestConfig#IGNORE_SNAPSHOTS] is unset.
  /// If other checks (e.g. [Query#verifyExtra(Object, Example, SnapshotStore)]) fail, they are
  /// reported (this call raises an exception) but the snapshot is still saved for debugging.
  ///
  /// Returns the actual computed value (and only returns if it passes verification).
  ///
  /// What's checked and saved is the computed value's [snapshot][Query#snapshot(Object, Example,
  /// SnapshotStore)].
  public <T> T verify(Example example, Query<T> query) {
    var actual = query.compute(example, this);
    var snapshot = query.snapshot(actual, example, this);

    RegressionStatus[] regresses = {RegressionStatus.UNCHECKED};
    Throwable error = null;
    try {
      verifySnapshot(example, query, snapshot, true, null, regresses);
      return actual;
    } catch (Exception | Error e) {
      error = e;
      throw e;
    } finally {
      if (regresses[0] == RegressionStatus.UNCHECKED) {
        assert error != null
            : "didn't get to set regression status but no prior exception was thrown, how did control-flow divert?";
        try {
          verifyNoRegression(example, query, snapshot, regresses);
        } catch (Exception | Error e) {
          error.addSuppressed(e);
        }
      }
      assert regresses[0] != RegressionStatus.UNCHECKED
          : "`verifyNoRegression` didn't set regression status";

      // The two exemptions from the doc comment above. A regression normally suppresses the save,
      // so that the snapshot on disk keeps describing the last known-good run; `IGNORE_SNAPSHOTS`
      // is what says the deviation is intended and `actual` should become the new snapshot.
      var shouldSaveToDisk =
          !example.hasOption("", "dontSaveSnapshots")
              && (regresses[0] == RegressionStatus.NO
                  || TestConfig.IGNORE_SNAPSHOTS.matcher(query.name()).matches());
      if (shouldSaveToDisk) {
        saveToDisk(snapshot, example, query);
      }
    }
  }

  /// Runs every check in [SnapshotStore#verify(Example, Query)] on `actual`.
  ///
  /// Effectively [SnapshotStore#verify(Example, Query)], but uses `actual` in place of
  /// computing `query`, and never saves to disk.
  public <T> void verify(Example example, Query<T> query, T actual) {
    verify(example, query, actual, null);
  }

  /// Same as [#verify(Example, Query, Object)] but provides `context` in the error message.
  public <T> void verify(Example example, Query<T> query, T actual, @Nullable String context) {
    verifySnapshot(
        example,
        query,
        query.snapshot(actual, example, this),
        false,
        context,
        new RegressionStatus[] {RegressionStatus.UNCHECKED});
  }

  /// @param isComputed Whether `actual` was just computed from `query`, as opposed to given by the
  ///     caller.
  private <T> void verifySnapshot(
      Example example,
      Query<T> query,
      T actual,
      boolean isComputed,
      @Nullable String context,
      RegressionStatus[] regresses) {
    try {
      var oracle = oracle(example, query, isComputed ? actual : null);

      query.verifyExtra(actual, example, this);
      verifyNoRegression(example, query, actual, regresses);
      if (oracle != null) {
        query.verifyEqual(oracle, actual, example, this);
      }
    } catch (Exception | Error e) {
      if (context != null) {
        e.addSuppressed(new RuntimeException("Context: " + context));
      }
      throw e;
    }
  }

  /// What to compare `query`'s actual data against: [Query#oracle(Example, SnapshotStore)], or if
  /// it has none, `query` computed.
  ///
  /// If `computed` (the actual data) was just computed, it isn't computed again: then this is
  /// `null`, and `computed` is what later actual data is compared against.
  ///
  /// The oracle is only ever compared against, so it's its snapshot that's cached (which is what
  /// makes it safe to cache even if the query is transient).
  private <T> @Nullable T oracle(Example example, Query<T> query, @Nullable T computed) {
    T oracle = loadFromMemory(true, example, query);
    if (oracle != null) {
      return oracle;
    }

    var independent = query.oracle(example, this);
    if (independent != null) {
      oracle = query.snapshot(independent, example, this);
    }
    if (oracle == null && computed != null) {
      saveToMemory(computed, true, example, query);
      return null;
    }
    if (oracle == null) {
      oracle = query.snapshot(query.compute(example, this), example, this);
    }
    saveToMemory(oracle, true, example, query);
    return oracle;
  }

  private <T> void verifyNoRegression(
      Example example, Query<T> query, T actual, RegressionStatus[] regresses) {
    if (usesSavedSnapshot(example, query)) {
      T oldFromDisk;
      try {
        oldFromDisk = loadFromDisk(example, query);
      } catch (Exception | Error e) {
        regresses[0] = RegressionStatus.NO;
        throw e;
      }
      if (oldFromDisk != null) {
        try {
          query.verifyNoRegression(oldFromDisk, actual, example, this);
        } catch (Exception | Error e) {
          regresses[0] = RegressionStatus.YES;
          throw e;
        }
      }
    }

    regresses[0] = RegressionStatus.NO;
  }

  /// Same as [#verify(Example, Query, Object)] but aborts the test instead of failing.
  ///
  /// For when verification is expected to fail in some cases, and in those cases the rest of
  /// the enclosing test is expected to not necessarily work either (abort != fail).
  public <T> void assumeVerify(Example example, Query<T> query, T actual) {
    assumeVerify(example, query, actual, null);
  }

  /// Same as [#verify(Example, Query, Object, String)] but aborts the test instead of failing.
  ///
  /// For when verification is expected to fail in some cases, and in those cases the rest of
  /// the enclosing test is expected to not necessarily work either (abort != fail).
  public <T> void assumeVerify(
      Example example, Query<T> query, T actual, @Nullable String context) {
    try {
      verify(example, query, actual, context);
    } catch (AssertionError e) {
      throw new TestAbortedException("Verification failed for " + query.name(), e);
    }
  }

  /// Load the snapshot of `query` for `example`, computing if necessary.
  ///
  /// @throws MissingSnapshotException if no snapshot exists and computation failed
  public <T> T load(Example example, Query<T> query) {
    if (query.isTransient()) {
      return compute(example, query);
    }

    // Try to load from memory
    T inMemory = loadFromMemory(false, example, query);
    if (inMemory != null) {
      return inMemory;
    }

    return withLock(
        example,
        query,
        () -> {
          // Try to load from disk. If so, save to memory
          T onDisk = loadFromDisk(example, query);
          if (onDisk != null) {
            saveToMemory(onDisk, false, example, query);
            return onDisk;
          }

          // Try to compute. If so, save to disk and memory
          return computeAndSave(example, query);
        });
  }

  /// [#loadPath(Example, Query)], but returns `null` on failure.
  @SuppressWarnings("CallToPrintStackTrace")
  public <T> @Nullable Path tryLoadPath(Example example, Query<T> query) {
    try {
      return loadPath(example, query);
    } catch (Throwable e) {
      System.err.println("Skipped: " + example.rpath());
      e.printStackTrace();
      return null;
    }
  }

  /// Return the path of the snapshot of `query` for `example`.
  ///
  /// Another thread that loads the same snapshot may rewrite it (e.g. if `query` is transient), so
  /// when that can happen, use [#withPath(Example, Query, Function)].
  ///
  /// @throws TestAbortedException if the example doesn't have a snapshot.
  /// @throws MissingSnapshotException if no snapshot exists and computation failed
  public <T> Path loadPath(Example example, Query<T> query) {
    return withPath(example, query, path -> path);
  }

  /// [#loadPath(Example, Query)], then call `use` with the path while no other thread reads or
  /// writes the snapshot.
  public <T, R> R withPath(Example example, Query<T> query, Function<Path, R> use) {
    if (example.hasOption("", "dontSaveSnapshots")) {
      throw new TestAbortedException("Example has no snapshot");
    }

    var path = snapshotPath(example, query);
    return withLock(
        path,
        () -> {
          if (TestConfig.IGNORE_SNAPSHOTS.matcher(query.name()).matches() && Files.exists(path)) {
            Files.deleteRecursively(path);
          }

          if (query.isTransient() || !isOnDisk(path) || !query.isComplete(path)) {
            computeAndSave(example, query);
          }

          return use.apply(path);
        });
  }

  /// Returns the path where `query`'s data is cached on-disk, without computing
  public Path snapshotPath(Example example, Query<?> query) {
    var path = Path.of("src", "test", "snapshots", example.type(), query.name().replace('.', '/'));
    path = path.resolve(Paths.removingExtension(example.rpath()));
    if (!query.snapshotExtension().isEmpty()) {
      path = Paths.addingExtension(path, query.snapshotExtension());
    }
    return path;
  }

  private <T> T computeAndSave(Example example, Query<T> query) {
    var computed = compute(example, query);
    if (!query.isTransient()) {
      saveToMemory(computed, true, example, query);
    }
    if (!example.hasOption("", "dontSaveSnapshots")) {
      saveToDisk(query.snapshot(computed, example, this), example, query);
    }
    return computed;
  }

  private <T> T compute(Example example, Query<T> query) {
    try {
      var oracle = query.oracle(example, this);
      return oracle != null ? oracle : query.compute(example, this);
    } catch (SkipQueryException e) {
      throw new SkipQueryException(query.name(), e);
    } catch (Exception | Error e) {
      throw new MissingSnapshotException(query.name(), e);
    }
  }

  private <T> @Nullable T loadFromMemory(boolean isOracle, Example example, Query<T> query) {
    var snapshot = memory.get().of(example).get(query);
    if (snapshot == null) {
      return null;
    }

    if (isOracle && !snapshot.isOracle) {
      // May be old
      return null;
    }

    return query.dataClass().cast(snapshot.snapshot);
  }

  private <T> void saveToMemory(T snapshot, boolean isOracle, Example example, Query<T> query) {
    memory.get().of(example).put(query, new SnapshotInMemory<>(snapshot, isOracle));
  }

  private <T> @Nullable T loadFromDisk(Example example, Query<T> query) {
    return withLock(example, query, () -> loadFromDiskLocked(example, query));
  }

  private <T> @Nullable T loadFromDiskLocked(Example example, Query<T> query) {
    var path = snapshotPath(example, query);
    if (TestConfig.IGNORE_SNAPSHOTS.matcher(query.name()).matches()
        && !savedThisRun.contains(path)) {
      return null;
    }
    if (!isOnDisk(path)) {
      return null;
    }

    try {
      return query.deserialize(path, example, this);
    } catch (Exception e) {
      throw new RuntimeException(
          "Failed to load "
              + query.name()
              + " snapshot for "
              + path
              + "\nYou may need to delete it or run with `IGNORE_SNAPSHOTS`",
          e);
    }
  }

  /// Whether `path` holds a snapshot's content: it exists, and it isn't a git LFS pointer (or a
  /// directory with one) that was checked out without being fetched (see `.lfsconfig`). An
  /// un-fetched snapshot is recomputed like a missing one, and the recomputed one overwrites it;
  /// `git status` then lists the snapshots whose content changed.
  private static boolean isOnDisk(Path path) {
    if (!Files.exists(path)) {
      return false;
    }
    try (var files = java.nio.file.Files.walk(path)) {
      return files.filter(Files::isRegularFile).noneMatch(SnapshotStore::isLfsPointer);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static final byte[] LFS_POINTER_HEADER =
      "version https://git-lfs.github.com/spec/v1".getBytes(StandardCharsets.US_ASCII);

  private static boolean isLfsPointer(Path file) {
    try (var in = java.nio.file.Files.newInputStream(file)) {
      return Arrays.equals(in.readNBytes(LFS_POINTER_HEADER.length), LFS_POINTER_HEADER);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  /// Whether a snapshot saved by an earlier run is authoritative for `query`, i.e. worth loading
  /// and comparing `actual` against.
  ///
  /// False when the example opts out of snapshots altogether, and when
  // [TestConfig#IGNORE_SNAPSHOTS]
  /// marks the query as one being deliberately regenerated -- there the old value is about to be
  /// overwritten, so a deviation from it is not a regression.
  private boolean usesSavedSnapshot(Example example, Query<?> query) {
    return !example.hasOption("", "dontSaveSnapshots")
        && !TestConfig.IGNORE_SNAPSHOTS.matcher(query.name()).matches();
  }

  private <T> void saveToDisk(T snapshot, Example example, Query<T> query) {
    withLock(
        example,
        query,
        () -> {
          saveToDiskLocked(snapshot, example, query);
          return null;
        });
  }

  private <T> void saveToDiskLocked(T snapshot, Example example, Query<T> query) {
    var path = snapshotPath(example, query);
    Files.createDirectories(path.getParent());

    try {
      query.serialize(snapshot, path, example, this);
      savedThisRun.add(path);
    } catch (Exception e) {
      // Ensure future loads don't fail because of partially-saved data
      if (Files.exists(path)) {
        Files.deleteRecursively(path);
      }

      throw new RuntimeException("Failed to save " + query.name() + " snapshot for " + path, e);
    }
  }

  private <R> R withLock(Example example, Query<?> query, Supplier<R> body) {
    return withLock(snapshotPath(example, query), body);
  }

  private <R> R withLock(Path path, Supplier<R> body) {
    var lock = LOCKS.computeIfAbsent(path, _ -> new ReentrantLock());
    lock.lock();
    try {
      return body.get();
    } finally {
      lock.unlock();
    }
  }

  /// The snapshots one thread has in memory: those of the last example it used.
  private static final class Memory {
    private @Nullable Example example = null;
    private final HashMap<Query<?>, SnapshotInMemory<?>> snapshots = new HashMap<>();

    /// The snapshots of `example`, forgetting those of another example.
    HashMap<Query<?>, SnapshotInMemory<?>> of(Example example) {
      if (!example.equals(this.example)) {
        snapshots.clear();
        this.example = example;
      }
      return snapshots;
    }
  }

  private record SnapshotInMemory<T>(T snapshot, boolean isOracle) {}

  private enum RegressionStatus {
    YES,
    NO,
    UNCHECKED
  }
}
