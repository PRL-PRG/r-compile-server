# The optimizer calls `on.exit` statically (`BUILTINS`' copy), the warmup dynamically (`BASE`'s).
f <- function(x) {
  op <- options(digits = 9)
  on.exit(options(op))
  x + 1
}
for (i in 1:12) f(i)
c(f(1), getOption("digits"))
