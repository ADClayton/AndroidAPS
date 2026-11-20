package app.aaps.plugins.main.general.glucosealarm

import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import app.aaps.core.data.model.GlucoseUnit
import app.aaps.core.interfaces.profile.ProfileUtil
import app.aaps.core.interfaces.resources.ResourceHelper
import app.aaps.core.interfaces.utils.SafeParse
import app.aaps.core.keys.interfaces.Preferences
import app.aaps.plugins.main.R
import app.aaps.plugins.main.databinding.GlucoseAlarmFragmentBinding
import dagger.android.support.DaggerFragment
import java.text.DecimalFormat
import javax.inject.Inject

/**
 * Editor for the shared glucose-alarm time blocks. Shows the day's blocks as a tappable list;
 * tapping a block opens a dialog to edit that block's thresholds (warning threshold + window,
 * urgent threshold only). The "+" button adds a block at a chosen start hour.
 */
class GlucoseAlarmFragment : DaggerFragment() {

    @Inject lateinit var rh: ResourceHelper
    @Inject lateinit var profileUtil: ProfileUtil
    @Inject lateinit var preferences: Preferences
    @Inject lateinit var glucoseAlarmPlugin: GlucoseAlarmPlugin

    private var _binding: GlucoseAlarmFragmentBinding? = null
    private val binding get() = _binding!!

