package com.noop.bodyage

import com.noop.bodyage.BodyAgePlus.FactorKey
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BodyAgeVisualsTest {

    @Test fun higherIsBetterProgressIsActualOverTarget() {
        assertEquals(0.84, BodyAgeVisuals.progress(FactorKey.SLEEP, 6.3, 7.5), 1e-9)
    }

    @Test fun metOrBeatenTargetClampsToOne() {
        assertEquals(1.0, BodyAgeVisuals.progress(FactorKey.STEPS, 12000.0, 8000.0), 0.0)
        assertEquals(1.0, BodyAgeVisuals.progress(FactorKey.RHR, 55.0, 65.0), 0.0)
    }

    @Test fun lowerIsBetterShortfallShrinksAsValueRises() {
        assertEquals(0.5, BodyAgeVisuals.progress(FactorKey.RHR, 130.0, 65.0), 1e-9)
        assertEquals(0.25, BodyAgeVisuals.progress(FactorKey.ALCOHOL, 4.0, 1.0), 1e-9)
    }

    @Test fun badInputsDrawAnEmptyMeter() {
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.SLEEP, Double.NaN, 7.5), 0.0)
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.SLEEP, 5.0, 0.0), 0.0)
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.SLEEP, -3.0, 7.5), 0.0)
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.RHR, 0.0, Double.POSITIVE_INFINITY), 0.0)
    }

    @Test fun horizonDomainAlwaysContainsChronoAge() {
        val d = BodyAgeVisuals.horizonDomain(listOf(40.0, 41.0, 42.0), 60.0)!!
        assertTrue(60.0 in d && 40.0 in d)
        val below = BodyAgeVisuals.horizonDomain(listOf(40.0, 41.0), 20.0)!!
        assertTrue(20.0 in below && 41.0 in below)
    }

    @Test fun horizonDomainRejectsNonFinite() {
        assertNull(BodyAgeVisuals.horizonDomain(listOf(40.0), Double.NaN))
        assertNull(BodyAgeVisuals.horizonDomain(emptyList(), 45.0))
        assertNotNull(BodyAgeVisuals.horizonDomain(listOf(Double.NaN, 40.0), 45.0))
    }

    @Test fun horizonFractionIsClampedToViewport() {
        val d = 30.0..50.0
        assertEquals(0.5, BodyAgeVisuals.horizonFraction(40.0, d), 1e-9)
        assertEquals(1.0, BodyAgeVisuals.horizonFraction(10.0, d), 0.0)
        assertEquals(0.0, BodyAgeVisuals.horizonFraction(99.0, d), 0.0)
        assertEquals(0.5, BodyAgeVisuals.horizonFraction(Double.NaN, d), 0.0)
        assertEquals(0.5, BodyAgeVisuals.horizonFraction(40.0, 40.0..40.0), 0.0)
    }

    @Test fun flatTrendStillGetsNonZeroSpan() {
        val d = BodyAgeVisuals.horizonDomain(listOf(45.0, 45.0), 45.0)!!
        assertTrue(d.endInclusive > d.start)
    }

    @Test fun sleepIsTwoSided() {
        assertEquals(7.5 / 9.5, BodyAgeVisuals.progress(FactorKey.SLEEP, 9.5, 7.5), 1e-9)
        assertEquals(1.0, BodyAgeVisuals.progress(FactorKey.SLEEP, 7.5, 7.5), 0.0)
    }

    @Test fun negativeAndZeroReadingsAreEmptyWhereImpossible() {
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.RHR, -5.0, 65.0), 0.0)
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.RHR, 0.0, 65.0), 0.0)
        assertEquals(0.0, BodyAgeVisuals.progress(FactorKey.ALCOHOL, -1.0, 1.0), 0.0)
        assertEquals(1.0, BodyAgeVisuals.progress(FactorKey.ALCOHOL, 0.0, 1.0), 0.0)
    }

    @Test fun accessibilityCopy() {
        assertEquals("84% of target", BodyAgeCopy.gapMeterDescription(0.84))
        assertEquals("100% of target", BodyAgeCopy.gapMeterDescription(5.0))
        assertEquals("0% of target", BodyAgeCopy.gapMeterDescription(-1.0))
        assertEquals("0% of target", BodyAgeCopy.gapMeterDescription(Double.NaN))
        assertEquals("Dashed line marks your age, 46", BodyAgeCopy.chronoHorizonDescription(46.2))
        assertTrue(BodyAgeCopy.helpingDescription(FactorKey.STEPS, 9000.0, 8000.0, -0.4).contains("Target 8000 / day"))
    }
}
