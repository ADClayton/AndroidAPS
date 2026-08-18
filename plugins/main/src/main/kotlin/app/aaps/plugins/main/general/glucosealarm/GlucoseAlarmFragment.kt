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
import app.aaps.core.keys.UnitDoubleKey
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
 * Time-of-day editor for the low/high glucose alarm schedule. Reuses [TimeListEdit] (the profile
 * target-range editor) with data1 = low thresholds and data2 = high thresholds per block.
 * Values are shown/entered in the user's display units and stored internally as mg/dL.
 */
class GlucoseAlarmFragment : DaggerFragment() {

    @Inject lateinit var aapsLogger: AAPSLogger
    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var dateUtil: DateUtil
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var preferences: Preferences

    private var _binding: GlucoseAlarmFragmentBinding? = null
    private val binding get() = _binding!!

    private var lowData: JSONArray = JSONArray()
    private var highData: JSONArray = JSONArray()

    private val save = Runnable { persistSchedule() }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = GlucoseAlarmFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        build()
    }

    private fun build() {
        val units = profileUtil.units
        val lowDefaultMgdl = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.SafetyPredictedLowThreshold))
        val highDefaultMgdl = profileUtil.convertToMgdlDetect(preferences.get(UnitDoubleKey.GlucoseHighAlarmThreshold))
        val schedule = GlucoseAlarmSchedule.fromJson(preferences.get(GlucoseAlarmStringNonKey.Schedule), lowDefaultMgdl, highDefaultMgdl)

        lowData = JSONArray()
        highData = JSONArray()
        for (b in schedule.blocks) {
            lowData.put(item(b.startSeconds, profileUtil.fromMgdlToUnits(b.lowMgdl, units)))
            highData.put(item(b.startSeconds, profileUtil.fromMgdlToUnits(b.highMgdl, units)))
        }

        val mgdl = units == GlucoseUnit.MGDL
        val range1 = if (mgdl) doubleArrayOf(40.0, 120.0) else doubleArrayOf(2.2, 6.7)
        val range2 = if (mgdl) doubleArrayOf(100.0, 300.0) else doubleArrayOf(5.6, 16.7)
        val step = if (mgdl) 1.0 else 0.1
        val format = if (mgdl) DecimalFormat("0") else DecimalFormat("0.0")

        TimeListEdit(
            requireContext(), aapsLogger, dateUtil, requireView(),
            R.id.glucose_alarm_schedule_holder, "BG_ALARM",
            rh.gs(R.string.glucose_alarm_schedule_title),
            lowData, highData, range1, range2, step, format, save
        )
    }

    private fun item(seconds: Int, value: Double): JSONObject {
        val hour = seconds / 3600
        return JSONObject()
            .put("time", DecimalFormat("00").format(hour.toLong()) + ":00")
            .put("timeAsSeconds", seconds)
            .put("value", value)
    }

    private fun persistSchedule() {
        val units = profileUtil.units
        val arr = JSONArray()
        for (i in 0 until lowData.length()) {
            val lowObj = lowData.getJSONObject(i)
            val highObj = highData.getJSONObject(i)
            val seconds = lowObj.getInt("timeAsSeconds")
            val lowMgdl = profileUtil.convertToMgdl(lowObj.getDouble("value"), units)
            val highMgdl = profileUtil.convertToMgdl(highObj.getDouble("value"), units)
            arr.put(JSONObject().put("seconds", seconds).put("low", lowMgdl).put("high", highMgdl))
        }
        preferences.put(GlucoseAlarmStringNonKey.Schedule, arr.toString())
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }
}
