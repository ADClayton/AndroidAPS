package app.aaps.plugins.main.general.glucosealarm

import org.json.JSONArray
import org.json.JSONObject

/**
 * Time-of-day schedule of low/high glucose alarm thresholds (mg/dL), analogous to a profile
 * target-range schedule. Stored as a JSON array of blocks:
 *
 *   [ { "seconds": 0, "low": 72, "high": 180 }, { "seconds": 79200, "low": 80, "high": 160 } ]
 *
 * `seconds` is seconds-from-midnight and marks the START of the block; the block is active until
 * the next block's start, wrapping at midnight. Values are stored internally as mg/dL.
 *
 * Pure and dependency-free for straightforward unit testing. Any parse error or empty input
 * yields a single all-day block using the supplied defaults, so callers always get a usable,
 * normalized (sorted, starts at 0, non-empty) schedule.
 */
class GlucoseAlarmSchedule private constructor(val blocks: List<Block>) {

    data class Block(val startSeconds: Int, val lowMgdl: Double, val highMgdl: Double)

    fun lowAt(secondsOfDay: Int): Double = blockAt(secondsOfDay).lowMgdl
    fun highAt(secondsOfDay: Int): Double = blockAt(secondsOfDay).highMgdl

    private fun blockAt(secondsOfDay: Int): Block {
        // blocks are sorted ascending and always start with one at second 0, so current is always set.
        var current = blocks.first()
        for (b in blocks) {
            if (b.startSeconds <= secondsOfDay) current = b else break
        }
        return current
    }

    fun toJson(): String {
        val arr = JSONArray()
        for (b in blocks) {
            arr.put(JSONObject().put("seconds", b.startSeconds).put("low", b.lowMgdl).put("high", b.highMgdl))
        }
        return arr.toString()
    }

    companion object {

        fun default(lowMgdl: Double, highMgdl: Double) =
            GlucoseAlarmSchedule(listOf(Block(0, lowMgdl, highMgdl)))

        fun fromJson(json: String?, defaultLowMgdl: Double, defaultHighMgdl: Double): GlucoseAlarmSchedule {
            if (json.isNullOrBlank()) return default(defaultLowMgdl, defaultHighMgdl)
            return try {
                val arr = JSONArray(json)
                val parsed = ArrayList<Block>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    val s = o.getInt("seconds").coerceIn(0, 86399)
                    parsed.add(Block(s, o.getDouble("low"), o.getDouble("high")))
                }
                if (parsed.isEmpty()) return default(defaultLowMgdl, defaultHighMgdl)
                parsed.sortBy { it.startSeconds }
                // Guarantee a block covering the start of the day. Times before the first defined
                // block wrap to the last block of the (previous) day.
                val normalized = if (parsed.first().startSeconds != 0)
                    listOf(Block(0, parsed.last().lowMgdl, parsed.last().highMgdl)) + parsed
                else parsed
                GlucoseAlarmSchedule(normalized)
            } catch (_: Exception) {
                default(defaultLowMgdl, defaultHighMgdl)
            }
        }
    }
}
