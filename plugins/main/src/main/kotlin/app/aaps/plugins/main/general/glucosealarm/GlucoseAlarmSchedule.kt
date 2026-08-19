package app.aaps.plugins.main.general.glucosealarm

import org.json.JSONArray
import org.json.JSONObject

/**
 * Time-of-day schedule for ONE alarm bound-set (e.g. "low warning", "high urgent"). Each block
 * carries a glucose [thresholdMgdl] and its own prediction [horizonMin], so both the threshold and
 * the predictive window can vary by time of day. Stored as a JSON array of blocks:
 *
 *   [ { "seconds": 0, "value": 80, "horizon": 15 }, { "seconds": 79200, "value": 90, "horizon": 20 } ]
 *
 * `seconds` is seconds-from-midnight marking the START of the block (active until the next block,
 * wrapping at midnight). `value` is the threshold in mg/dL, `horizon` is minutes.
 *
 * Pure and dependency-free. Any parse error or empty input yields a single all-day block from the
 * supplied defaults, so callers always get a normalized (sorted, starts at 0, non-empty) schedule.
 */
class GlucoseAlarmSchedule private constructor(val blocks: List<Block>) {

    data class Block(val startSeconds: Int, val thresholdMgdl: Double, val horizonMin: Int)

    fun thresholdAt(secondsOfDay: Int): Double = blockAt(secondsOfDay).thresholdMgdl
    fun horizonAt(secondsOfDay: Int): Int = blockAt(secondsOfDay).horizonMin

    private fun blockAt(secondsOfDay: Int): Block {
        var current = blocks.first()
        for (b in blocks) {
            if (b.startSeconds <= secondsOfDay) current = b else break
        }
        return current
    }

    fun toJson(): String {
        val arr = JSONArray()
        for (b in blocks) {
            arr.put(JSONObject().put("seconds", b.startSeconds).put("value", b.thresholdMgdl).put("horizon", b.horizonMin))
        }
        return arr.toString()
    }

    companion object {

        fun default(thresholdMgdl: Double, horizonMin: Int) =
            GlucoseAlarmSchedule(listOf(Block(0, thresholdMgdl, horizonMin)))

        fun fromJson(json: String?, defaultThresholdMgdl: Double, defaultHorizonMin: Int): GlucoseAlarmSchedule {
            if (json.isNullOrBlank()) return default(defaultThresholdMgdl, defaultHorizonMin)
            return try {
                val arr = JSONArray(json)
                val parsed = ArrayList<Block>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val s = o.getInt("seconds").coerceIn(0, 86399)
                    val v = o.getDouble("value")
                    val h = o.optInt("horizon", defaultHorizonMin)
                    parsed.add(Block(s, v, h))
                }
                if (parsed.isEmpty()) return default(defaultThresholdMgdl, defaultHorizonMin)
                parsed.sortBy { it.startSeconds }
                val normalized = if (parsed.first().startSeconds != 0)
                    listOf(Block(0, parsed.last().thresholdMgdl, parsed.last().horizonMin)) + parsed
                else parsed
                GlucoseAlarmSchedule(normalized)
            } catch (_: Exception) {
                default(defaultThresholdMgdl, defaultHorizonMin)
            }
        }
    }
}
