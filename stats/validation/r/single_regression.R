# Independent check of q1e.single-regression@1.0.0 against R (URS-EVA-001: "matches the R/SAS reference to 1e-8").
# Fits every reference dataset with lm(), the confidence band with predict(), and the crossing with uniroot(), and
# compares with the engine's outputs in validation/expected/ (written by validation/export.py).
#
#   cd stats
#   Rscript validation/r/single_regression.R          # needs R >= 4 and the jsonlite package
#
# Prints one line per dataset and exits with status 1 if any value differs by more than the tolerance. Keep the
# console output (with sessionInfo) as OQ evidence.

library(jsonlite)

tolerance <- 1e-8
datasets <- fromJSON("validation/datasets/single_regression.json", simplifyVector = FALSE)$datasets
expected <- fromJSON("validation/expected/single_regression.json", simplifyVector = FALSE)$results

close_enough <- function(a, b) {
  if (is.null(a) || is.null(b)) return(is.null(a) && is.null(b))
  abs(a - b) <= tolerance * max(1, abs(a), abs(b))
}

failures <- 0
for (d in datasets) {
  input <- d$input
  e <- expected[[d$id]]
  x <- sapply(input$points, function(p) p$time)
  y <- sapply(input$points, function(p) p$value)
  fit <- lm(y ~ x)
  s <- summary(fit)
  confidence <- if (is.null(input$confidence)) 0.95 else input$confidence
  two_sided <- if (!is.null(input$bounds)) input$bounds == "TWO_SIDED" else
    (!is.null(input$lowerLimit) && !is.null(input$upperLimit))
  level <- if (two_sided) 1 - (1 - confidence) / 2 else confidence
  df <- length(x) - 2
  t <- qt(level, df)
  at <- if (is.null(input$at)) 0:72 else unlist(input$at)
  band <- predict(fit, newdata = data.frame(x = at), interval = "confidence", level = 2 * level - 1)

  checks <- c(
    intercept = close_enough(unname(coef(fit)[1]), e$intercept),
    slope = close_enough(unname(coef(fit)[2]), e$slope),
    interceptSe = close_enough(s$coefficients[1, 2], e$interceptSe),
    slopeSe = close_enough(s$coefficients[2, 2], e$slopeSe),
    residualSd = close_enough(s$sigma, e$residualSd),
    rSquared = close_enough(s$r.squared, e$rSquared),
    t = close_enough(t, e$t),
    fitted = all(mapply(close_enough, band[, "fit"], sapply(e$band, function(r) r$fitted))),
    lower = all(mapply(close_enough, band[, "lwr"], sapply(e$band, function(r) r$lower))),
    upper = all(mapply(close_enough, band[, "upr"], sapply(e$band, function(r) r$upper)))
  )

  bound <- function(x0, side) {
    p <- predict(fit, newdata = data.frame(x = x0), interval = "confidence", level = 2 * level - 1)
    if (side < 0) p[1, "lwr"] else p[1, "upr"]
  }
  for (side in c("lower", "upper")) {
    cr <- e$crossings[[side]]
    if (is.null(cr) || cr$status != "CROSSES") next
    limit <- if (side == "lower") input$lowerLimit else input$upperLimit
    sign <- if (side == "lower") -1 else 1
    root <- uniroot(function(x0) bound(x0, sign) - limit, c(0, cr$time * 2 + 1), tol = 1e-12)$root
    checks[paste0("crossing.", side)] <- abs(root - cr$time) <= 1e-6
  }

  ok <- all(checks)
  if (!ok) failures <- failures + 1
  cat(sprintf("%-22s %s %s\n", d$id, if (ok) "OK  " else "FAIL",
              paste(names(checks)[!checks], collapse = " ")))
}

print(sessionInfo())
if (failures > 0) quit(status = 1)
cat("All datasets match R within", tolerance, "\n")
