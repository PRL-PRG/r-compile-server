#? gcTorture
# `missing(y)` is FALSE after `y` is forced: GNU-R's `forcePromise` clears the promise's
# environment, so `missing` no longer looks up the expression `x`. `f` stores nothing, so its
# optimized version elides its environment, and its promise of `x` gets the enclosing environment,
# where `x` is missing.
mk <- function(x) function(x) g(x)
f <- mk()
g <- function(y) {
  y
  missing(y)
}

# warmup
for (i in 1:12) {
  f(2)
}

f(2)
