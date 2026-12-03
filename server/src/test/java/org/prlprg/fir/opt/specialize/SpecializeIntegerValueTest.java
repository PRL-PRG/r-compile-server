package org.prlprg.fir.opt.specialize;

import static org.junit.jupiter.api.Assertions.*;

import org.junit.jupiter.api.Test;
import org.prlprg.fir.ir.ParseUtil;
import org.prlprg.fir.opt.AbstractionOptimization;
import org.prlprg.fir.opt.AbstractionOptimizationUnitTest;
import org.prlprg.fir.opt.Specialize;
import org.prlprg.parseprint.Printer;

class SpecializeIntegerValueTest implements AbstractionOptimizationUnitTest {
  @Override
  public AbstractionOptimization optimization() {
    return new Specialize(new SpecializeIntegerValue());
  }

  @Test
  void integerValue_coercedWithIntToReal() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            (rv:v(R), i:v1(I), x:v1(I)) --> V {
              r: V = `[<-`< v(R),v1(I),v1(I),miss -~> V >(rv, i, x, <missing>);
              return r;
            }
            """);

    assertTrue(run(abstraction), "optimization should report a change");

    var printed = Printer.toString(abstraction);
    assertTrue(
        printed.contains("intToReal< v1(I) --> v1(R) >(x)"),
        "the coercion should keep the value's representation; printed:\n" + printed);
    assertTrue(
        printed.contains("`[<-`< v(R),v1(I),v1(R),miss -~> v(R)f >"),
        "the call should take a boxed real value; printed:\n" + printed);
  }

  @Test
  void integerValueConstant_coercedInPlace() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            (rv:v(R), i:v1(I)) --> V {
              r: V = `[[<-`< v(R),v1(I),v1(I),miss -~> V >(rv, i, <int 3>, <missing>);
              return r;
            }
            """);

    assertTrue(run(abstraction), "optimization should report a change");

    var printed = Printer.toString(abstraction);
    assertFalse(printed.contains("intToReal"), "a constant needs no call; printed:\n" + printed);
    assertTrue(
        printed.contains("`[[<-`< v(R),v1(I),v1(R),miss -~> v(R)f >(rv, i, <real 3.0>, <missing>)"),
        "the constant should be coerced in place; printed:\n" + printed);
  }

  @Test
  void integerVector_unchanged() {
    var abstraction =
        ParseUtil.parseAbstraction(
            """
            (iv:v(I), i:v1(I), x:v1(I)) --> V {
              r: V = `[<-`< v(I),v1(I),v1(I),miss -~> V >(iv, i, x, <missing>);
              return r;
            }
            """);

    assertFalse(run(abstraction), "an integer vector takes an integer value as is");
  }
}
