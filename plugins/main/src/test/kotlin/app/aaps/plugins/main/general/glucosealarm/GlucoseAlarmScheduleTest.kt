package app.aaps.plugins.main.general.glucosealarm

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GlucoseAlarmScheduleTest {

    @Test fun emptyJsonYieldsDefaultAllDayBlock() {
        val s = GlucoseAlarmSchedule.fromJson("", 72.0, 180.0)
        assertThat(s.lowAt(0)).isEqualTo(72.0)
        assertThat(s.highAt(43200)).isEqualTo(180.0)
        assertThat(s.lowAt(86399)).isEqualTo(72.0)
    }

    @Test fun nullJsonYieldsDefault() {
        val s = GlucoseAlarmSchedule.fromJson(null, 70.0, 190.0)
        assertThat(s.lowAt(12345)).isEqualTo(70.0)
        assertThat(s.highAt(12345)).isEqualTo(190.0)
    }

    @Test fun corruptJsonFallsBackToDefault() {
        val s = GlucoseAlarmSchedule.fromJson("not json {", 72.0, 180.0)
        assertThat(s.lowAt(0)).isEqualTo(72.0)
        assertThat(s.highAt(0)).isEqualTo(180.0)
    }

    @Test fun twoBlocksSelectByTimeOfDay() {
        // day from 06:00 (21600s): 80/160 ; night from 22:00 (79200s): 90/200
        val json = """[
            {"seconds":21600,"low":80,"high":160},
            {"seconds":79200,"low":90,"high":200}
        ]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 72.0, 180.0)
        // 05:00 -> before first defined block -> wraps to last (night) block
        assertThat(s.lowAt(5 * 3600)).isEqualTo(90.0)
        assertThat(s.highAt(5 * 3600)).isEqualTo(200.0)
        // 12:00 -> day block
        assertThat(s.lowAt(12 * 3600)).isEqualTo(80.0)
        assertThat(s.highAt(12 * 3600)).isEqualTo(160.0)
        // 23:00 -> night block
        assertThat(s.lowAt(23 * 3600)).isEqualTo(90.0)
        assertThat(s.highAt(23 * 3600)).isEqualTo(200.0)
    }

    @Test fun blockBoundaryIsInclusiveOfStart() {
        val json = """[{"seconds":0,"low":72,"high":180},{"seconds":36000,"low":85,"high":170}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 72.0, 180.0)
        assertThat(s.lowAt(35999)).isEqualTo(72.0)
        assertThat(s.lowAt(36000)).isEqualTo(85.0)
    }

    @Test fun roundTripJson() {
        val json = """[{"seconds":0,"low":72,"high":180},{"seconds":36000,"low":85,"high":170}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 72.0, 180.0)
        val reparsed = GlucoseAlarmSchedule.fromJson(s.toJson(), 72.0, 180.0)
        assertThat(reparsed.lowAt(36000)).isEqualTo(85.0)
        assertThat(reparsed.highAt(0)).isEqualTo(180.0)
    }
}
