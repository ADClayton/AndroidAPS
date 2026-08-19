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
 * Time-of-day editor for the four glucose-alarm bound-sets (low/high × warning/urgent). Each set
 * is one [TimeListEdit] table with a threshold column (data1, in display units) and a prediction
 * window column (data2, minutes). Thresholds are stored internally as mg/dL.
 */
class GlucoseAlarmFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var preferences: Preferences

    private var _binding: GlucoseAlarmFragmentBinding? = null
    private val binding get() = _binding!!

    // Per-table live JSONArrays that TimeListEdit mutates in place: key -> (thresholds, windows)
    private val tables = HashMap<GlucoseAlarmStringNonKey, Pair<JSONArray, JSONArray>>()

    private companion object {

        const val HORIZON_DEF = 15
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
        // low thresholds: 40..120 mg/dL, high thresholds: 100..300 mg/dL, window 5..60 min
        setupTable(GlucoseAlarmStringNonKey.LowWarnSchedule, R.id.glucose_alarm_low_warn_holder, rh.gs(R.string.glucose_alarm_low_warn_title), LOW_WARN_DEF, 40.0, 120.0)
        setupTable(GlucoseAlarmStringNonKey.LowUrgentSchedule, R.id.glucose_alarm_low_urgent_holder, rh.gs(R.string.glucose_alarm_low_urgent_title), LOW_URGENT_DEF, 40.0, 120.0)
        setupTable(GlucoseAlarmStringNonKey.HighWarnSchedule, R.id.glucose_alarm_high_warn_holder, rh.gs(R.string.glucose_alarm_high_warn_title), HIGH_WARN_DEF, 100.0, 300.0)
        setupTable(GlucoseAlarmStringNonKey.HighUrgentSchedule, R.id.glucose_alarm_high_urgent_holder, rh.gs(R.string.glucose_alarm_high_urgent_title), HIGH_URGENT_DEF, 100.0, 300.0)
    }

    private fun setupTable(key: GlucoseAlarmStringNonKey, holderId: Int, label: String, defThresholdMgdl: Double, thLowMgdl: Double, thHighMgdl: Double) {
        val units = profileUtil.units
        val mgdl = units == GlucoseUnit.MGDL
        val schedule = GlucoseAlarmSchedule.fromJson(preferences.get(key), defThresholdMgdl, HORIZON_DEF)

        val thresholds = JSONArray()
        val windows = JSONArray()
        for (b in schedule.blocks) {
            thresholds.put(item(b.startSeconds, profileUtil.fromMgdlToUnits(b.thresholdMgdl, units)))
            windows.put(item(b.startSeconds, b.horizonMin.toDouble()))
        }
        tables[key] = thresholds to windows

        val range1 = doubleArrayOf(profileUtil.fromMgdlToUnits(thLowMgdl, units), profileUtil.fromMgdlToUnits(thHighMgdl, units))
        val range2 = doubleArrayOf(5.0, 60.0)
        val step = if (mgdl) 1.0 else 0.1
        val format = if (mgdl) DecimalFormat("0") else DecimalFormat("0.0")

        TimeListEdit(
            requireContext(), aapsLogger, dateUtil, requireView(),
            holderId, key.name, label,
            thresholds, windows, range1, range2, step, format,
            Runnable { persist(key) }
        )
    }

    private fun item(seconds: Int, value: Double): JSONObject {
        val hour = seconds / 3600
        return JSONObject()
            .put("time", DecimalFormat("00").format(hour.toLong()) + ":00")
            .put("timeAsSeconds", seconds)
            .put("value", value)
    }

    private fun persist(key: GlucoseAlarmStringNonKey) {
        val (thresholds, windows) = tables[key] ?: return
        val units = profileUtil.units
        val arr = JSONArray()
        for (i in 0 until thresholds.length()) {
            val th = thresholds.getJSONObject(i)
            val wi = windows.getJSONObject(i)
            val seconds = th.getInt("timeAsSeconds")
            val mgdl = profileUtil.convertToMgdl(th.getDouble("value"), units)
            val window = wi.getDouble("value").toInt()
            arr.put(JSONObject().put("seconds", seconds).put("value", mgdl).put("horizon", window))
        }
        preferences.put(key, arr.toString())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
