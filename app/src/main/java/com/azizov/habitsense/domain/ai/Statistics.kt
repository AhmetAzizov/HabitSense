package com.azizov.habitsense.domain.ai

import kotlin.math.abs
import kotlin.math.atanh
import kotlin.math.exp
import kotlin.math.sqrt

object Statistics {
    private const val P = 0.3275911
    private const val A1 = 0.254829592
    private const val A2 = -0.284496736
    private const val A3 = 1.421413741
    private const val A4 = -1.453152027
    private const val A5 = 1.061405429

    /** Standard normal CDF via the Abramowitz-Stegun 7.1.26 erf approximation (abs error < 1.5e-7). */
    fun normalCdf(x: Double): Double = 0.5 * (1.0 + erf(x / sqrt(2.0)))

    /**
     * Two-sided p-value for a Spearman coefficient [rho] over [n] pairs:
     * z = atanh(|rho|) * sqrt((n - 3) / 1.06), p = 2 * (1 - normalCdf(z)), clamped to [0, 1].
     * Returns null when n < 4 or rho is NaN; returns 0.0 when |rho| >= 1.
     */
    fun spearmanPValue(rho: Double, n: Int): Double? {
        if (n < 4 || rho.isNaN()) return null
        if (rho == 0.0) return 1.0
        if (abs(rho) >= 1.0) return 0.0
        val z = atanh(abs(rho)) * sqrt((n - 3) / 1.06)
        val p = 2.0 * (1.0 - normalCdf(z))
        return p.coerceIn(0.0, 1.0)
    }

    private fun erf(x: Double): Double {
        val sign = if (x < 0) -1.0 else 1.0
        val y = abs(x)
        val t = 1.0 / (1.0 + P * y)
        val poly = t * (A1 + t * (A2 + t * (A3 + t * (A4 + t * A5))))
        return sign * (1.0 - poly * exp(-y * y))
    }
}
