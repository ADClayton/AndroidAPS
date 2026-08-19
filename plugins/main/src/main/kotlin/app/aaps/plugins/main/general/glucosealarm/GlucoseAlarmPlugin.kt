package app.aaps.plugins.main.general.glucosealarm

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.PowerManager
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
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.rx.AapsSchedulers
import app.aaps.core.interfaces.rx.bus.RxBus
import app.aaps.core.interfaces.rx.events.EventDismissNotification
import app.aaps.core.interfaces.rx.events.EventNewBG
import app.aaps.core.interfaces.rx.events.EventNewNotification
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.interfaces.utils.fabric.FabricPrivacy
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.core.ui.toast.ToastUtils
import app.aaps.core.validators.preferences.AdaptiveIntPreference
import app.aaps.core.validators.preferences.AdaptiveSwitchPreference
import app.aaps.plugins.main.R
import app.aaps.plugins.main.general.overview.notifications.NotificationWithAction
import io.reactivex.rxjava3.disposables.CompositeDisposable
import io.reactivex.rxjava3.kotlin.plusAssign
import java.util.Calendar
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton

/**
 * Local predictive glucose alarms with a two-tier (warning / urgent) system per side.
 *
 * Each of the four bound-sets has a time-of-day threshold schedule (mg/dL) and a separate
 * time-of-day prediction-window schedule (minutes). Warning = 2 beeps, urgent = 3 beeps (one-shot
 * WAV via ToastUtils, not the looping alarm service). A silent notification carries the banner +
 * Snooze. While actively due the beep repeats once a minute until snoozed; escalation warning->
 * urgent breaks an active snooze (last-fired tier is persisted so this survives a restart). A
 * partial wakelock is held only while actively beeping. Warning alarms are suppressed when BG is
 * trending back in range (low & rising / high & falling); urgent is never suppressed. No fresh BG
 * -> no alarm.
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
    private val dateUtil: DateUtil,
    private val context: Context,
    private val notificationWithActionProvider: Provider<NotificationWithAction>
) : PluginBaseWithPreferences(
    pluginDescription = PluginDescription()
        .mainType(PluginType.GENERAL)
        .fragmentClass(GlucoseAlarmFragment::class.java.name)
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

    private enum class Tier { NONE, WARNING, URGENT }

    private val disposable = CompositeDisposable()
    private var handler: Handler? = null
    private var wakeLock: PowerManager.WakeLock? = null

    companion object {

        private const val STALE_MINUTES = 11L
        private val RE_ALARM_MS = T.mins(1).msecs()   // repeat beep once a minute while due
        private val TICK_MS = T.secs(60).msecs()

        private const val LOW_WARN_DEF = 80.0
        private const val LOW_URGENT_DEF = 60.0
        private const val HIGH_WARN_DEF = 180.0
        private const val HIGH_URGENT_DEF = 250.0
        private const val WINDOW_DEF = 15.0
        private const val WINDOW_MIN = 5.0
        private const val WINDOW_MAX = 60.0
    }

    private var refreshLoop: Runnable = Runnable { }

    init {
        refreshLoop = Runnable {
            try {
                evaluate()
            } finally {
                handler?.postDelayed(refreshLoop, TICK_MS)
            }
        }
    }

    @SuppressLint("WakelockTimeout")
    override fun onStart() {
        super.onStart()
        handler = Handler(HandlerThread(this::class.simpleName + "Handler").also { it.start() }.looper)
        disposable += rxBus
            .toObservable(EventNewBG::class.java)
            .observeOn(aapsSchedulers.io)
            .subscribe({ handler?.post { evaluate() } }, fabricPrivacy::logException)
        handler?.postDelayed(refreshLoop, TICK_MS)
    }

    override fun onStop() {
        disposable.clear()
        handler?.removeCallbacksAndMessages(null)
        handler?.looper?.quit()
        handler = null
        releaseWake()
        super.onStop()
    }

    /** Evaluate current BG against both tiers on each side and raise/clear/repeat alarms. */
    fun evaluate() {
        if (handler == null) return
        try {
            if (!preferences.get(GlucoseAlarmBooleanKey.Enabled)) {
                clearChannel(isLow = true); clearChannel(isLow = false); releaseWake(); return
            }
            val gv = persistenceLayer.getLastGlucoseValue()
            if (gv == null || dateUtil.isOlderThan(gv.timestamp, STALE_MINUTES)) {
                clearChannel(isLow = true); clearChannel(isLow = false); releaseWake(); return
            }
            // Always evaluate the freshest reading's level; use trend only if the APS status is fresh.
            val provided = glucoseStatusProvider.getGlucoseStatusData(allowOldData = false)
            val delta = if (provided != null && !dateUtil.isOlderThan(provided.date, STALE_MINUTES)) provided.shortAvgDelta else 0.0
            val status: GlucoseStatus = object : GlucoseStatus {
                override val glucose: Double = gv.value
                override val noise: Double = 0.0
                override val delta: Double = delta
                override val shortAvgDelta: Double = delta
                override val longAvgDelta: Double = delta
                override val date: Long = gv.timestamp
            }
            val sec = secondsOfDay()
            val lowTier = lowTier(status, sec)
            val highTier = highTier(status, sec)
            handleChannel(isLow = true, tier = lowTier)
            handleChannel(isLow = false, tier = highTier)
            updateWakeLock(lowTier, highTier)
        } catch (t: Throwable) {
            aapsLogger.error(LTag.CORE, "Glucose alarm evaluate failed", t)
            releaseWake()
        }
    }

    private fun lowTier(status: GlucoseStatus, sec: Int): Tier = when {
        // Urgent always sounds (no trend suppression); warning is suppressed while recovering.
        preferences.get(GlucoseAlarmBooleanKey.LowUrgentEnabled) &&
            isLow(status, GlucoseAlarmStringNonKey.LowUrgentThreshold, GlucoseAlarmStringNonKey.LowUrgentWindow, LOW_URGENT_DEF, sec, suppressWhenRecovering = false) -> Tier.URGENT

        preferences.get(GlucoseAlarmBooleanKey.LowWarnEnabled) &&
            isLow(status, GlucoseAlarmStringNonKey.LowWarnThreshold, GlucoseAlarmStringNonKey.LowWarnWindow, LOW_WARN_DEF, sec, suppressWhenRecovering = true) -> Tier.WARNING

        else                                                                                                                                                    -> Tier.NONE
    }

    private fun highTier(status: GlucoseStatus, sec: Int): Tier = when {
        preferences.get(GlucoseAlarmBooleanKey.HighUrgentEnabled) &&
            isHigh(status, GlucoseAlarmStringNonKey.HighUrgentThreshold, GlucoseAlarmStringNonKey.HighUrgentWindow, HIGH_URGENT_DEF, sec, suppressWhenRecovering = false) -> Tier.URGENT

        preferences.get(GlucoseAlarmBooleanKey.HighWarnEnabled) &&
            isHigh(status, GlucoseAlarmStringNonKey.HighWarnThreshold, GlucoseAlarmStringNonKey.HighWarnWindow, HIGH_WARN_DEF, sec, suppressWhenRecovering = true) -> Tier.WARNING

        else                                                                                                                                                        -> Tier.NONE
    }

    private fun windowAt(key: GlucoseAlarmStringNonKey, sec: Int): Int =
        GlucoseAlarmSchedule.fromJson(preferences.get(key), WINDOW_DEF, WINDOW_MIN, WINDOW_MAX).valueAt(sec).toInt()

    private fun isLow(status: GlucoseStatus, thresholdKey: GlucoseAlarmStringNonKey, windowKey: GlucoseAlarmStringNonKey, def: Double, sec: Int, suppressWhenRecovering: Boolean): Boolean {
        val threshold = GlucoseAlarmSchedule.fromJson(preferences.get(thresholdKey), def).valueAt(sec)
        if (threshold <= 0.0) return false
        val risk = GlucosePredictor.evaluateLow(status, threshold, windowAt(windowKey, sec))
        if (risk != GlucosePredictor.LowRisk.LOW_NOW && risk != GlucosePredictor.LowRisk.PREDICTED_LOW) return false
        // Don't alarm a currently-low reading that is already recovering (rising). PREDICTED_LOW
        // only occurs while falling, so it is never suppressed.
        if (suppressWhenRecovering && risk == GlucosePredictor.LowRisk.LOW_NOW && status.shortAvgDelta > 0.0) return false
        return true
    }

    private fun isHigh(status: GlucoseStatus, thresholdKey: GlucoseAlarmStringNonKey, windowKey: GlucoseAlarmStringNonKey, def: Double, sec: Int, suppressWhenRecovering: Boolean): Boolean {
        val threshold = GlucoseAlarmSchedule.fromJson(preferences.get(thresholdKey), def).valueAt(sec)
        if (threshold <= 0.0) return false
        val risk = GlucosePredictor.evaluateHigh(status, threshold, windowAt(windowKey, sec))
        if (risk != GlucosePredictor.HighRisk.HIGH_NOW && risk != GlucosePredictor.HighRisk.PREDICTED_HIGH) return false
        if (suppressWhenRecovering && risk == GlucosePredictor.HighRisk.HIGH_NOW && status.shortAvgDelta < 0.0) return false
        return true
    }

    private fun clearChannel(isLow: Boolean) = handleChannel(isLow, Tier.NONE)

    private fun handleChannel(isLow: Boolean, tier: Tier) {
        val id = if (isLow) Notification.GLUCOSE_ALARM_LOW else Notification.GLUCOSE_ALARM_HIGH
        val nextKey = if (isLow) GlucoseAlarmLongNonKey.NextLowAlarm else GlucoseAlarmLongNonKey.NextHighAlarm
        val tierKey = if (isLow) GlucoseAlarmLongNonKey.LastLowTier else GlucoseAlarmLongNonKey.LastHighTier

        if (tier == Tier.NONE) {
            if (preferences.get(tierKey) != 0L) preferences.put(tierKey, 0L)
            if (preferences.get(nextKey) != 0L) preferences.put(nextKey, 0L)
            rxBus.send(EventDismissNotification(id))
            return
        }

        val now = dateUtil.now()
        val lastTier = preferences.get(tierKey).toInt()
        val escalated = tier.ordinal > lastTier
        // Suppressed while within the 1-min repeat window or an active snooze, unless escalating.
        if (!escalated && preferences.get(nextKey) > now) return

        aapsLogger.info(LTag.CORE, "Glucose alarm firing: ${if (isLow) "LOW" else "HIGH"} $tier")
        playSound(soundFor(isLow, tier))

        val text = rh.gs(if (isLow) R.string.glucose_alarm_low_message else R.string.glucose_alarm_high_message)
        val notification = notificationWithActionProvider.get().with(id, text, Notification.URGENT, validityCheck = null)
        val snoozeMs = T.mins(preferences.get(GlucoseAlarmIntKey.SnoozeMinutes).toLong()).msecs()
        notification.action(app.aaps.core.ui.R.string.snooze) {
            preferences.put(nextKey, dateUtil.now() + snoozeMs)
            rxBus.send(EventDismissNotification(id))
        }
        rxBus.send(EventNewNotification(notification))

        preferences.put(tierKey, tier.ordinal.toLong())
        // Never shorten a concurrent snooze set from the UI thread; escalation resets the window.
        val newNext = now + RE_ALARM_MS
        preferences.put(nextKey, if (escalated) newNext else maxOf(newNext, preferences.get(nextKey)))
    }

    private fun updateWakeLock(lowTier: Tier, highTier: Tier) {
        val now = dateUtil.now()
        val lowBeeping = lowTier != Tier.NONE && preferences.get(GlucoseAlarmLongNonKey.NextLowAlarm) <= now + TICK_MS
        val highBeeping = highTier != Tier.NONE && preferences.get(GlucoseAlarmLongNonKey.NextHighAlarm) <= now + TICK_MS
        if (lowBeeping || highBeeping) acquireWake() else releaseWake()
    }

    private fun soundFor(isLow: Boolean, tier: Tier): Int = when {
        isLow && tier == Tier.URGENT -> R.raw.glucose_alarm_low_urgent
        isLow                        -> R.raw.glucose_alarm_low
        tier == Tier.URGENT          -> R.raw.glucose_alarm_high_urgent
        else                         -> R.raw.glucose_alarm_high
    }

    private fun playSound(soundId: Int) {
        try {
            ToastUtils.playSound(context, soundId)
        } catch (e: Exception) {
            aapsLogger.error(LTag.CORE, "Glucose alarm playSound failed", e)
        }
    }

    private fun secondsOfDay(): Int {
        val cal = Calendar.getInstance()
        cal.timeInMillis = dateUtil.now()
        return cal.get(Calendar.HOUR_OF_DAY) * 3600 + cal.get(Calendar.MINUTE) * 60 + cal.get(Calendar.SECOND)
    }

    @SuppressLint("WakelockTimeout")
    private fun acquireWake() {
        if (wakeLock == null)
            wakeLock = (context.getSystemService(Context.POWER_SERVICE) as PowerManager?)
                ?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "AAPS:GlucoseAlarmPlugin")
        if (wakeLock?.isHeld != true) wakeLock?.acquire()
    }

    private fun releaseWake() {
        if (wakeLock?.isHeld == true) wakeLock?.release()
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
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.LowWarnEnabled, title = R.string.glucose_alarm_low_warn_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.LowUrgentEnabled, title = R.string.glucose_alarm_low_urgent_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.HighWarnEnabled, title = R.string.glucose_alarm_high_warn_title))
            addPreference(AdaptiveSwitchPreference(ctx = context, booleanKey = GlucoseAlarmBooleanKey.HighUrgentEnabled, title = R.string.glucose_alarm_high_urgent_title))
            addPreference(AdaptiveIntPreference(ctx = context, intKey = GlucoseAlarmIntKey.SnoozeMinutes, title = R.string.glucose_alarm_snooze_title))
        }
    }
}
