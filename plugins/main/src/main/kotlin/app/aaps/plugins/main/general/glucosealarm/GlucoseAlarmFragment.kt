package app.aaps.plugins.main.general.glucosealarm

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.logging.AAPSLogger
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.DateUtil
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.main.R
import app.aaps.plugins.main.databinding.GlucoseAlarmFragmentBinding
import app.aaps.plugins.main.profile.ui.TimeListEdit
import dagger.android.support.DaggerFragment
import org.json.JSONArray
import org.json.JSONObject
import java.text.DecimalFormat
import javax.inject.Inject

/**
 * Time-of-day editor for the glucose-alarm bound-sets. Each bound-set (low/high × warning/urgent)
 * gets two single-column [TimeListEdit] tables: one for the threshold (mg/dL, shown in display
 * units) and one for the prediction window (minutes). Single-column tables avoid the low<=high
 * coupling of the two-column mode and let each column use its own step/format.
 */
class GlucoseAlarmFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var preferences: Preferences

    private var _binding: GlucoseAlarmFragmentBinding? = null
    private val binding get() = _binding!!

    // Live JSONArrays TimeListEdit mutates in place: threshold keys convert units on save, window keys don't.
    private val thresholdTables = HashMap<GlucoseAlarmStringNonKey, JSONArray>()
    private val windowTables = HashMap<GlucoseAlarmStringNonKey, JSONArray>()

    private companion object {

        const val WINDOW_DEF = 15.0
        const val LOW_WARN_DEF = 80.0
        const val LOW_URGENT_DEF = 60.0
        const val HIGH_WARN_DEF = 180.0
        const val HIGH_URGENT_DEF = 250.0
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = GlucoseAlarmFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        val thr = rh.gs(R.string.glucose_alarm_threshold_label)
        val win = rh.gs(R.string.glucose_alarm_window_label)
        val lw = rh.gs(R.string.glucose_alarm_low_warn_title)
        val lu = rh.gs(R.string.glucose_alarm_low_urgent_title)
        val hw = rh.gs(R.string.glucose_alarm_high_warn_title)
        val hu = rh.gs(R.string.glucose_alarm_high_urgent_title)

        setupThresholdTable(GlucoseAlarmStringNonKey.LowWarnThreshold, R.id.glucose_alarm_low_warn_threshold_holder, "$lw – $thr", LOW_WARN_DEF, 40.0, 120.0)
        setupWindowTable(GlucoseAlarmStringNonKey.LowWarnWindow, R.id.glucose_alarm_low_warn_window_holder, "$lw – $win")
        setupThresholdTable(GlucoseAlarmStringNonKey.LowUrgentThreshold, R.id.glucose_alarm_low_urgent_threshold_holder, "$lu – $thr", LOW_URGENT_DEF, 40.0, 120.0)
        setupWindowTable(GlucoseAlarmStringNonKey.LowUrgentWindow, R.id.glucose_alarm_low_urgent_window_holder, "$lu – $win")
        setupThresholdTable(GlucoseAlarmStringNonKey.HighWarnThreshold, R.id.glucose_alarm_high_warn_threshold_holder, "$hw – $thr", HIGH_WARN_DEF, 100.0, 300.0)
        setupWindowTable(GlucoseAlarmStringNonKey.HighWarnWindow, R.id.glucose_alarm_high_warn_window_holder, "$hw – $win")
        setupThresholdTable(GlucoseAlarmStringNonKey.HighUrgentThreshold, R.id.glucose_alarm_high_urgent_threshold_holder, "$hu – $thr", HIGH_URGENT_DEF, 100.0, 300.0)
        setupWindowTable(GlucoseAlarmStringNonKey.HighUrgentWindow, R.id.glucose_alarm_high_urgent_window_holder, "$hu – $win")
    }

    private fun setupThresholdTable(key: GlucoseAlarmStringNonKey, holderId: Int, label: String, defMgdl: Double, lowMgdl: Double, highMgdl: Double) {
        val units = profileUtil.units
        val mgdl = units == GlucoseUnit.MGDL
        val schedule = GlucoseAlarmSchedule.fromJson(preferences.get(key), defMgdl)
        val data = JSONArray()
        for (b in schedule.blocks) data.put(item(b.startSeconds, profileUtil.fromMgdlToUnits(b.value, units)))
        thresholdTables[key] = data
        val range = doubleArrayOf(profileUtil.fromMgdlToUnits(lowMgdl, units), profileUtil.fromMgdlToUnits(highMgdl, units))
        val step = if (mgdl) 1.0 else 0.1
        val format = if (mgdl) DecimalFormat("0") else DecimalFormat("0.0")
        TimeListEdit(requireContext(), aapsLogger, dateUtil, requireView(), holderId, key.name, label, data, null, range, null, step, format, Runnable { persistThreshold(key) })
    }

    private fun setupWindowTable(key: GlucoseAlarmStringNonKey, holderId: Int, label: String) {
        val schedule = GlucoseAlarmSchedule.fromJson(preferences.get(key), WINDOW_DEF, 5.0, 60.0)
        val data = JSONArray()
        for (b in schedule.blocks) data.put(item(b.startSeconds, b.value))
        windowTables[key] = data
        TimeListEdit(requireContext(), aapsLogger, dateUtil, requireView(), holderId, key.name, label, data, null, doubleArrayOf(5.0, 60.0), null, 1.0, DecimalFormat("0"), Runnable { persistWindow(key) })
    }

    private fun item(seconds: Int, value: Double): JSONObject {
        val hour = seconds / 3600
        return JSONObject()
            .put("time", DecimalFormat("00").format(hour.toLong()) + ":00")
            .put("timeAsSeconds", seconds)
            .put("value", value)
    }

    private fun persistThreshold(key: GlucoseAlarmStringNonKey) {
        val data = thresholdTables[key] ?: return
        val units = profileUtil.units
        val arr = JSONArray()
        for (i in 0 until data.length()) {
            val o = data.getJSONObject(i)
            arr.put(JSONObject().put("seconds", o.getInt("timeAsSeconds")).put("value", profileUtil.convertToMgdl(o.getDouble("value"), units)))
        }
        preferences.put(key, arr.toString())
    }

    private fun persistWindow(key: GlucoseAlarmStringNonKey) {
        val data = windowTables[key] ?: return
        val arr = JSONArray()
        for (i in 0 until data.length()) {
            val o = data.getJSONObject(i)
            arr.put(JSONObject().put("seconds", o.getInt("timeAsSeconds")).put("value", o.getDouble("value").toInt()))
        }
        preferences.put(key, arr.toString())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
