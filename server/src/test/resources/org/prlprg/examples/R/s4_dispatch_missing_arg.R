# S4 dispatch reads GNU-R's `MISSING` mark of a parameter's binding, not its value. So the
# compiled generic must mark an unsupplied parameter, as `applyClosure` does: 1 without a default,
# 2 with one. The method's frame gets the mark too, and `missing` reads it there.
setGeneric("g", function(a, b, ...) standardGeneric("g"))
setMethod("g", signature("numeric", "missing"), function(a, b, ...) if (missing(b)) a + 1 else NA)
setMethod("g", signature("numeric", "numeric"), function(a, b, ...) a + b)
setGeneric("h", function(a, b = 2) standardGeneric("h"))
setMethod("h", signature("numeric", "missing"), function(a, b = 2) if (missing(b)) a * b else NA)
setMethod("h", signature("numeric", "numeric"), function(a, b = 2) a - b)
f <- function(n) c(g(n), g(n, 2), h(n), h(n, 1))
for (i in 1:12) r <- f(i)
r
