package app.aaps.plugins.main.general.glucosealarm

import android.content.Context
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceManager
import androidx.preference.PreferenceScreen
import app.aaps.core.data.plugin.PluginType
import app.aaps.core.data.time.T
import app.aaps.core.interfaces.aps.GlucosePredictor
import app.aaps.core.interfaces.aps.GlucoseStatus
import app.aaps.core.interfaces.db.PersistenceLayer
import app.aaps.core.interfaces.iob.GlucoseStatusProvider
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.logging.LTag
import app.aaps.core.interfaces.notifications.Notification
import app.aaps.core.interfaces.plugin.PluginBaseWithPreferences
import app.aaps.core.interfaces.plugin.PluginDescription
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventDismissNotification
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.interfaces.rx.events.EventNewNotification
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.IntKey
import app.aaps.core.keys.UnitDoubleKey
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.validators.preferences.AdaptiveIntPreference
import app.aaps.core.validators.preferences.AdaptiveSwitchPreference
import app.aaps.core.validators.preferences.AdaptiveUnitPreference
import app.aaps.plugins.main.R
import app.aaps.plugins.main.general.overview.notifications.NotificationWithAction
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Local predictive glucose alarms (Part 2). Runs entirely on-phone so it works even when the
 * pump is out of range. Evaluates the latest BG against time-of-day low/high thresholds using the
 * shared [GlucosePredictor] (level + predictive projection), and raises persistent, snooze-able
 * notifications.
 *
 * No-data rule: if there is no fresh BG (CGM unreachable / stale) no alarm is raised - that case
 * is owned by the separate missed-BG alarm.
 */
