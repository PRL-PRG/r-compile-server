package org.prlprg.session;

import static org.prlprg.service.RshCompiler.R_DIRECTORY;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.prlprg.RVersion;
import org.prlprg.session.gnur.GNUR;

public class GNURSessionTest {
  private static final Path RDir = R_DIRECTORY;
  // TODO: rather create a temporary library directory for the tests?
  private static final Path libDir = R_DIRECTORY.resolve("library");

  /// Package these tests load to exercise [GNURSession#loadPackage]. `make setup-gnur` installs it
  /// into [#libDir]; nothing else in the repository uses it.
  private static final String PKG = "yaml";

  @TempDir Path tempDir;

  static {
    System.out.println(new java.io.File("").getAbsolutePath());
  }

  /// The version of [#PKG] actually installed in [#libDir].
  ///
  /// Read rather than pinned: neither `make setup-gnur` nor
  /// [GNURSession#loadPackage]'s own fallback install asks CRAN for a specific version, so a
  /// literal here turns into a spurious "Version mismatch" failure the next time CRAN publishes a
  /// release (it did -- the pinned 2.3.10 against an installed 2.3.12). [#testVersionMismatch]
  /// still covers the mismatch path, with a version that cannot exist.
  private static String installedPkgVersion() throws IOException {
    var description = libDir.resolve(PKG).resolve("DESCRIPTION");
    if (!Files.isRegularFile(description)) {
      throw new IllegalStateException(
          "`" + PKG + "` is not installed in " + libDir + "; run `make setup-gnur`");
    }
    return new DESCRIPTION(description).getVersion();
  }

  @Test
  public void testReadPackageDatabase() throws IOException {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, libDir);
    var version = installedPkgVersion();

    session.loadPackage(PKG, version);

    var ns = session.getNamespace(PKG, version);

