# A call without arguments binds `...` to the missing argument, as GNU-R's `applyClosure` does,
# also in compiled code (whose empty dots value is `NULL`). `missing(...)` and `get("...")` read
# the binding.
f1 <- function(...) missing(...)
f2 <- function(...) nargs()
f3 <- function(...) length(list(...))
f4 <- function(...) tryCatch(..1, error = function(e) conditionMessage(e))
h <- function(x) missing(x)
f5 <- function(...) h(...)
f6 <- function(...) ...length()
f7 <- function(...) is.null(match.call(expand.dots = FALSE)$...)
f8 <- function(...) c(...)
f9 <- function(...) exists("...", inherits = FALSE)
f10 <- function(...) (function(...) missing(...))(...)
f11 <- function(a, ...) missing(...)
f12 <- function(...) tryCatch(typeof(get("...")), error = function(e) conditionMessage(e))
run <- function() list(f1(), f2(), f3(), f4(), f5(), f6(), f7(), f8(), f9(), f10(), f11(1), f12())
#? benchmark: run()
for (i in 1:12) r <- run()
r
