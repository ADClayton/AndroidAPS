package app.aaps.plugins.main.general.glucosealarm

import org.json.JSONArray
import org.json.JSONObject

/**
 * A simple time-of-day schedule of a single value (used both for alarm thresholds in mg/dL and for
 * prediction windows in minutes). Stored as a JSON array of blocks:
 *
 *   [ { "seconds": 0, "value": 80 }, { "seconds": 79200, "value": 90 } ]
 *
 * `seconds` is seconds-from-midnight marking the START of the block (active until the next block,
 * wrapping at midnight). Pure and dependency-free. Any parse error or empty input yields a single
 * all-day block from the supplied default, so callers always get a normalized (sorted, starts at 0,
 * non-empty) schedule. Values are optionally clamped to [minValue, maxValue].
 */
class GlucoseAlarmSchedule private constructor(val blocks: List<Block>) {

    data class Block(val startSeconds: Int, val value: Double)

    fun valueAt(secondsOfDay: Int): Double {
        var current = blocks.first()
        for (b in blocks) {
            if (b.startSeconds <= secondsOfDay) current = b else break
        }
        return current.value
    }

    fun toJson(): String {
        val arr = JSONArray()
        for (b in blocks) arr.put(JSONObject().put("seconds", b.startSeconds).put("value", b.value))
        return arr.toString()
    }

    companion object {

        fun default(value: Double) = GlucoseAlarmSchedule(listOf(Block(0, value)))

        fun fromJson(json: String?, defaultValue: Double, minValue: Double = 0.0, maxValue: Double = Double.MAX_VALUE): GlucoseAlarmSchedule {
            if (json.isNullOrBlank()) return default(defaultValue.coerceIn(minValue, maxValue))
            return try {
                val arr = JSONArray(json)
                val parsed = ArrayList<Block>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val s = o.getInt("seconds").coerceIn(0, 86399)
                    val v = o.getDouble("value").coerceIn(minValue, maxValue)
                    parsed.add(Block(s, v))
                }
                if (parsed.isEmpty()) return default(defaultValue.coerceIn(minValue, maxValue))
                parsed.sortBy { it.startSeconds }
                val normalized = if (parsed.first().startSeconds != 0)
                    listOf(Block(0, parsed.last().value)) + parsed
                else parsed
                GlucoseAlarmSchedule(normalized)
            } catch (_: Exception) {
                default(defaultValue.coerceIn(minValue, maxValue))
            }
        }
    }
}