    Assertions.assertFalse(ns.bindings().isEmpty());
  }

  /// `methods` refers to the namespace of `datasets`, which has no R code and no package database.
  @Test
  public void testLoadPackageWithoutRCode() throws IOException {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, libDir);
    var version = new DESCRIPTION(libDir.resolve("methods").resolve("DESCRIPTION")).getVersion();

    session.loadPackage("methods", version);

    Assertions.assertFalse(session.getNamespace("methods", version).bindings().isEmpty());
  }

  /// A load that fails leaves no namespace, so a later `getNamespace` loads the package again.
  @Test
  public void testFailedLoadIsRetried() throws IOException {
    var pkgDir = tempDir.resolve("broken");
    Files.createDirectories(pkgDir.resolve("R"));
    Files.writeString(pkgDir.resolve("DESCRIPTION"), "Package: broken\nVersion: 1.0\n");
    Files.writeString(pkgDir.resolve("R/broken"), "");
    Files.writeString(pkgDir.resolve("R/broken.rdx"), "not a package database");
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, tempDir);

    Assertions.assertThrows(RuntimeException.class, () -> session.getNamespace("broken", "1.0"));
    Assertions.assertThrows(RuntimeException.class, () -> session.getNamespace("broken", "1.0"));

    GNUR.instance()
        .eval(
            """
            from <- new.env()
            from$f <- function() 1
            tools:::makeLazyLoadDB(from, "%s")
            NULL
            """
                .formatted(pkgDir.resolve("R/broken")));
    Assertions.assertTrue(session.getNamespace("broken", "1.0").getLocal("f").isPresent());
  }

  /// A package without an `R/<name>` file has no R code and an empty namespace; one with the file
  /// and without its package database is a broken install, and fails to load.
  @Test
  public void testPackageWithoutCodeFile() throws IOException {
    for (var name : new String[] {"nocode", "nordx"}) {
      Files.createDirectories(tempDir.resolve(name).resolve("R"));
      Files.writeString(
          tempDir.resolve(name).resolve("DESCRIPTION"), "Package: " + name + "\nVersion: 1.0\n");
    }
    Files.writeString(tempDir.resolve("nordx/R/nordx"), "");
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, tempDir);

    Assertions.assertTrue(session.getNamespace("nocode", "1.0").bindings().isEmpty());
    Assertions.assertThrows(RuntimeException.class, () -> session.getNamespace("nordx", "1.0"));
  }

  /// A package loads when a package that one of its objects refers to fails to load. That object
  /// isn't bound, and the failed package isn't registered, so a later request tries it again.
  @Test
  public void testFailedDependency() throws IOException {
    for (var name : new String[] {"refa", "refb"}) {
      Files.createDirectories(tempDir.resolve(name).resolve("R"));
      Files.writeString(
          tempDir.resolve(name).resolve("DESCRIPTION"), "Package: " + name + "\nVersion: 1.0\n");
      Files.writeString(tempDir.resolve(name).resolve("R").resolve(name), "");
    }
    Files.writeString(tempDir.resolve("refb/R/refb.rdx"), "not a package database");
    GNUR.instance()
        .eval(
            """
            ns <- new.env()
            ns$.__NAMESPACE__. <- new.env()
            ns$.__NAMESPACE__.$spec <- c(name = "refb", version = "1.0")
            from <- new.env()
            from$f <- local(function() 1, ns)
            from$g <- local(function() 2, globalenv())
            tools:::makeLazyLoadDB(from, "%s")
            NULL
            """
                .formatted(tempDir.resolve("refa/R/refa")));
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, tempDir);

    var refa = session.getNamespace("refa", "1.0");

    Assertions.assertTrue(refa.getLocal("g").isPresent());
    Assertions.assertFalse(refa.getLocal("f").isPresent());
    Assertions.assertThrows(PackageLoadException.class, () -> session.getNamespace("refb", "1.0"));
  }

  /// An environment `e1` fails to read (it refers to a package that fails to load) after `e2`,
  /// which refers to `e1`, was read (a lazy-load database binds them in alphabetical order). A
  // later object that refers to `e2` only reads `e2` again, so
  // it
  /// fails too, and doesn't get `e2` with an unfilled `e1`.
  @Test
  public void testFailedEnvironmentRead() throws IOException {
    for (var name : new String[] {"refc", "refd"}) {
      Files.createDirectories(tempDir.resolve(name).resolve("R"));
      Files.writeString(
          tempDir.resolve(name).resolve("DESCRIPTION"), "Package: " + name + "\nVersion: 1.0\n");
      Files.writeString(tempDir.resolve(name).resolve("R").resolve(name), "");
    }
    Files.writeString(tempDir.resolve("refd/R/refd.rdx"), "not a package database");
    GNUR.instance()
        .eval(
            """
            ns <- new.env()
            ns$.__NAMESPACE__. <- new.env()
            ns$.__NAMESPACE__.$spec <- c(name = "refd", version = "1.0")
            e1 <- new.env(parent = globalenv())
            e2 <- new.env(parent = globalenv())
            e1$a_inner <- e2
            e1$z_f <- local(function() 1, ns)
            e2$outer <- e1
            from <- new.env()
            from$h <- local(function() 1, e1)
            from$k <- local(function() 2, e2)
            tools:::makeLazyLoadDB(from, "%s")
            NULL
            """
                .formatted(tempDir.resolve("refc/R/refc")));
    var db =
        new PackageDatabase(new GNURSession(RVersion.LATEST_AWARE, RDir, tempDir), tempDir, "refc");

    Assertions.assertThrows(PackageLoadException.class, () -> db.getObject("h"));
    Assertions.assertThrows(PackageLoadException.class, () -> db.getObject("k"));
  }

  @Test
  public void testLoadBase() throws IOException {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, null);
    session.loadBase();

    Assertions.assertFalse(session.baseNamespace().isEmpty());
  }

  @Test
  public void testVersionMismatch() {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, libDir);

    Assertions.assertThrows(
        RuntimeException.class,
        () -> {
          session.loadPackage(PKG, "1.0.0");
        });
  }

  @Test
  public void testLoadNonInstalledPackage() throws IOException, InterruptedException {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, libDir);

    // Assuming "nonexistentpkg" is not installed
    Assertions.assertThrows(
        RuntimeException.class,
        () -> {
          session.loadPackage("nonexistentpkg", "1.0.0");
        });
  }

  @Test
  public void testRetrieveNamespaceAfterLoadingPackage() throws IOException {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, libDir);
    var version = installedPkgVersion();

    session.loadPackage(PKG, version);

    var ns = session.getNamespace(PKG, version);

    Assertions.assertNotNull(ns);
  }

  @Test
  public void testMissingDescriptionFile() {
    var session = new GNURSession(RVersion.LATEST_AWARE, RDir, libDir);

    // Assuming "pkgwithnomissingdesc" has no DESCRIPTION file
    Assertions.assertThrows(
        RuntimeException.class,
        () -> {
          session.loadPackage("pkgwithnomissingdesc", "1.0.0");
        });
  }
}
