# A version specialized for an unsupplied parameter with a default (typed `miss`) binds the default
# with GNU-R's `MISSING` mark, so `missing` is TRUE until the parameter is assigned.
f <- function(x, n = 1) missing(n)
g <- function(x, n = 1) c(missing(n), n)
p1 <- function(x, n = 1) { n <- 1; missing(n) }
p2 <- function(x, n = 1) { n <- n; missing(n) }
p3 <- function(x, n = x + 1) c(missing(n), n)
k <- function(x, d = NULL) {
  y <- d
  d <- 5
  d <- y
  missing(d)
}
for (i in 1:12) r <- list(f(1), g(1), p1(1), p2(1), p3(1), k(1))
r