@Singleton
class GlucoseAlarmPlugin @Inject constructor(
    aapsLogger: AAPSLogger,
    rh: ResourceHelper,
    preferences: Preferences,
    private val rxBus: RxBus,
    private val aapsSchedulers: AapsSchedulers,
    private val fabricPrivacy: FabricPrivacy,
    private val persistenceLayer: PersistenceLayer,
    private val glucoseStatusProvider: GlucoseStatusProvider,
    private val profileUtil: ProfileUtil,
    private val dateUtil: DateUtil,
    private val notificationWithActionProvider: Provider<NotificationWithAction>
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.GENERAL)
        .pluginName(R.string.glucose_alarm)
        .shortName(R.string.glucose_alarm_shortname)
        .preferencesId(PluginDescription.PREFERENCE_SCREEN)
        .description(R.string.glucose_alarm_description),
    ownPreferences = listOf(
        GlucoseAlarmBooleanKey::class.java, GlucoseAlarmIntKey::class.java,
        GlucoseAlarmStringNonKey::class.java, GlucoseAlarmLongNonKey::class.java
    ),
    aapsLogger, rh, preferences
) {

    private val disposable = CompositeDisposable()

    companion object {

        // A reading older than this is treated as "no fresh BG" -> no alarm (missed-BG alarm owns it).
        private const val STALE_MINUTES = 11L

        // While a condition stays active the alarm re-fires after this interval (persistence),
        // unless the user snoozed it for longer.
        private val RE_ALARM_MS = T.mins(5).msecs()
    }

    override fun onStart() {
        super.onStart()
        disposable += rxBus
            .toObservable(EventNewBG::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ evaluate() }, fabricPrivacy::logException)
    }

    override fun onStop() {
        disposable.clear()
        super.onStop()
    }

    /** Evaluate current BG against the thresholds and raise/clear alarms. Safe to call repeatedly. */
    fun evaluate() {
        if (!preferences.get(GlucoseAlarmBooleanKey.Enabled)) return

        val gv = persistenceLayer.getLastGlucoseValue() ?: return
        if (dateUtil.isOlderThan(gv.timestamp, STALE_MINUTES)) return // no fresh BG -> no alarm

        // Prefer a full GlucoseStatus (has trend) for prediction; fall back to a level-only status
        // built from the fresh reading when the APS-provided status is unavailable/old.
        val status: GlucoseStatus = glucoseStatusProvider.getGlucoseStatusData(allowOldData = false)
            ?: object : GlucoseStatus {
                override val glucose: Double = gv.value
                override val noise: Double = 0.0
                override val delta: Double = 0.0
                override val shortAvgDelta: Double = 0.0
                override val longAvgDelta: Double = 0.0
                override val date: Long = gv.timestamp
            }

        val horizon = preferences.get(IntKey.SafetyPredictedLowHorizon)
        val lowThresholdMgdl = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.SafetyPredictedLowThreshold))
        val highThresholdMgdl = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.GlucoseHighAlarmThreshold))
        val schedule = GlucoseAlarmSchedule.fromJson(preferences.get(GlucoseAlarmStringNonKey.Schedule), lowThresholdMgdl, highThresholdMgdl)
        val secondsOfDay = secondsOfDay()

        if (preferences.get(GlucoseAlarmBooleanKey.LowEnabled)) {
            val low = schedule.lowAt(secondsOfDay)
            val risk = GlucosePredictor.evaluateLow(status, low, horizon)
            val active = risk == GlucosePredictor.LowRisk.LOW_NOW || risk == GlucosePredictor.LowRisk.PREDICTED_LOW
            handleAlarm(isLow = true, active = active, riskLabel = risk.name)
        }
        if (preferences.get(GlucoseAlarmBooleanKey.HighEnabled)) {
            val high = schedule.highAt(secondsOfDay)
            val risk = GlucosePredictor.evaluateHigh(status, high, horizon)
            val active = risk == GlucosePredictor.HighRisk.HIGH_NOW || risk == GlucosePredictor.HighRisk.PREDICTED_HIGH
            handleAlarm(isLow = false, active = active, riskLabel = risk.name)
        }
    }

    private fun handleAlarm(isLow: Boolean, active: Boolean, riskLabel: String) {
        val id = if (isLow) Notification.GLUCOSE_ALARM_LOW else Notification.GLUCOSE_ALARM_HIGH
        val nextKey = if (isLow) GlucoseAlarmLongNonKey.NextLowAlarm else GlucoseAlarmLongNonKey.NextHighAlarm

        if (!active) {
            // Condition cleared: dismiss and reset so the next crossing alarms immediately.
            if (preferences.get(nextKey) != 0L) preferences.put(nextKey, 0L)
            rxBus.send(EventDismissNotification(id))
            return
        }
        // Suppressed by re-alarm throttle or an active snooze.
        if (preferences.get(nextKey) > dateUtil.now()) return

        aapsLogger.info(LTag.CORE, "Glucose alarm firing: ${if (isLow) "LOW" else "HIGH"} ($riskLabel)")
        val text = rh.gs(if (isLow) R.string.glucose_alarm_low_message else R.string.glucose_alarm_high_message)
        val notification = notificationWithActionProvider.get().with(id, text, Notification.URGENT, validityCheck = null)
        notification.soundId = if (isLow) R.raw.urgentalarm else app.aaps.core.ui.R.raw.alarm
        val snoozeMs = T.mins(preferences.get(GlucoseAlarmIntKey.SnoozeMinutes).toLong()).msecs()
        notification.action(app.aaps.core.ui.R.string.snooze) {
            preferences.put(nextKey, dateUtil.now() + snoozeMs)
            rxBus.send(EventDismissNotification(id))
        }
        // Persistent: re-fire after RE_ALARM_MS while the condition remains active.
        preferences.put(nextKey, dateUtil.now() + RE_ALARM_MS)
        rxBus.send(EventNewNotification(notification))
    }

    private fun secondsOfDay(): Int {
        val cal = Calendar.getInstance()
        cal.timeInMillis = dateUtil.now()
        return cal.get(Calendar.HOUR_OF_DAY) * 3600 + cal.get(Calendar.MINUTE) * 60 + cal.get(Calendar.SECOND)
    }

    override fun addPreferenceScreen(preferenceManager: PreferenceManager, parent: PreferenceScreen, context: Context, requiredKey: String?) {
        if (requiredKey != null) return

        val category = PreferenceCategory(context)
        parent.addPreference(category)
        category.apply {
            key = "glucose_alarm_settings"
            title = rh.gs(R.string.glucose_alarm)
            initialExpandedChildrenCount = 0
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.Enabled, title = R.string.glucose_alarm_enabled_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.LowEnabled, title = R.string.glucose_alarm_low_enabled_title))
            addPreference(AdaptiveUnitPreference(ctx = context, unitKey = UnitDoubleKey.SafetyPredictedLowThreshold, title = R.string.glucose_alarm_low_threshold_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.HighEnabled, title = R.string.glucose_alarm_high_enabled_title))
            addPreference(AdaptiveUnitPreference(ctx = context, unitKey = UnitDoubleKey.GlucoseHighAlarmThreshold, title = R.string.glucose_alarm_high_threshold_title))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = IntKey.SafetyPredictedLowHorizon, title = R.string.glucose_alarm_horizon_title))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = GlucoseAlarmIntKey.SnoozeMinutes, title = R.string.glucose_alarm_snooze_title))
        }
    }
}
