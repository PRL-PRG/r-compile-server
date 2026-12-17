package org.prlprg.snapshot.fir.interpret;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.intellij.lang.annotations.Language;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.prlprg.bc.BCCompiler;
import org.prlprg.bc.BcOptLevel;
import org.prlprg.bc2fir.BC2FirClosureCompiler;
import org.prlprg.examples.SexpResult;
import org.prlprg.fir.ir.module.Module;
import org.prlprg.session.gnur.GNUR;
import org.prlprg.sexp.CloSXP;
import org.prlprg.sexp.SEXP;
import org.prlprg.sexp.SEXPs;

/// The values of functions with `break`, `next` and `return` in non-tail positions, compiled to
/// FIŘ from GNU-R's bytecode and from [BCCompiler]'s at each level, are GNU-R's.
// Unsupported, so not here: a `return` in a promise (RETURNJMP), a `break` in an operand, and
// `attr(x, <return>)[1] <- 3`.
class BytecodeControlFlowTest {
  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      quoteCharacter = '`',
      textBlock =
          """
          function(n) { s <- 0; for (i in 1:n) { for (j in 1:n) { if (j > i) break; if (j == 2) next; s <- s + j }; if (i > 3) break }; s } | 6
          function(n) { s <- 0; repeat { s <- s + 1; if (s > n) break; next }; s }                         | 4
          function(x) switch(x, a = return(1), b = { y <- 2; y }, 3)                                       | 'a'; 'b'; 'c'
          function(x) { y <- switch(x, a = return(1), b = 2, 3); y + 1 }                                   | 'a'; 'b'; 'c'
          function(x) { y <- c(1, if (x) return(2) else 3); y }                                            | TRUE; FALSE
          function(x) { z <- c(1, 2); z[[if (x > 1) return(5) else 1]] <- 3; z }                           | 1; 2
          function(x) { repeat { if (x) break }; repeat { x <- !x; if (x) break }; x }                     | TRUE
          function(x) { while (TRUE) { while (TRUE) break; break }; x }                                    | 7
          function(x) x && return(1)                                                                       | TRUE; FALSE
          function(n) { s <- 0; for (i in seq_len(n)) s <- s + (if (i %% 2 == 1) 1 else return(s * 10)); s } | 1; 4
          function(n) { s <- 0; for (i in seq_len(n)) { for (j in seq_len(n)) s <- s + c(j, if (j == 3) return(s))[1] }; s } | 2; 4
          function(n) { s <- 0; i <- 0; while (i < n) { i <- i + 1; if (i == 2) next; s <- s + i; if (s > 100) return(-1) }; s } | 5
          function(x) { for (i in 1:3) { x <- x + 1; if (x > 10) return(x) else next; x <- 1000 }; x }     | 1; 9
          function(n) { s <- 0; for (i in seq_len(n)) { if (i > 2) { s <- s + 100; break } else { s <- s + 1; next }; s <- -1 }; s } | 5
          function(x) { y <- list(a = 1); y$a <- if (x) return(0) else 2; y$a }                           | TRUE; FALSE
          function(x) { repeat { if (x > 3) break; x <- x + 1 }; for (k in 1:2) { if (k == 1) next; x <- x * k }; x } | 0; 5
          function(n) { y <- 1 + return(2); y }                                                            | 0
          """)
  void values(@Language("R") String source, String args) {
    var r = GNUR.instance();
    var session = r.getSession();
    var ast = (CloSXP) r.eval("(" + source + ")");
    var closures = new java.util.LinkedHashMap<String, CloSXP>();
    closures.put("GNU-R", (CloSXP) r.eval("compiler::cmpfun(" + source + ")"));
    for (var level : List.of(BcOptLevel.DEFAULT, BcOptLevel.MAX, BcOptLevel.FIR)) {
      var compiler = new BCCompiler(ast, session);
      compiler.setOptimizationLevel(level);
      closures.put(
          level.toString(),
          SEXPs.closure(
              ast.parameters(), SEXPs.bcode(compiler.compile().orElseThrow()), ast.env()));
    }
    for (var arg : args.split(";")) {
      var expected = new SexpResult.Ok((SEXP) r.eval("(" + source + ")(" + arg + ")"));
      closures.forEach(
          (bytecode, closure) -> {
            var module = new Module();
            BC2FirClosureCompiler.compile(session, module, "f", closure, null);
            assertEquals(
                expected,
                new TestInterpreter(module).call("f", (SEXP) r.eval(arg)).result(),
                bytecode + " bytecode, argument " + arg);
          });
    }
  }
}
