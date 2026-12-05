#? crashes("reflective access to a forced promise")
# `r$x` is only defined on an unforced promise.
fun main() {
  () -+> v1(I) {
    mkenv;
    r0: v(I) = v(I)[0, 1, 2];
    st x = r0;
    r1: p(v1(I) -) = prom<v1(I) ->{
      return <int 42>;
    };
    r2: v1(I) = f%< p(v1(I) +) -+> v1(I) >(r1);
    r3: v(I)o = v(I)[3, 4, 5];
    r1$x = r3;
    popenv;
    return r2;
  }
}

fun f(r) {
  (r:p(v1(I) +)) -+> v1(I) {
    r1: v1(I) = force r;
    return r1;
  }
}
