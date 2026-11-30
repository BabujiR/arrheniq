# Independent check of q1e.poolability@1.0.0 against R (URS-EVA-002: "p-values and model choice match the
# reference"). For every reference dataset: the three models with lm(), the poolability F tests with anova(), the
# chosen model's confidence bands with predict(), and each batch's crossing with uniroot(); compared with the
# engine's outputs in validation/expected/ (written by validation/export.py).
#
#   cd stats
#   Rscript validation/r/poolability.R          # needs R >= 4 and the jsonlite package
#
# Exits with status 1 if anything differs by more than the tolerance. Keep the output as OQ evidence.

library(jsonlite)

tolerance <- 1e-8
datasets <- fromJSON("validation/datasets/poolability.json", simplifyVector = FALSE)$datasets
expected <- fromJSON("validation/expected/poolability.json", simplifyVector = FALSE)$results

close_enough <- function(a, b) {
  if (is.null(a) || is.null(b)) return(is.null(a) && is.null(b))
  abs(a - b) <= tolerance * max(1, abs(a), abs(b))
}

failures <- 0
for (d in datasets) {
  input <- d$input
  e <- expected[[d$id]]
  rows <- do.call(rbind, lapply(input$batches, function(b)
    data.frame(batch = b$id, x = sapply(b$points, function(p) p$time), y = sapply(b$points, function(p) p$value))))
  rows$batch <- factor(rows$batch, levels = sapply(input$batches, function(b) b$id))

  pooled <- lm(y ~ x, data = rows)
  common <- lm(y ~ batch + x, data = rows)
  separate <- lm(y ~ batch * x, data = rows)
  slopes <- anova(common, separate)        # equality of slopes, separate model's residual
  intercepts <- anova(pooled, common)      # equality of intercepts, common-slope model's residual

  alpha <- if (is.null(input$alpha)) 0.25 else input$alpha
  model <- if (slopes$`Pr(>F)`[2] <= alpha) "SEPARATE" else if (intercepts$`Pr(>F)`[2] <= alpha) "COMMON_SLOPE" else "POOLED"
  chosen <- switch(model, SEPARATE = separate, COMMON_SLOPE = common, POOLED = pooled)

  confidence <- if (is.null(input$confidence)) 0.95 else input$confidence
  two_sided <- if (!is.null(input$bounds)) input$bounds == "TWO_SIDED" else
    (!is.null(input$lowerLimit) && !is.null(input$upperLimit))
  level <- if (two_sided) 1 - (1 - confidence) / 2 else confidence
  at <- if (is.null(input$at)) 0:72 else unlist(input$at)

  checks <- c(
    slopesF = close_enough(slopes$F[2], e$tests$slopes$f),
    slopesP = close_enough(slopes$`Pr(>F)`[2], e$tests$slopes$p),
    interceptsF = close_enough(intercepts$F[2], e$tests$intercepts$f),
    interceptsP = close_enough(intercepts$`Pr(>F)`[2], e$tests$intercepts$p),
    model = model == e$model,
    df = df.residual(chosen) == e$residual$df,
    t = close_enough(qt(level, df.residual(chosen)), e$residual$t)
  )

  for (j in seq_along(input$batches)) {
    id <- input$batches[[j]]$id
    f <- e$fits[[j]]
    nd <- data.frame(batch = factor(id, levels = levels(rows$batch)), x = at)
    band <- predict(chosen, newdata = nd, interval = "confidence", level = 2 * level - 1)
    checks[paste0(id, ".band")] <-
      all(mapply(close_enough, band[, "fit"], sapply(f$band, function(r) r$fitted))) &&
      all(mapply(close_enough, band[, "lwr"], sapply(f$band, function(r) r$lower))) &&
      all(mapply(close_enough, band[, "upr"], sapply(f$band, function(r) r$upper)))
    for (side in c("lower", "upper")) {
      cr <- f$crossings[[side]]
      if (is.null(cr) || cr$status != "CROSSES") next
      limit <- if (side == "lower") input$lowerLimit else input$upperLimit
      bound <- function(x0) {
        p <- predict(chosen, newdata = data.frame(batch = factor(id, levels = levels(rows$batch)), x = x0),
                     interval = "confidence", level = 2 * level - 1)
        if (side == "lower") p[1, "lwr"] else p[1, "upr"]
      }
      root <- uniroot(function(x0) bound(x0) - limit, c(0, cr$time * 2 + 1), tol = 1e-12)$root
      checks[paste0(id, ".crossing.", side)] <- abs(root - cr$time) <= 1e-6
    }
  }

  ok <- all(checks)
  if (!ok) failures <- failures + 1
  cat(sprintf("%-22s %s %s %s\n", d$id, model, if (ok) "OK  " else "FAIL",
              paste(names(checks)[!checks], collapse = " ")))
}

print(sessionInfo())
if (failures > 0) quit(status = 1)
cat("All datasets match R within", tolerance, "\n")
