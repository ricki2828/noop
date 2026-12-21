package com.noop.bodyage

import com.noop.bodyage.BodyAgePlus.FactorKey

/** Pure maths behind the Body Age+ gap meters and the chronological-age horizon (unit-tested, no Compose). */
object BodyAgeVisuals {

    /** Factors where a LOWER measurement is better, so the target is a ceiling, not a floor. */
    private val LOWER_IS_BETTER = setOf(FactorKey.RHR, FactorKey.ALCOHOL)

    /** Sleep is penalised on both sides of its target (too little AND too much), so the meter folds over it. */
    private val TWO_SIDED = setOf(FactorKey.SLEEP)

    fun lowerIsBetter(key: FactorKey): Boolean = key in LOWER_IS_BETTER

    /**
     * 0..1 share of the target reached. 1 = target met or beaten. Always finite and clamped, so a bad input
     * (NaN, zero, negative) draws an empty meter rather than a broken one.
     */
    fun progress(key: FactorKey, actual: Double, target: Double): Double {
        if (!actual.isFinite() || !target.isFinite()) return 0.0
        // Negative readings are impossible for every factor; an RHR of 0 is a missing reading, not a perfect one.
        if (actual < 0.0 || (key == FactorKey.RHR && actual == 0.0)) return 0.0
        val raw = if (lowerIsBetter(key)) {
            when {
                actual <= target -> 1.0
                else -> target / actual // actual > target >= 0 here would divide by a positive actual
            }
        } else if (target <= 0.0) {
            0.0
        } else if (key in TWO_SIDED && actual > target) {
            target / actual
        } else {
            actual / target
        }
        return raw.coerceIn(0.0, 1.0)
    }

    /** Y-domain for the trend chart that always contains [chronoAge], so the horizon is never clipped off. */
    fun horizonDomain(values: List<Double>, chronoAge: Double): ClosedFloatingPointRange<Double>? {
        if (!chronoAge.isFinite()) return null
        val clean = values.filter { it.isFinite() }
        if (clean.isEmpty()) return null
        val lo = minOf(clean.min(), chronoAge)
        val hi = maxOf(clean.max(), chronoAge)
        val pad = ((hi - lo) * 0.08).coerceAtLeast(0.5)
        return (lo - pad)..(hi + pad)
    }

    /** 0 (top) .. 1 (bottom) position of [chronoAge] inside [domain], clamped so it can never leave the viewport. */
    fun horizonFraction(chronoAge: Double, domain: ClosedFloatingPointRange<Double>): Double {
        val span = domain.endInclusive - domain.start
        if (!chronoAge.isFinite() || span <= 0.0) return 0.5
        return (1.0 - (chronoAge - domain.start) / span).coerceIn(0.0, 1.0)
    }
}