    private lateinit var model: GlucoseAlarmBlocks
    private var dialog: AlertDialog? = null

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = GlucoseAlarmFragmentBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        model = GlucoseAlarmBlocks.fromJson(preferences.get(GlucoseAlarmStringNonKey.Blocks))
        binding.glucoseAlarmAddBlock.setOnClickListener { showAddDialog() }
        rebuild()
    }

    private fun rebuild() {
        val container = _binding?.glucoseAlarmBlocksContainer ?: return
        container.removeAllViews()
        model.blocks.forEachIndexed { index, b ->
            val row = TextView(requireContext()).apply {
                text = rowSummary(b)
                textSize = 16f
                setPadding(16, 24, 16, 24)
                setOnClickListener { showEditDialog(index) }
            }
            container.addView(row)
        }
    }

    private fun rowSummary(b: GlucoseAlarmBlocks.Block): String {
        val u = profileUtil.units
        fun s(mgdl: Double) = profileUtil.fromMgdlToStringInUnits(mgdl, u)
        val parts = ArrayList<String>()
        if (b.lowWarnEnabled) parts += "L<${s(b.lowWarnMgdl)}"
        if (b.lowUrgentEnabled) parts += "‼L<${s(b.lowUrgentMgdl)}"
        if (b.highWarnEnabled) parts += "H>${s(b.highWarnMgdl)}"
        if (b.highUrgentEnabled) parts += "‼H>${s(b.highUrgentMgdl)}"
        val body = if (parts.isEmpty()) rh.gs(R.string.glucose_alarm_none) else parts.joinToString("   ")
        return "%02d:00   %s".format(b.startSeconds / 3600, body)
    }

    private fun persist() {
        preferences.put(GlucoseAlarmStringNonKey.Blocks, model.toJson())
        // Re-evaluate now so toggling an alarm off dismisses an active one immediately.
        glucoseAlarmPlugin.requestEvaluate()
    }

    private fun showAddDialog() {
        val hourSpinner = hourSpinner(0)
        dialog = AlertDialog.Builder(requireContext())
            .setTitle(R.string.glucose_alarm_add_block)
            .setView(wrap(labeled(rh.gs(R.string.glucose_alarm_block_start), hourSpinner)))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                model.addBlock(hourSpinner.selectedItemPosition * 3600)
                persist(); rebuild()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    private fun showEditDialog(index: Int) {
        val b = model.blocks[index]
        val u = profileUtil.units
        val decimals = u == GlucoseUnit.MMOL
        fun bg(mgdl: Double) = numberField(profileUtil.fromMgdlToStringInUnits(mgdl, u), decimals)
        fun mins(v: Int) = numberField(v.toString(), false)

        val hourSpinner = if (index == 0) null else hourSpinner(b.startSeconds / 3600)
        val lowWarnOn = checkBox(rh.gs(R.string.glucose_alarm_low_warn_title), b.lowWarnEnabled)
        val lowUrgentOn = checkBox(rh.gs(R.string.glucose_alarm_low_urgent_title), b.lowUrgentEnabled)
        val highWarnOn = checkBox(rh.gs(R.string.glucose_alarm_high_warn_title), b.highWarnEnabled)
        val highUrgentOn = checkBox(rh.gs(R.string.glucose_alarm_high_urgent_title), b.highUrgentEnabled)
        val lowWarn = bg(b.lowWarnMgdl); val lowWarnWin = mins(b.lowWarnWindowMin)
        val lowUrgent = bg(b.lowUrgentMgdl)
        val highWarn = bg(b.highWarnMgdl); val highWarnWin = mins(b.highWarnWindowMin)
        val highUrgent = bg(b.highUrgentMgdl)

        val content = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }
        hourSpinner?.let { content.addView(labeled(rh.gs(R.string.glucose_alarm_block_start), it)) }
        content.addView(lowWarnOn)
        content.addView(labeled(rh.gs(R.string.glucose_alarm_low_warn_threshold_title), lowWarn))
        content.addView(labeled(rh.gs(R.string.glucose_alarm_low_warn_window_title), lowWarnWin))
        content.addView(lowUrgentOn)
        content.addView(labeled(rh.gs(R.string.glucose_alarm_low_urgent_threshold_title), lowUrgent))
        content.addView(highWarnOn)
        content.addView(labeled(rh.gs(R.string.glucose_alarm_high_warn_threshold_title), highWarn))
        content.addView(labeled(rh.gs(R.string.glucose_alarm_high_warn_window_title), highWarnWin))
        content.addView(highUrgentOn)
        content.addView(labeled(rh.gs(R.string.glucose_alarm_high_urgent_threshold_title), highUrgent))

        val builder = AlertDialog.Builder(requireContext())
            .setTitle("%02d:00".format(b.startSeconds / 3600))
            .setView(wrap(content))
            .setPositiveButton(android.R.string.ok) { _, _ ->
                // Change the start hour only if it doesn't collide with another block.
                hourSpinner?.let { sp ->
                    val newStart = sp.selectedItemPosition * 3600
                    if (newStart == b.startSeconds || model.blocks.none { it !== b && it.startSeconds == newStart })
                        b.startSeconds = newStart
                }
                b.lowWarnEnabled = lowWarnOn.isChecked
                b.lowUrgentEnabled = lowUrgentOn.isChecked
                b.highWarnEnabled = highWarnOn.isChecked
                b.highUrgentEnabled = highUrgentOn.isChecked
                b.lowWarnMgdl = toMgdlOr(lowWarn, u, b.lowWarnMgdl)
                b.lowWarnWindowMin = SafeParse.stringToInt(lowWarnWin.text.toString()).coerceIn(GlucoseAlarmBlocks.WINDOW_MIN, GlucoseAlarmBlocks.WINDOW_MAX)
                b.lowUrgentMgdl = toMgdlOr(lowUrgent, u, b.lowUrgentMgdl)
                b.highWarnMgdl = toMgdlOr(highWarn, u, b.highWarnMgdl)
                b.highWarnWindowMin = SafeParse.stringToInt(highWarnWin.text.toString()).coerceIn(GlucoseAlarmBlocks.WINDOW_MIN, GlucoseAlarmBlocks.WINDOW_MAX)
                b.highUrgentMgdl = toMgdlOr(highUrgent, u, b.highUrgentMgdl)
                model.blocks.sortBy { it.startSeconds }
                persist(); rebuild()
            }
            .setNegativeButton(android.R.string.cancel, null)
        if (index != 0) builder.setNeutralButton(R.string.glucose_alarm_delete_block) { _, _ ->
            model.removeBlock(index); persist(); rebuild()
        }
        dialog = builder.show()
    }

    // Convert the entered display value to mg/dL; keep the previous value if the field is empty/invalid.
    private fun toMgdlOr(field: EditText, units: GlucoseUnit, previousMgdl: Double): Double {
        val v = SafeParse.stringToDouble(field.text.toString())
        return if (v > 0.0) profileUtil.convertToMgdl(v, units) else previousMgdl
    }

    private fun checkBox(label: String, checked: Boolean): CheckBox = CheckBox(requireContext()).apply {
        text = label
        isChecked = checked
    }

    private fun numberField(value: String, decimals: Boolean): EditText = EditText(requireContext()).apply {
        inputType = InputType.TYPE_CLASS_NUMBER or (if (decimals) InputType.TYPE_NUMBER_FLAG_DECIMAL else 0)
        setText(value)
    }

    private fun hourSpinner(selectedHour: Int): Spinner = Spinner(requireContext()).apply {
        adapter = ArrayAdapter(requireContext(), android.R.layout.simple_spinner_dropdown_item, (0..23).map { "%02d:00".format(it) })
        setSelection(selectedHour.coerceIn(0, 23))
    }

    private fun labeled(label: String, field: View): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        setPadding(0, 8, 0, 8)
        addView(TextView(requireContext()).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        addView(field, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
    }

    private fun wrap(content: View): View = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(48, 24, 48, 0)
        addView(content)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        dialog?.dismiss()
        dialog = null
        _binding = null
    }
}
