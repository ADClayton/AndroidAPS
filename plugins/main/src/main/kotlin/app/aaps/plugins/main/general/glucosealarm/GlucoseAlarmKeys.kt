package app.aaps.plugins.main.general.glucosealarm

import app.aaps.core.keys.interfaces.BooleanPreferenceKey
import app.aaps.core.keys.interfaces.IntPreferenceKey
import app.aaps.core.keys.interfaces.LongNonPreferenceKey
import app.aaps.core.keys.interfaces.StringNonPreferenceKey

enum class GlucoseAlarmBooleanKey(
    override val key: String,
    override val defaultValue: Boolean,
    override val calculatedDefaultValue: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = true
) : BooleanPreferenceKey {

    Enabled("glucose_alarm_enabled", false),
    LowWarnEnabled("glucose_alarm_low_warn_enabled", true, dependency = Enabled),
    LowUrgentEnabled("glucose_alarm_low_urgent_enabled", false, dependency = Enabled),
    HighWarnEnabled("glucose_alarm_high_warn_enabled", true, dependency = Enabled),
    HighUrgentEnabled("glucose_alarm_high_urgent_enabled", false, dependency = Enabled),
}

enum class GlucoseAlarmIntKey(
    override val key: String,
    override val min: Int,
    override val max: Int,
    override val defaultValue: Int,
    override val calculatedDefaultValue: Boolean = false,
    override val engineeringModeOnly: Boolean = false,
    override val defaultedBySM: Boolean = false,
    override val showInApsMode: Boolean = true,
    override val showInNsClientMode: Boolean = true,
    override val showInPumpControlMode: Boolean = true,
    override val dependency: BooleanPreferenceKey? = null,
    override val negativeDependency: BooleanPreferenceKey? = null,
    override val hideParentScreenIfHidden: Boolean = false,
    override val exportable: Boolean = true
) : IntPreferenceKey {

    SnoozeMinutes("glucose_alarm_snooze_minutes", min = 5, max = 240, defaultValue = 30, dependency = GlucoseAlarmBooleanKey.Enabled),
}

enum class GlucoseAlarmStringNonKey(
    override val key: String,
    override val defaultValue: String,
    override val exportable: Boolean = true
) : StringNonPreferenceKey {

    // Per bound-set time-of-day schedules. Each is a JSON array of { seconds, value(mg/dL), horizon(min) } blocks.
    LowWarnSchedule("glucose_alarm_low_warn_schedule", ""),
    LowUrgentSchedule("glucose_alarm_low_urgent_schedule", ""),
    HighWarnSchedule("glucose_alarm_high_warn_schedule", ""),
    HighUrgentSchedule("glucose_alarm_high_urgent_schedule", ""),
}

enum class GlucoseAlarmLongNonKey(
    override val key: String,
    override val defaultValue: Long,
    override val exportable: Boolean = true
) : LongNonPreferenceKey {

    // Timestamp until which the given channel is suppressed (1-min re-alarm throttle + snooze).
    NextLowAlarm("glucose_alarm_next_low", 0L),
    NextHighAlarm("glucose_alarm_next_high", 0L),
}
