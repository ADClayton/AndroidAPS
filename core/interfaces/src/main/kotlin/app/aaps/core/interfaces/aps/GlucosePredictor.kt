package app.aaps.core.interfaces.aps

/**
 * Pure, stateless predictive-low evaluation shared by:
 *  - the Omnipod Dash temp-basal-out-of-sync escalation decision, and
 *  - the local glucose-alarm plugin.
 *
 * Kept free of Android/DI dependencies so it is trivially unit-testable. Callers are responsible
 * for fetching a fresh [GlucoseStatus] (e.g. via GlucoseStatusProvider with allowOldData = false)
 * and for converting any user-entered threshold to mg/dL BEFORE calling in.
 *
 * All glucose values are mg/dL. [GlucoseStatus.shortAvgDelta] is mg/dL per 5 minutes.
 */
object GlucosePredictor {

    enum class LowRisk {
        /** Current BG is already at/below the threshold. */
        LOW_NOW,

        /** Current BG is above threshold but projected to cross below it within the horizon while falling. */
        PREDICTED_LOW,

        /** BG is available and neither at nor heading below the threshold within the horizon. */
        NOT_LOW,

        /** No fresh BG available (CGM unreachable / data stale). NOT an "all clear". */
        UNKNOWN_NO_CURRENT_BG
    }

    enum class HighRisk {
        /** Current BG is already at/above the threshold. */
        HIGH_NOW,

        /** Current BG is below threshold but projected to cross above it within the horizon while rising. */
        PREDICTED_HIGH,

        /** BG is available and neither at nor heading above the threshold within the horizon. */
        NOT_HIGH,

        /** No fresh BG available (CGM unreachable / data stale). NOT an "all clear". */
        UNKNOWN_NO_CURRENT_BG
    }

    /** Linear projection of BG [horizonMinutes] into the future from the short average delta. */
    fun projectedGlucoseMgdl(status: GlucoseStatus, horizonMinutes: Int): Double =
        status.glucose + status.shortAvgDelta * (horizonMinutes / 5.0)

    /**
     * @param status fresh glucose status, or null when no current/fresh BG is available
     * @param lowThresholdMgdl the low threshold in mg/dL
     * @param horizonMinutes how far ahead to project (<= 0 disables prediction, level-only)
     */
    fun evaluateLow(status: GlucoseStatus?, lowThresholdMgdl: Double, horizonMinutes: Int): LowRisk {
        // No data -> never claim NOT_LOW (that would be an unfounded "all clear") and never
        // an audible alarm; the caller decides how to treat UNKNOWN.
        if (status == null) return LowRisk.UNKNOWN_NO_CURRENT_BG
        if (status.glucose <= lowThresholdMgdl) return LowRisk.LOW_NOW
        if (horizonMinutes <= 0) return LowRisk.NOT_LOW
        // Only a falling trend can predict a low crossing.
        if (status.shortAvgDelta < 0.0 && projectedGlucoseMgdl(status, horizonMinutes) <= lowThresholdMgdl)
            return LowRisk.PREDICTED_LOW
        return LowRisk.NOT_LOW
    }

    /**
     * @param status fresh glucose status, or null when no current/fresh BG is available
     * @param highThresholdMgdl the high threshold in mg/dL
     * @param horizonMinutes how far ahead to project (<= 0 disables prediction, level-only)
     */
    fun evaluateHigh(status: GlucoseStatus?, highThresholdMgdl: Double, horizonMinutes: Int): HighRisk {
        if (status == null) return HighRisk.UNKNOWN_NO_CURRENT_BG
        if (status.glucose >= highThresholdMgdl) return HighRisk.HIGH_NOW
        if (horizonMinutes <= 0) return HighRisk.NOT_HIGH
        // Only a rising trend can predict a high crossing.
        if (status.shortAvgDelta > 0.0 && projectedGlucoseMgdl(status, horizonMinutes) >= highThresholdMgdl)
            return HighRisk.PREDICTED_HIGH
        return HighRisk.NOT_HIGH
    }
}
