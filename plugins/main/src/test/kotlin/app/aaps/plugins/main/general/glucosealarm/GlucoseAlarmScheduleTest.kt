package app.aaps.plugins.main.general.glucosealarm

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GlucoseAlarmScheduleTest {

    @Test fun emptyJsonYieldsDefaultAllDayBlock() {
        val s = GlucoseAlarmSchedule.fromJson("", 80.0)
        assertThat(s.valueAt(0)).isEqualTo(80.0)
        assertThat(s.valueAt(43200)).isEqualTo(80.0)
        assertThat(s.valueAt(86399)).isEqualTo(80.0)
    }

    @Test fun nullJsonYieldsDefault() {
        val s = GlucoseAlarmSchedule.fromJson(null, 70.0)
        assertThat(s.valueAt(12345)).isEqualTo(70.0)
    }

    @Test fun corruptJsonFallsBackToDefault() {
        val s = GlucoseAlarmSchedule.fromJson("not json {", 80.0)
        assertThat(s.valueAt(0)).isEqualTo(80.0)
    }

    @Test fun twoBlocksSelectByTimeOfDayWithWraparound() {
        // day from 06:00 (21600s): 85 ; night from 22:00 (79200s): 95
        val json = """[{"seconds":21600,"value":85},{"seconds":79200,"value":95}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0)
        assertThat(s.valueAt(5 * 3600)).isEqualTo(95.0)   // before first block -> wraps to night
        assertThat(s.valueAt(12 * 3600)).isEqualTo(85.0)  // day
        assertThat(s.valueAt(23 * 3600)).isEqualTo(95.0)  // night
    }

    @Test fun blockBoundaryIsInclusiveOfStart() {
        val json = """[{"seconds":0,"value":80},{"seconds":36000,"value":90}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0)
        assertThat(s.valueAt(35999)).isEqualTo(80.0)
        assertThat(s.valueAt(36000)).isEqualTo(90.0)
    }

    @Test fun valuesAreClampedToRange() {
        // window schedule: clamp to 5..60 min
        val json = """[{"seconds":0,"value":180}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 15.0, minValue = 5.0, maxValue = 60.0)
        assertThat(s.valueAt(0)).isEqualTo(60.0)
    }

    @Test fun roundTripJson() {
        val json = """[{"seconds":0,"value":80},{"seconds":36000,"value":90}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0)
        val reparsed = GlucoseAlarmSchedule.fromJson(s.toJson(), 80.0)
        assertThat(reparsed.valueAt(36000)).isEqualTo(90.0)
        assertThat(reparsed.valueAt(0)).isEqualTo(80.0)
    }
}
