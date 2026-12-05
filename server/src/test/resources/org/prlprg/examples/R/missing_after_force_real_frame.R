#? gcTorture
# `missing(y)` is FALSE after `y` is forced, also when the variable `x` of its expression is
# missing afterwards: GNU-R's `forcePromise` clears the promise's environment. `parent.frame()`
# keeps the frame of `f` real.
f <- function(x) g(x)
g <- function(y) {
  y
  assign("x", quote(expr = ), envir = parent.frame())
  missing(y)
}

# warmup
for (i in 1:12) {
  f(2)
}

f(2)
