package org.prlprg.session;

import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertSame;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.prlprg.session.gnur.GNUR;
import org.prlprg.sexp.CloSXP;
import org.prlprg.sexp.GlobalEnvSXP;
import org.prlprg.sexp.UserEnvSXP;

class PackageDatabaseTest {
  @TempDir Path tempDir;

  /// An environment that refers to itself, through a binding and through a closure, is read as
  /// one object, and so is an environment that two objects share.
  @Test
  void testSelfReferentialEnvironment() throws IOException {
    var filebase = tempDir.resolve("pkg/R/pkg");
    Files.createDirectories(filebase.getParent());
    GNUR.instance()
        .eval(
            """
            e <- new.env(parent = globalenv())
            e$self <- e
            e$g <- local(function() self, e)
            from <- new.env()
            from$f <- local(function() g, e)
            from$h <- local(function() 2, e)
            tools:::makeLazyLoadDB(from, "%s")
            NULL
            """
                .formatted(filebase));

    var bindings = new PackageDatabase(new TestRSession(), tempDir, "pkg").getBindings();

    var env = (UserEnvSXP) ((CloSXP) bindings.get("f")).env();
    assertSame(env, env.getLocal("self").orElseThrow());
    assertSame(env, ((CloSXP) env.getLocal("g").orElseThrow()).env());
    assertSame(env, ((CloSXP) bindings.get("h")).env());
    assertInstanceOf(GlobalEnvSXP.class, env.parent());
  }

  /// A cycle that is read through an outer environment, which an object reaches first.
  @Test
  void testCycleInsideOuterEnvironment() throws IOException {
    var filebase = tempDir.resolve("pkg/R/pkg");
    Files.createDirectories(filebase.getParent());
    GNUR.instance()
        .eval(
            """
            e <- new.env(parent = globalenv())
            e$self <- e
            e$g <- local(function() self, e)
            outer <- new.env(parent = globalenv())
            outer$inner <- e
            from <- new.env()
            from$k <- local(function() inner, outer)
            tools:::makeLazyLoadDB(from, "%s")
            NULL
            """
                .formatted(filebase));

    var bindings = new PackageDatabase(new TestRSession(), tempDir, "pkg").getBindings();

    var outer = (UserEnvSXP) ((CloSXP) bindings.get("k")).env();
    var env = (UserEnvSXP) outer.getLocal("inner").orElseThrow();
    assertSame(env, env.getLocal("self").orElseThrow());
    assertSame(env, ((CloSXP) env.getLocal("g").orElseThrow()).env());
  }
}
