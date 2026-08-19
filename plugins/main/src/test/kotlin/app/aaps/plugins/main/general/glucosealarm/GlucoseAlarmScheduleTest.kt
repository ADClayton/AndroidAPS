package app.aaps.plugins.main.general.glucosealarm

import com.google.common.truth.Truth.assertThat
import org.junit.jupiter.api.Test

class GlucoseAlarmScheduleTest {

    @Test fun emptyJsonYieldsDefaultAllDayBlock() {
        val s = GlucoseAlarmSchedule.fromJson("", 80.0, 15)
        assertThat(s.thresholdAt(0)).isEqualTo(80.0)
        assertThat(s.horizonAt(43200)).isEqualTo(15)
        assertThat(s.thresholdAt(86399)).isEqualTo(80.0)
    }

    @Test fun nullJsonYieldsDefault() {
        val s = GlucoseAlarmSchedule.fromJson(null, 70.0, 20)
        assertThat(s.thresholdAt(12345)).isEqualTo(70.0)
        assertThat(s.horizonAt(12345)).isEqualTo(20)
    }

    @Test fun corruptJsonFallsBackToDefault() {
        val s = GlucoseAlarmSchedule.fromJson("not json {", 80.0, 15)
        assertThat(s.thresholdAt(0)).isEqualTo(80.0)
        assertThat(s.horizonAt(0)).isEqualTo(15)
    }

    @Test fun twoBlocksSelectThresholdAndHorizonByTimeOfDay() {
        // day from 06:00 (21600s): 85 mg/dL, 10 min ; night from 22:00 (79200s): 95 mg/dL, 30 min
        val json = """[
            {"seconds":21600,"value":85,"horizon":10},
            {"seconds":79200,"value":95,"horizon":30}
        ]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0, 15)
        // 05:00 -> before first defined block -> wraps to last (night) block
        assertThat(s.thresholdAt(5 * 3600)).isEqualTo(95.0)
        assertThat(s.horizonAt(5 * 3600)).isEqualTo(30)
        // 12:00 -> day block
        assertThat(s.thresholdAt(12 * 3600)).isEqualTo(85.0)
        assertThat(s.horizonAt(12 * 3600)).isEqualTo(10)
        // 23:00 -> night block
        assertThat(s.thresholdAt(23 * 3600)).isEqualTo(95.0)
        assertThat(s.horizonAt(23 * 3600)).isEqualTo(30)
    }

    @Test fun blockBoundaryIsInclusiveOfStart() {
        val json = """[{"seconds":0,"value":80,"horizon":15},{"seconds":36000,"value":90,"horizon":25}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0, 15)
        assertThat(s.thresholdAt(35999)).isEqualTo(80.0)
        assertThat(s.thresholdAt(36000)).isEqualTo(90.0)
        assertThat(s.horizonAt(36000)).isEqualTo(25)
    }

    @Test fun missingHorizonUsesDefault() {
        val json = """[{"seconds":0,"value":80}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0, 18)
        assertThat(s.horizonAt(0)).isEqualTo(18)
    }

    @Test fun roundTripJson() {
        val json = """[{"seconds":0,"value":80,"horizon":15},{"seconds":36000,"value":90,"horizon":25}]"""
        val s = GlucoseAlarmSchedule.fromJson(json, 80.0, 15)
        val reparsed = GlucoseAlarmSchedule.fromJson(s.toJson(), 80.0, 15)
        assertThat(reparsed.thresholdAt(36000)).isEqualTo(90.0)
        assertThat(reparsed.horizonAt(36000)).isEqualTo(25)
    }
}
