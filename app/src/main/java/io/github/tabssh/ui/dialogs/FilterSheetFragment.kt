package io.github.tabssh.ui.dialogs

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.RadioButton
import android.widget.RadioGroup
import androidx.fragment.app.FragmentManager
import androidx.fragment.app.setFragmentResult
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import io.github.tabssh.R

/**
 * The filters of a list in a bottom sheet (AI.md PART 7, "Views toolkit equivalents"): one single-choice chip group for
 * the filter, one radio group for the sort, a Reset that restores the defaults and a Done. Every change is reported at
 * once through a fragment result, so the list behind the sheet follows along.
 */
class FilterSheetFragment : BottomSheetDialogFragment() {

    private var filter = 0
    private var sort = 0

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        val view = inflater.inflate(R.layout.sheet_list_filters, container, false)
        val args = requireArguments()
        val filterLabels = args.getStringArrayList(ARG_FILTERS).orEmpty()
        val sortLabels = args.getStringArrayList(ARG_SORTS).orEmpty()
        filter = savedInstanceState?.getInt(RESULT_FILTER) ?: args.getInt(ARG_FILTER)
        sort = savedInstanceState?.getInt(RESULT_SORT) ?: args.getInt(ARG_SORT)

        val chips = view.findViewById<ChipGroup>(R.id.sheet_filter_chips)
        filterLabels.forEachIndexed { index, label ->
            val chip = inflater.inflate(R.layout.chip_filter, chips, false) as Chip
            chip.id = View.generateViewId()
            chip.text = label
            chip.isChecked = index == filter
            chip.setOnClickListener {
                filter = index
                publish(view)
            }
            chips.addView(chip)
        }
        val sorts = view.findViewById<RadioGroup>(R.id.sheet_sort_group)
        if (sortLabels.isEmpty()) {
            view.findViewById<View>(R.id.sheet_sort_label).visibility = View.GONE
            sorts.visibility = View.GONE
        }
        sortLabels.forEachIndexed { index, label ->
            val radio = RadioButton(requireContext()).apply {
                id = View.generateViewId()
                text = label
                isChecked = index == sort
                minHeight = resources.getDimensionPixelSize(R.dimen.min_touch_target)
                setOnClickListener {
                    sort = index
                    publish(view)
                }
            }
            sorts.addView(radio)
        }
        view.findViewById<View>(R.id.sheet_filter_reset).setOnClickListener {
            filter = 0
            sort = 0
            for (i in 0 until chips.childCount) (chips.getChildAt(i) as Chip).isChecked = i == 0
            for (i in 0 until sorts.childCount) (sorts.getChildAt(i) as RadioButton).isChecked = i == 0
            publish(view)
        }
        view.findViewById<View>(R.id.sheet_filter_done).setOnClickListener { dismiss() }
        return view
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt(RESULT_FILTER, filter)
        outState.putInt(RESULT_SORT, sort)
    }

    private fun publish(@Suppress("UNUSED_PARAMETER") view: View) {
        setFragmentResult(
            REQUEST,
            Bundle().apply {
                putInt(RESULT_FILTER, filter)
                putInt(RESULT_SORT, sort)
            }
        )
    }

    companion object {
        const val REQUEST = "list_filter_sheet"
        const val RESULT_FILTER = "filter"
        const val RESULT_SORT = "sort"
        private const val ARG_FILTERS = "filters"
        private const val ARG_SORTS = "sorts"
        private const val ARG_FILTER = "filter_index"
        private const val ARG_SORT = "sort_index"

        fun show(manager: FragmentManager, filters: List<String>, sorts: List<String>, filter: Int, sort: Int) {
            FilterSheetFragment().apply {
                arguments = Bundle().apply {
                    putStringArrayList(ARG_FILTERS, ArrayList(filters))
                    putStringArrayList(ARG_SORTS, ArrayList(sorts))
                    putInt(ARG_FILTER, filter)
                    putInt(ARG_SORT, sort)
                }
            }.show(manager, "list_filter_sheet")
        }
    }
}
