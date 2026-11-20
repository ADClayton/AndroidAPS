package app.aaps.core.interfaces.aps

import app.aaps.core.interfaces.aps.GlucosePredictor.LowRisk
import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GlucosePredictorTest {

    private fun status(glucose: Double, shortAvgDelta: Double): GlucoseStatus = object : GlucoseStatus {
        override val glucose: Double = glucose
        override val noise: Double = 0.0
        override val delta: Double = shortAvgDelta
        override val shortAvgDelta: Double = shortAvgDelta
        override val longAvgDelta: Double = shortAvgDelta
        override val date: Long = 0
    }

    @Test fun nullStatusIsUnknownNeverNotLow() {
        assertThat(GlucosePredictor.evaluateLow(null, 72.0, 15)).isEqualTo(LowRisk.UNKNOWN_NO_CURRENT_BG)
    }

    @Test fun currentlyBelowThresholdIsLowNow() {
        assertThat(GlucosePredictor.evaluateLow(status(70.0, 0.0), 72.0, 15)).isEqualTo(LowRisk.LOW_NOW)
        // exactly at threshold counts as low now
        assertThat(GlucosePredictor.evaluateLow(status(72.0, 5.0), 72.0, 15)).isEqualTo(LowRisk.LOW_NOW)
    }

    @Test fun fallingFastCrossesThresholdIsPredictedLow() {
        // 100 mg/dL, -10/5min, 15 min horizon -> 100 + (-10 * 3) = 70 <= 72
        assertThat(GlucosePredictor.evaluateLow(status(100.0, -10.0), 72.0, 15)).isEqualTo(LowRisk.PREDICTED_LOW)
    }

    @Test fun fallingButNotEnoughIsNotLow() {
        // 100 mg/dL, -2/5min, 15 min -> 100 - 6 = 94 > 72
        assertThat(GlucosePredictor.evaluateLow(status(100.0, -2.0), 72.0, 15)).isEqualTo(LowRisk.NOT_LOW)
    }

    @Test fun risingIsNeverPredictedLow() {
        // even if projection math would cross, positive delta must not predict a low
        assertThat(GlucosePredictor.evaluateLow(status(80.0, 5.0), 72.0, 15)).isEqualTo(LowRisk.NOT_LOW)
    }

    @Test fun flatIsNeverPredictedLow() {
        assertThat(GlucosePredictor.evaluateLow(status(90.0, 0.0), 72.0, 15)).isEqualTo(LowRisk.NOT_LOW)
    }

    @Test fun zeroHorizonIsLevelOnly() {
        // dropping fast but horizon 0 -> only current level matters
        assertThat(GlucosePredictor.evaluateLow(status(100.0, -20.0), 72.0, 0)).isEqualTo(LowRisk.NOT_LOW)
    }

    @Test fun longerHorizonPredictsEarlier() {
        // 100, -5/5min. 15 min -> 85 (not low). 30 min -> 70 (low)
        assertThat(GlucosePredictor.evaluateLow(status(100.0, -5.0), 72.0, 15)).isEqualTo(LowRisk.NOT_LOW)
        assertThat(GlucosePredictor.evaluateLow(status(100.0, -5.0), 72.0, 30)).isEqualTo(LowRisk.PREDICTED_LOW)
    }

    @Test fun projectionMath() {
        assertThat(GlucosePredictor.projectedGlucoseMgdl(status(100.0, -10.0), 15)).isWithin(0.001).of(70.0)
    }

    // --- high side ---

    @Test fun nullStatusIsUnknownHigh() {
        assertThat(GlucosePredictor.evaluateHigh(null, 180.0, 15)).isEqualTo(GlucosePredictor.HighRisk.UNKNOWN_NO_CURRENT_BG)
    }

    @Test fun currentlyAboveThresholdIsHighNow() {
        assertThat(GlucosePredictor.evaluateHigh(status(200.0, 0.0), 180.0, 15)).isEqualTo(GlucosePredictor.HighRisk.HIGH_NOW)
        assertThat(GlucosePredictor.evaluateHigh(status(180.0, -5.0), 180.0, 15)).isEqualTo(GlucosePredictor.HighRisk.HIGH_NOW)
    }

    @Test fun risingFastCrossesThresholdIsPredictedHigh() {
        // 150, +12/5min, 15 min -> 150 + 36 = 186 >= 180
        assertThat(GlucosePredictor.evaluateHigh(status(150.0, 12.0), 180.0, 15)).isEqualTo(GlucosePredictor.HighRisk.PREDICTED_HIGH)
    }

    @Test fun fallingIsNeverPredictedHigh() {
        assertThat(GlucosePredictor.evaluateHigh(status(170.0, -5.0), 180.0, 15)).isEqualTo(GlucosePredictor.HighRisk.NOT_HIGH)
    }

    @Test fun risingButNotEnoughIsNotHigh() {
        // 150, +2/5min, 15 min -> 156 < 180
        assertThat(GlucosePredictor.evaluateHigh(status(150.0, 2.0), 180.0, 15)).isEqualTo(GlucosePredictor.HighRisk.NOT_HIGH)
    }
}
