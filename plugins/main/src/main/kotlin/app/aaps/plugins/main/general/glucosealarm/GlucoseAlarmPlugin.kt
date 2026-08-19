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
 * Each of the four bound-sets (low-warning, low-urgent, high-warning, high-urgent) has its own
 * time-of-day schedule of {threshold, prediction-window}. Crossing a warning bound plays 2 beeps;
 * crossing the more extreme urgent bound plays 3 beeps (same pitch: C5 for low, F6 for high).
 * While a channel is active the beep repeats once a minute until snoozed; escalation from warning
 * to urgent breaks an active snooze. No fresh BG -> no alarm (owned by the missed-BG alarm).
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

    // In-memory severity of the last fired alarm per channel; used to break snooze on escalation.
    @Volatile private var lastLowTier = 0
    @Volatile private var lastHighTier = 0

    private val refreshLoop = Runnable { evaluateAndReschedule() }

    companion object {

        private const val STALE_MINUTES = 11L
        private val RE_ALARM_MS = T.mins(1).msecs()      // repeat beep once a minute while active
        private val TICK_MS = T.secs(60).msecs()

        // Defaults used when a schedule has never been configured.
        private const val LOW_WARN_DEF = 80.0
        private const val LOW_URGENT_DEF = 60.0
        private const val HIGH_WARN_DEF = 180.0
        private const val HIGH_URGENT_DEF = 250.0
        private const val HORIZON_DEF = 15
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

    private fun evaluateAndReschedule() {
        try {
            evaluate()
        } finally {
            handler?.postDelayed(refreshLoop, TICK_MS)
        }
    }

    /** Evaluate current BG against both tiers on each side and raise/clear/repeat alarms. */
    fun evaluate() {
        if (!preferences.get(GlucoseAlarmBooleanKey.Enabled)) {
            clearChannel(isLow = true); clearChannel(isLow = false); releaseWake(); return
        }
        val gv = persistenceLayer.getLastGlucoseValue()
        if (gv == null || dateUtil.isOlderThan(gv.timestamp, STALE_MINUTES)) {
            // No fresh BG -> no alarm; the missed-BG alarm owns the no-data case.
            clearChannel(isLow = true); clearChannel(isLow = false); releaseWake(); return
        }
        val status: GlucoseStatus = glucoseStatusProvider.getGlucoseStatusData(allowOldData = false)
            ?: object : GlucoseStatus {
                override val glucose: Double = gv.value
                override val noise: Double = 0.0
                override val delta: Double = 0.0
                override val shortAvgDelta: Double = 0.0
                override val longAvgDelta: Double = 0.0
                override val date: Long = gv.timestamp
            }
        val sec = secondsOfDay()
        val lowTier = lowTier(status, sec)
        val highTier = highTier(status, sec)
        handleChannel(isLow = true, tier = lowTier)
        handleChannel(isLow = false, tier = highTier)
        if (lowTier != Tier.NONE || highTier != Tier.NONE) acquireWake() else releaseWake()
    }

    private fun lowTier(status: GlucoseStatus, sec: Int): Tier = when {
        // Urgent always sounds (no trend suppression); warning is suppressed while recovering.
        preferences.get(GlucoseAlarmBooleanKey.LowUrgentEnabled) &&
            isLow(status, GlucoseAlarmStringNonKey.LowUrgentSchedule, LOW_URGENT_DEF, sec, suppressWhenRecovering = false) -> Tier.URGENT

        preferences.get(GlucoseAlarmBooleanKey.LowWarnEnabled) &&
            isLow(status, GlucoseAlarmStringNonKey.LowWarnSchedule, LOW_WARN_DEF, sec, suppressWhenRecovering = true)      -> Tier.WARNING

        else                                                                                                             -> Tier.NONE
    }

    private fun highTier(status: GlucoseStatus, sec: Int): Tier = when {
        preferences.get(GlucoseAlarmBooleanKey.HighUrgentEnabled) &&
            isHigh(status, GlucoseAlarmStringNonKey.HighUrgentSchedule, HIGH_URGENT_DEF, sec, suppressWhenRecovering = false) -> Tier.URGENT

        preferences.get(GlucoseAlarmBooleanKey.HighWarnEnabled) &&
            isHigh(status, GlucoseAlarmStringNonKey.HighWarnSchedule, HIGH_WARN_DEF, sec, suppressWhenRecovering = true)      -> Tier.WARNING

        else                                                                                                                -> Tier.NONE
    }

    private fun isLow(status: GlucoseStatus, key: GlucoseAlarmStringNonKey, def: Double, sec: Int, suppressWhenRecovering: Boolean): Boolean {
        val sched = GlucoseAlarmSchedule.fromJson(preferences.get(key), def, HORIZON_DEF)
        val threshold = sched.thresholdAt(sec)
        if (threshold <= 0.0) return false
        val risk = GlucosePredictor.evaluateLow(status, threshold, sched.horizonAt(sec))
        if (risk != GlucosePredictor.LowRisk.LOW_NOW && risk != GlucosePredictor.LowRisk.PREDICTED_LOW) return false
        // Don't alarm a currently-low reading that is already recovering (rising). A PREDICTED_LOW
        // only occurs while falling, so it is never suppressed.
        if (suppressWhenRecovering && risk == GlucosePredictor.LowRisk.LOW_NOW && status.shortAvgDelta > 0.0) return false
        return true
    }

    private fun isHigh(status: GlucoseStatus, key: GlucoseAlarmStringNonKey, def: Double, sec: Int, suppressWhenRecovering: Boolean): Boolean {
        val sched = GlucoseAlarmSchedule.fromJson(preferences.get(key), def, HORIZON_DEF)
        val threshold = sched.thresholdAt(sec)
        if (threshold <= 0.0) return false
        val risk = GlucosePredictor.evaluateHigh(status, threshold, sched.horizonAt(sec))
        if (risk != GlucosePredictor.HighRisk.HIGH_NOW && risk != GlucosePredictor.HighRisk.PREDICTED_HIGH) return false
        // Don't alarm a currently-high reading that is already recovering (falling).
        if (suppressWhenRecovering && risk == GlucosePredictor.HighRisk.HIGH_NOW && status.shortAvgDelta < 0.0) return false
        return true
    }

    private fun clearChannel(isLow: Boolean) = handleChannel(isLow, Tier.NONE)

    private fun handleChannel(isLow: Boolean, tier: Tier) {
        val id = if (isLow) Notification.GLUCOSE_ALARM_LOW else Notification.GLUCOSE_ALARM_HIGH
        val nextKey = if (isLow) GlucoseAlarmLongNonKey.NextLowAlarm else GlucoseAlarmLongNonKey.NextHighAlarm

        if (tier == Tier.NONE) {
            if (isLow) lastLowTier = 0 else lastHighTier = 0
            if (preferences.get(nextKey) != 0L) preferences.put(nextKey, 0L)
            rxBus.send(EventDismissNotification(id))
            return
        }

        val lastTier = if (isLow) lastLowTier else lastHighTier
        val escalated = tier.ordinal > lastTier
        // Suppressed while within the 1-min repeat window or an active snooze, unless escalating.
        if (!escalated && preferences.get(nextKey) > dateUtil.now()) return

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

        if (isLow) lastLowTier = tier.ordinal else lastHighTier = tier.ordinal
        preferences.put(nextKey, dateUtil.now() + RE_ALARM_MS)
    }

    private fun soundFor(isLow: Boolean, tier: Tier): Int = when {
        isLow && tier == Tier.URGENT  -> R.raw.glucose_alarm_low_urgent
        isLow                         -> R.raw.glucose_alarm_low
        tier == Tier.URGENT           -> R.raw.glucose_alarm_high_urgent
        else                          -> R.raw.glucose_alarm_high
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
