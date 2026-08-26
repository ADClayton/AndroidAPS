package app.aaps.plugins.main.general.glucosealarm

import org.json.JSONArray
import org.json.JSONObject

/**
 * One shared set of time-of-day blocks used by all four alarms. Each block starts at
 * [startSeconds] (seconds from midnight; the first block is always 0) and holds every alarm's
 * settings for that period. Warning tiers have a threshold (mg/dL) + prediction window (minutes);
 * urgent tiers are a plain threshold only (no prediction).
 *
 * Stored as a JSON array, e.g.:
 *   [ { "seconds":0, "lowWarn":80,"lowWarnWin":15,"lowUrgent":60,"highWarn":180,"highWarnWin":15,"highUrgent":250 } ]
 *
 * Mutable so the editor can add/remove/update blocks in place, then persist with [toJson].
 */
class GlucoseAlarmBlocks(val blocks: MutableList<Block>) {

    data class Block(
        var startSeconds: Int,
        var lowWarnEnabled: Boolean,
        var lowWarnMgdl: Double,
        var lowWarnWindowMin: Int,
        var lowUrgentEnabled: Boolean,
        var lowUrgentMgdl: Double,
        var highWarnEnabled: Boolean,
        var highWarnMgdl: Double,
        var highWarnWindowMin: Int,
        var highUrgentEnabled: Boolean,
        var highUrgentMgdl: Double
    )

    /** The block active at the given time of day (latest block whose start <= sec, wrapping at midnight). */
    fun activeAt(secondsOfDay: Int): Block {
        var current = blocks.first()
        for (b in blocks) if (b.startSeconds <= secondsOfDay) current = b else break
        return current
    }

    /** Insert a block at [startSeconds] (hour granular), copying the currently-active block's values. */
    fun addBlock(startSeconds: Int) {
        if (blocks.any { it.startSeconds == startSeconds }) return
        val template = activeAt(startSeconds).copy(startSeconds = startSeconds)
        blocks.add(template)
        blocks.sortBy { it.startSeconds }
    }

    /** Remove the block at list [index]; the first (00:00) block cannot be removed. */
    fun removeBlock(index: Int) {
        if (index in 1 until blocks.size) blocks.removeAt(index)
    }

    fun toJson(): String {
        val arr = JSONArray()
        for (b in blocks) arr.put(
            JSONObject()
                .put("seconds", b.startSeconds)
                .put("lowWarnOn", b.lowWarnEnabled).put("lowWarn", b.lowWarnMgdl).put("lowWarnWin", b.lowWarnWindowMin)
                .put("lowUrgentOn", b.lowUrgentEnabled).put("lowUrgent", b.lowUrgentMgdl)
                .put("highWarnOn", b.highWarnEnabled).put("highWarn", b.highWarnMgdl).put("highWarnWin", b.highWarnWindowMin)
                .put("highUrgentOn", b.highUrgentEnabled).put("highUrgent", b.highUrgentMgdl)
        )
        return arr.toString()
    }

    companion object {

        const val LOW_WARN_DEF = 80.0
        const val LOW_URGENT_DEF = 60.0
        const val HIGH_WARN_DEF = 180.0
        const val HIGH_URGENT_DEF = 250.0
        const val WINDOW_DEF = 15
        const val WINDOW_MIN = 5
        const val WINDOW_MAX = 60

        private fun defaultBlock(seconds: Int = 0) =
            Block(
                startSeconds = seconds,
                lowWarnEnabled = true, lowWarnMgdl = LOW_WARN_DEF, lowWarnWindowMin = WINDOW_DEF,
                lowUrgentEnabled = false, lowUrgentMgdl = LOW_URGENT_DEF,
                highWarnEnabled = true, highWarnMgdl = HIGH_WARN_DEF, highWarnWindowMin = WINDOW_DEF,
                highUrgentEnabled = false, highUrgentMgdl = HIGH_URGENT_DEF
            )

        fun default() = GlucoseAlarmBlocks(mutableListOf(defaultBlock(0)))

        fun fromJson(json: String?): GlucoseAlarmBlocks {
            if (json.isNullOrBlank()) return default()
            return try {
                val arr = JSONArray(json)
                val parsed = ArrayList<Block>()
                for (i in 0 until arr.length()) {
                    val o = arr.getJSONObject(i)
                    parsed.add(
                        Block(
                            startSeconds = o.getInt("seconds").coerceIn(0, 86399),
                            lowWarnEnabled = o.optBoolean("lowWarnOn", true),
                            lowWarnMgdl = o.optDouble("lowWarn", LOW_WARN_DEF),
                            lowWarnWindowMin = o.optInt("lowWarnWin", WINDOW_DEF).coerceIn(WINDOW_MIN, WINDOW_MAX),
                            lowUrgentEnabled = o.optBoolean("lowUrgentOn", false),
                            lowUrgentMgdl = o.optDouble("lowUrgent", LOW_URGENT_DEF),
                            highWarnEnabled = o.optBoolean("highWarnOn", true),
                            highWarnMgdl = o.optDouble("highWarn", HIGH_WARN_DEF),
                            highWarnWindowMin = o.optInt("highWarnWin", WINDOW_DEF).coerceIn(WINDOW_MIN, WINDOW_MAX),
                            highUrgentEnabled = o.optBoolean("highUrgentOn", false),
                            highUrgentMgdl = o.optDouble("highUrgent", HIGH_URGENT_DEF)
                        )
                    )
                }
                if (parsed.isEmpty()) return default()
                parsed.sortBy { it.startSeconds }
                // Drop any duplicate start times (keep the first) so activeAt() is deterministic.
                val deduped = parsed.distinctBy { it.startSeconds }.toMutableList()
                if (deduped.first().startSeconds != 0) deduped.add(0, deduped.first().copy(startSeconds = 0))
                GlucoseAlarmBlocks(deduped)
            } catch (_: Exception) {
                default()
            }
        }
    }
}
