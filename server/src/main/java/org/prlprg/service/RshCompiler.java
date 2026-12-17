package org.prlprg.service;

import com.google.common.hash.HashCode;
import com.google.common.hash.Hashing;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.List;
import org.jetbrains.annotations.Unmodifiable;
import org.prlprg.util.Files;
import org.prlprg.util.cc.CCCompilationBuilder;

public class RshCompiler {
  // Make it work whether we run it  from the server directory or from the root of the project
  private static final Path BASE_DIRECTORY =
      Paths.get("").toAbsolutePath().endsWith("server")
          ? Paths.get("").toAbsolutePath().getParent()
          : Paths.get("").toAbsolutePath();
  public static final Path RSH_DIRECTORY = BASE_DIRECTORY.resolve("client/rsh");
  public static final Path R_DIRECTORY = BASE_DIRECTORY.resolve("R");

  // TODO: this is just temporary
  //  what we need is to keep this in the resources, versioned by R version
  //  and upon server instantiation, copy it to some temp directory
  //  and precompile the header file (if needed)
  private static final Path BC2C_RSH_INCLUDE_PATH =
      RSH_DIRECTORY.resolve("src/bc2c").normalize().toAbsolutePath();
  private static final Path FIR2C_RSH_INCLUDE_PATH =
      RSH_DIRECTORY.resolve("src/fir2c").normalize().toAbsolutePath();
  private static final Path R_INCLUDE_PATH =
      R_DIRECTORY.resolve("include").normalize().toAbsolutePath();

  /// Every `.c` in the `fir2c` directory, the same set the `rsh` package's `Makevars` compiles.
  ///
  /// Listed lazily, in a holder class, so that a tree without `client/rsh` only fails when it
  /// actually compiles `fir2c` code, not on the first use of anything in here.
  private static class Fir2CRuntimeSources {
    private static final List<Path> INSTANCE =
        List.copyOf(Files.listDir(FIR2C_RSH_INCLUDE_PATH, "*.c", 1, false, false));
  }

  // TODO: which ones are needed?
  private static final List<String> COMMON_COMPILER_FLAGS =
      List.of(
          "-I" + R_INCLUDE_PATH,
          "-fPIC",
          "-fno-plt",
          "-fexceptions",
          "-fstack-clash-protection",
          // GNU-R rounds each arithmetic operation, so `a * b + c` must not become a fused
          // multiply-add (GCC's default contracts across statements, clang's within one).
          "-ffp-contract=off",
          //          "-fcf-protection",
          "-Wformat",
          "-Werror=format-security",
          "-Wall",
          "-Wno-unused-but-set-variable",
          "-Wno-comment",
          "-Wno-unused-function" // , // (or INLINE)
          // "-DRSH_INLINE"
          );

  private final List<String> compilerFlags;

  public enum RuntimeVariant {
    DIRECT_BC2C,
    FIR2C
  }

  public RshCompiler(List<String> compilerFlags) {
    this.compilerFlags = List.copyOf(compilerFlags);
  }

  /// Runtime sources to compile into a module that is loaded on its own, i.e. with `-DRSH_TESTS`
  /// and without the `rsh` package (which otherwise provides these symbols).
  ///
  /// `bc2c`'s runtime is header-only in that mode, so it needs none. `fir2c`'s isn't: its
  /// implementation lives in a separate translation unit, so without it the module's `Fir_*` calls
  /// would be unresolved at `dyn.load` time. Compiling it in also means the tests exercise the
  /// runtime in the working tree, instead of whichever one the last `R CMD INSTALL` happened to
  /// build.
  public static List<Path> standaloneRuntimeSources(RuntimeVariant variant) {
    return switch (variant) {
      case DIRECT_BC2C -> List.of();
      case FIR2C -> Fir2CRuntimeSources.INSTANCE;
    };
  }

  public static RshCompiler getInstance(int optimizationLevel, RuntimeVariant variant) {
    return getInstance(optimizationLevel, variant, true);
  }

  /// @param debugInfo Whether to emit debug info (`-g`).
  public static RshCompiler getInstance(
      int optimizationLevel, RuntimeVariant variant, boolean debugInfo) {
    var flags = new ArrayList<>(COMMON_COMPILER_FLAGS);

    var rshInclude =
        switch (variant) {
          case DIRECT_BC2C -> BC2C_RSH_INCLUDE_PATH;
          case FIR2C -> FIR2C_RSH_INCLUDE_PATH;
        };
    flags.add("-I" + rshInclude);

    if (optimizationLevel == 0) {
      if (debugInfo) {
        flags.add("-g3");
        flags.add("-ggdb");
      }
      flags.add("-Wno-unused-function");
    } else {
      flags.add("-DNDEBUG");
      if (debugInfo) {
        flags.add("-g");
      }
    }
    flags.add("-O" + optimizationLevel);

    return new RshCompiler(flags);
  }

  /// A hash of the path, size and modification time of every header that compiled code can include
  /// (`rsh`'s and R's). It changes when a header does, e.g. when `rsh` is changed and reinstalled.
  public static HashCode headersStamp() throws IOException {
    var hasher = Hashing.sha256().newHasher();
    for (var directory : List.of(RSH_DIRECTORY.resolve("src"), R_INCLUDE_PATH)) {
      try (var paths = java.nio.file.Files.walk(directory)) {
        for (var path :
            paths
                .filter(p -> p.toString().endsWith(".h") || p.toString().endsWith(".hpp"))
                .sorted()
                .toList()) {
          hasher.putString(path.toString(), StandardCharsets.UTF_8);
          try {
            var attributes = java.nio.file.Files.readAttributes(path, BasicFileAttributes.class);
            hasher.putLong(attributes.size()).putLong(attributes.lastModifiedTime().toMillis());
          } catch (java.nio.file.NoSuchFileException _) {
            // Removed since the walk: the stamp differs, so the object cache misses.
            hasher.putLong(-1);
          }
        }
      }
    }
    return hasher.hash();
  }

  public @Unmodifiable List<String> flags() {
    return compilerFlags;
  }

  public CCCompilationBuilder createBuilder(Path input, Path output) {
    return new CCCompilationBuilder(input, output).flags(compilerFlags);
  }
}
