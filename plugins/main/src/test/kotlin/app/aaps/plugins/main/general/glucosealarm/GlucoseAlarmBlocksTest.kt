package app.aaps.plugins.main.general.glucosealarm

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GlucoseAlarmBlocksTest {

    @Test fun emptyJsonYieldsSingleDefaultBlock() {
        val b = GlucoseAlarmBlocks.fromJson("")
        assertThat(b.blocks).hasSize(1)
        val a = b.activeAt(43200)
        assertThat(a.lowWarnMgdl).isEqualTo(GlucoseAlarmBlocks.LOW_WARN_DEF)
        assertThat(a.highUrgentMgdl).isEqualTo(GlucoseAlarmBlocks.HIGH_URGENT_DEF)
    }

    @Test fun corruptJsonFallsBackToDefault() {
        val b = GlucoseAlarmBlocks.fromJson("nope {")
        assertThat(b.blocks).hasSize(1)
        assertThat(b.activeAt(0).lowUrgentMgdl).isEqualTo(GlucoseAlarmBlocks.LOW_URGENT_DEF)
    }

    @Test fun activeBlockSelectedByTimeOfDayWithWraparound() {
        val json = """[
            {"seconds":0,"lowWarn":80,"lowWarnWin":15,"lowUrgent":60,"highWarn":180,"highWarnWin":15,"highUrgent":250},
            {"seconds":79200,"lowWarn":90,"lowWarnWin":30,"lowUrgent":70,"highWarn":160,"highWarnWin":20,"highUrgent":220}
        ]"""
        val b = GlucoseAlarmBlocks.fromJson(json)
        assertThat(b.activeAt(12 * 3600).lowWarnMgdl).isEqualTo(80.0) // midday -> first block
        assertThat(b.activeAt(23 * 3600).lowWarnMgdl).isEqualTo(90.0) // 23:00 -> night block
        assertThat(b.activeAt(23 * 3600).highWarnWindowMin).isEqualTo(20)
    }

    @Test fun windowsClampedOnParse() {
        val json = """[{"seconds":0,"lowWarn":80,"lowWarnWin":999,"lowUrgent":60,"highWarn":180,"highWarnWin":1,"highUrgent":250}]"""
        val b = GlucoseAlarmBlocks.fromJson(json)
        assertThat(b.activeAt(0).lowWarnWindowMin).isEqualTo(GlucoseAlarmBlocks.WINDOW_MAX)
        assertThat(b.activeAt(0).highWarnWindowMin).isEqualTo(GlucoseAlarmBlocks.WINDOW_MIN)
    }

    @Test fun addBlockCopiesActiveValuesAndSorts() {
        val b = GlucoseAlarmBlocks.default()
        b.blocks.first().lowWarnMgdl = 85.0
        b.addBlock(6 * 3600)
        assertThat(b.blocks).hasSize(2)
        assertThat(b.blocks[1].startSeconds).isEqualTo(6 * 3600)
        assertThat(b.blocks[1].lowWarnMgdl).isEqualTo(85.0) // copied from active block
    }

    @Test fun cannotAddDuplicateStartAndCannotRemoveFirst() {
        val b = GlucoseAlarmBlocks.default()
        b.addBlock(0)                 // duplicate of the 00:00 block -> ignored
        assertThat(b.blocks).hasSize(1)
        b.removeBlock(0)              // first block cannot be removed
        assertThat(b.blocks).hasSize(1)
    }

    @Test fun removeBlockWorksForLaterBlocks() {
        val b = GlucoseAlarmBlocks.default()
        b.addBlock(6 * 3600)
        b.removeBlock(1)
        assertThat(b.blocks).hasSize(1)
    }

    @Test fun defaultEnablesWarningsNotUrgent() {
        val a = GlucoseAlarmBlocks.default().activeAt(0)
        assertThat(a.lowWarnEnabled).isTrue()
        assertThat(a.highWarnEnabled).isTrue()
        assertThat(a.lowUrgentEnabled).isFalse()
        assertThat(a.highUrgentEnabled).isFalse()
    }

    @Test fun perBlockEnablesRoundTrip() {
        val b = GlucoseAlarmBlocks.default()
        b.blocks.first().lowUrgentEnabled = true
        b.blocks.first().highWarnEnabled = false
        val re = GlucoseAlarmBlocks.fromJson(b.toJson())
        assertThat(re.activeAt(0).lowUrgentEnabled).isTrue()
        assertThat(re.activeAt(0).highWarnEnabled).isFalse()
        assertThat(re.activeAt(0).lowWarnEnabled).isTrue()
    }

    @Test fun duplicateStartTimesDeduped() {
        val json = """[{"seconds":0,"lowWarn":80},{"seconds":21600,"lowWarn":85},{"seconds":21600,"lowWarn":90}]"""
        val b = GlucoseAlarmBlocks.fromJson(json)
        assertThat(b.blocks.count { it.startSeconds == 21600 }).isEqualTo(1)
        assertThat(b.activeAt(21600).lowWarnMgdl).isEqualTo(85.0) // first occurrence kept
    }

    @Test fun roundTripJson() {
        val b = GlucoseAlarmBlocks.default()
        b.addBlock(36000)
        b.activeAt(36000).highUrgentMgdl = 260.0
        val re = GlucoseAlarmBlocks.fromJson(b.toJson())
        assertThat(re.blocks).hasSize(2)
        assertThat(re.activeAt(36000).highUrgentMgdl).isEqualTo(260.0)
    }
}
