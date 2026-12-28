package io.github.tabssh.ui.filters

import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import androidx.annotation.StringRes
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.PopupMenu
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import io.github.tabssh.R
import io.github.tabssh.ui.dialogs.FilterSheetFragment

/**
 * The filter and sort choice of one list (AI.md PART 7, "Forms, fields and filters"): held in a [SavedStateHandle], so it
 * survives rotation and process death, and reset to the first option of each list.
 */
class ListFilterViewModel(private val state: SavedStateHandle) : ViewModel() {
    var filter: Int
        get() = state[KEY_FILTER] ?: 0
        set(value) {
            state[KEY_FILTER] = value
        }

    var sort: Int
        get() = state[KEY_SORT] ?: 0
        set(value) {
            state[KEY_SORT] = value
        }

    /** How many choices differ from the defaults: shown on the "Filters" button. */
    fun activeCount(): Int = (if (filter != 0) 1 else 0) + (if (sort != 0) 1 else 0)

    fun reset() {
        filter = 0
        sort = 0
    }

    private companion object {
        const val KEY_FILTER = "list_filter"
        const val KEY_SORT = "list_sort"
    }
}

/**
 * One filter surface for a list: from the medium width a row of filter chips and a sort button above the list, below it
 * one "Filters" toolbar action that opens a bottom sheet with the same choices and the count of active ones.
 */
class FilterSurface(
    private val activity: AppCompatActivity,
    private val model: ListFilterViewModel,
    @StringRes private val filterLabels: List<Int>,
    @StringRes private val sortLabels: List<Int>,
    private val onChange: () -> Unit
) {
    private val inRow = activity.resources.getBoolean(R.bool.filters_in_toolbar)
    private var row: View? = null
    private var chips: ChipGroup? = null
    private var sortButton: MaterialButton? = null

    /** Wire the filter row of the layout; below the medium width the row stays hidden and the toolbar action is used. */
    fun attach(rowView: View, chipGroup: ChipGroup, sort: MaterialButton) {
        row = rowView
        chips = chipGroup
        sortButton = sort
        rowView.visibility = if (inRow) View.VISIBLE else View.GONE
        sort.visibility = if (sortLabels.isEmpty()) View.GONE else View.VISIBLE
        chipGroup.removeAllViews()
        val inflater = LayoutInflater.from(activity)
        filterLabels.forEachIndexed { index, label ->
            val chip = inflater.inflate(R.layout.chip_filter, chipGroup, false) as Chip
            chip.id = View.generateViewId()
            chip.setText(label)
            chip.isChecked = index == model.filter
            chip.setOnClickListener {
                model.filter = index
                changed()
            }
            chipGroup.addView(chip)
        }
        sort.setOnClickListener { view ->
            val menu = PopupMenu(activity, view)
            sortLabels.forEachIndexed { index, label -> menu.menu.add(0, index, index, label).isChecked = index == model.sort }
            menu.menu.setGroupCheckable(0, true, true)
            menu.setOnMenuItemClickListener { item ->
                model.sort = item.itemId
                changed()
                true
            }
            menu.show()
        }
        activity.supportFragmentManager.setFragmentResultListener(FilterSheetFragment.REQUEST, activity) { _, result ->
            model.filter = result.getInt(FilterSheetFragment.RESULT_FILTER)
            model.sort = result.getInt(FilterSheetFragment.RESULT_SORT)
            changed()
        }
        refresh()
    }

    /** Show or hide the toolbar action for the current width and put the active count on it. */
    fun prepareMenu(menu: Menu) {
        val item = menu.findItem(R.id.action_filters) ?: return
        item.isVisible = !inRow
        item.title = if (model.activeCount() > 0) {
            activity.getString(R.string.filters_title_count_fmt, model.activeCount())
        } else {
            activity.getString(R.string.filters_title)
        }
    }

    /** True when [item] was the filters action and the sheet was opened. */
    fun handle(item: MenuItem): Boolean {
        if (item.itemId != R.id.action_filters) return false
        FilterSheetFragment.show(
            activity.supportFragmentManager,
            filterLabels.map { activity.getString(it) },
            sortLabels.map { activity.getString(it) },
            model.filter,
            model.sort
        )
        return true
    }

    /** Back to the defaults, for example from an empty state that says the filter hid everything. */
    fun reset() {
        model.reset()
        changed()
    }

    private fun changed() {
        refresh()
        activity.invalidateOptionsMenu()
        onChange()
    }

    private fun refresh() {
        val group = chips ?: return
        for (i in 0 until group.childCount) (group.getChildAt(i) as? Chip)?.isChecked = i == model.filter
        if (sortLabels.isNotEmpty()) sortButton?.setText(sortLabels[model.sort.coerceIn(0, sortLabels.lastIndex)])
    }
}
