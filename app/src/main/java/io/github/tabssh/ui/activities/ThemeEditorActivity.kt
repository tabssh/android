package io.github.tabssh.ui.activities

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.setMargins
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.snackbar.Snackbar
import io.github.tabssh.TabSSHApplication
import io.github.tabssh.themes.definitions.BuiltInThemes
import io.github.tabssh.themes.definitions.ImportThemeResult
import io.github.tabssh.themes.definitions.Theme
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Wave 2.4 — In-app theme editor.
 *
 * Pick a base theme to clone, tweak any of {background, foreground, cursor,
 * selection, 16 ANSI colors} via hex input + swatch chip, watch the live
 * preview update in real time, then save as a new custom theme.
 *
 * No 3rd-party color picker dependency: each color row is a hex EditText
 * (#AARRGGBB / #RRGGBB / RRGGBB accepted) plus a clickable swatch that
 * opens an HSV slider dialog. This keeps the APK lean — a colour picker
 * lib was already considered overkill for one editor.
 */
class ThemeEditorActivity : TabSSHActivity() {

    // Edit screens use an up arrow instead of the hamburger, routed
    // through the same OnBackPressedDispatcher as system Back.
    override val navigationAffordance: NavigationAffordance = NavigationAffordance.UP

    companion object {
        private const val TAG = "ThemeEditor"
        const val EXTRA_BASE_THEME_ID = "base_theme_id"
        private const val MATCH_PARENT = ViewGroup.LayoutParams.MATCH_PARENT
        private const val WRAP_CONTENT = ViewGroup.LayoutParams.WRAP_CONTENT

        fun createIntent(context: Context, baseThemeId: String? = null): Intent = Intent(context, ThemeEditorActivity::class.java).apply {
            if (baseThemeId != null) putExtra(EXTRA_BASE_THEME_ID, baseThemeId)
        }
    }

    private lateinit var app: TabSSHApplication

    // Working theme state. We rebuild Theme on save.
    private var background: Int = 0xFF000000.toInt()
    private var foreground: Int = 0xFFFFFFFF.toInt()
    private var cursor: Int = 0xFFFFFFFF.toInt()
    private var selection: Int = 0xFF666666.toInt()
    private val ansi: IntArray = IntArray(16)
    private var isDark: Boolean = true
    private var nameInput: EditText? = null

    private val swatches = mutableMapOf<String, View>()
    private val hexEdits = mutableMapOf<String, EditText>()
    private val previewText: TextView by lazy { TextView(this) }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        app = tabSSHApp

        seedFromBase(intent.getStringExtra(EXTRA_BASE_THEME_ID))

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        }

        // Shared app bar, inflated rather than hand-built so this programmatic
        // screen gets the same toolbar styling as every XML-defined screen.
        val appBar = layoutInflater.inflate(io.github.tabssh.R.layout.include_app_bar, root, false)
        val toolbar = appBar.findViewById<Toolbar>(io.github.tabssh.R.id.toolbar)
        toolbar.setTitle(io.github.tabssh.R.string.theme_editor_title)
        root.addView(appBar)

        val scroll = ScrollView(this).apply {
            layoutParams = LinearLayout.LayoutParams(MATCH_PARENT, 0, 1f)
        }
        val content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12))
        }
        scroll.addView(content)
        root.addView(scroll)

        // ── Base theme picker ─────────────────────────────────────────
        content.addView(sectionHeader(getString(io.github.tabssh.R.string.theme_editor_section_base)))
        val baseBtn = MaterialButton(
            this,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply { text = getString(io.github.tabssh.R.string.theme_editor_pick_base_button) }
        baseBtn.setOnClickListener {
            showBasePicker { id ->
                hasUnsavedChanges = true
                seedFromBase(id)
                refreshAllSwatches()
                refreshPreview()
            }
        }
        content.addView(baseBtn)

        // ── Name ───────────────────────────────────────────────────────
        content.addView(sectionHeader(getString(io.github.tabssh.R.string.theme_editor_section_name)))
        nameInput = EditText(this).apply {
            hint = getString(io.github.tabssh.R.string.theme_editor_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        nameInput?.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                hasUnsavedChanges = true
            }
        })
        content.addView(io.github.tabssh.ui.dialogs.DialogFields.clearableLayout(requireNotNull(nameInput)))

        // ── Live preview ───────────────────────────────────────────────
        content.addView(sectionHeader(getString(io.github.tabssh.R.string.theme_editor_section_preview)))
        previewText.apply {
            typeface = Typeface.MONOSPACE
            textSize = 13f
            setPadding(dp(12))
            gravity = Gravity.START or Gravity.TOP
        }
        content.addView(previewText)

        // ── Core colours ───────────────────────────────────────────────
        content.addView(sectionHeader(getString(io.github.tabssh.R.string.theme_editor_section_core_colors)))
        content.addView(colorRow(getString(io.github.tabssh.R.string.theme_editor_label_background), "background"))
        content.addView(colorRow(getString(io.github.tabssh.R.string.theme_editor_label_foreground), "foreground"))
        content.addView(colorRow(getString(io.github.tabssh.R.string.prefcat_terminal_cursor), "cursor"))
        content.addView(colorRow(getString(io.github.tabssh.R.string.theme_editor_label_selection), "selection"))

        // ── ANSI 0-7 ───────────────────────────────────────────────────
        content.addView(sectionHeader(getString(io.github.tabssh.R.string.theme_editor_section_ansi_normal)))
        val ansiNames = arrayOf(
            getString(io.github.tabssh.R.string.theme_editor_ansi_black),
            getString(io.github.tabssh.R.string.theme_editor_ansi_red),
            getString(io.github.tabssh.R.string.theme_editor_ansi_green),
            getString(io.github.tabssh.R.string.theme_editor_ansi_yellow),
            getString(io.github.tabssh.R.string.theme_editor_ansi_blue),
            getString(io.github.tabssh.R.string.theme_editor_ansi_magenta),
            getString(io.github.tabssh.R.string.theme_editor_ansi_cyan),
            getString(io.github.tabssh.R.string.theme_editor_ansi_white)
        )
        for (i in 0..7) content.addView(colorRow("$i • ${ansiNames[i]}", "ansi$i"))

        // ── ANSI 8-15 ──────────────────────────────────────────────────
        content.addView(sectionHeader(getString(io.github.tabssh.R.string.theme_editor_section_ansi_bright)))
        for (i in 8..15) content.addView(colorRow("$i • ${ansiNames[i - 8]}", "ansi$i"))

        // ── Save bar ───────────────────────────────────────────────────
        val saveBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(dp(12))
        }
        val saveBtn = MaterialButton(this).apply {
            text = getString(io.github.tabssh.R.string.save)
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 1f)
        }
        saveBtn.setOnClickListener { saveTheme() }
        saveBar.addView(saveBtn)
        root.addView(saveBar)

        setContentView(root)
        setSupportActionBar(toolbar)

        refreshPreview()

        // leaving the editor with unsaved color/name edits
        // prompts for confirmation, same as the form-based screens.
        enableUnsavedChangesGuard()
    }

    private fun seedFromBase(baseId: String?) {
        val base = baseId?.let { id -> BuiltInThemes.getAllThemes().find { it.id == id } }
            ?: BuiltInThemes.getAllThemes().firstOrNull { it.id == "dracula" }
            ?: BuiltInThemes.getAllThemes().first()
        background = base.background
        foreground = base.foreground
        cursor = base.cursor
        selection = base.selection
        for (i in 0..15) ansi[i] = base.ansiColors.getOrNull(i) ?: 0xFFFFFFFF.toInt()
        isDark = base.isDark
        nameInput?.setText("${base.name} (custom)")
    }

    private fun showBasePicker(onPicked: (String) -> Unit) {
        val themes = BuiltInThemes.getAllThemes()
        val labels = themes.map { it.name }.toTypedArray()
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(io.github.tabssh.R.string.theme_editor_base_theme_title))
            .setItems(labels) { _, which -> onPicked(themes[which].id) }
            .setNegativeButton(getString(io.github.tabssh.R.string.cancel), null)
            .show()
    }

    private fun colorRow(label: String, key: String): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(4), 0, dp(4))
        }
        val labelView = TextView(this).apply {
            text = label
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 2f)
        }
        row.addView(labelView)

        val hexEdit = EditText(this).apply {
            inputType = InputType.TYPE_CLASS_TEXT
            setText(toHex(getColor(key)))
        }
        val hexInput = io.github.tabssh.ui.dialogs.DialogFields.clearableLayout(hexEdit).apply {
            layoutParams = LinearLayout.LayoutParams(0, WRAP_CONTENT, 3f)
        }
        row.addView(hexInput)
        hexEdits[key] = hexEdit

        val swatch = View(this).apply {
            val lp = LinearLayout.LayoutParams(dp(36), dp(36))
            lp.setMargins(dp(8))
            layoutParams = lp
            background = makeSwatch(getColor(key))
        }
        row.addView(swatch)
        swatches[key] = swatch

        hexEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                parseHex(s?.toString().orEmpty())?.let { c ->
                    hasUnsavedChanges = true
                    setColor(key, c)
                    swatch.background = makeSwatch(c)
                    refreshPreview()
                }
            }
        })
        swatch.setOnClickListener {
            showHsvDialog(getColor(key)) { c ->
                hasUnsavedChanges = true
                setColor(key, c)
                hexEdit.setText(toHex(c))
                swatch.background = makeSwatch(c)
                refreshPreview()
            }
        }
        return row
    }

    private fun showHsvDialog(initial: Int, onPick: (Int) -> Unit) {
        // Simple HSV sliders. Three SeekBars for H/S/V plus a preview swatch.
        val hsv = FloatArray(3)
        Color.colorToHSV(initial, hsv)
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16))
        }
        val preview = View(this).apply {
            val lp = LinearLayout.LayoutParams(MATCH_PARENT, dp(48))
            layoutParams = lp
            background = makeSwatch(initial)
        }
        layout.addView(preview)

        fun mkBar(max: Int, value: Float): android.widget.SeekBar = android.widget.SeekBar(this).apply {
            this.max = max
            progress = (value * max).toInt().coerceIn(0, max)
        }
        val hueBar = mkBar(360, hsv[0] / 360f)
        val satBar = mkBar(100, hsv[1])
        val valBar = mkBar(100, hsv[2])
        listOf(
            getString(io.github.tabssh.R.string.theme_editor_hue) to hueBar,
            getString(io.github.tabssh.R.string.theme_editor_saturation) to satBar,
            getString(io.github.tabssh.R.string.theme_editor_value) to valBar
        ).forEach { (label, bar) ->
            layout.addView(TextView(this).apply { text = label })
            layout.addView(bar)
        }
        val updatePreview = {
            hsv[0] = hueBar.progress.toFloat()
            hsv[1] = satBar.progress / 100f
            hsv[2] = valBar.progress / 100f
            preview.background = makeSwatch(Color.HSVToColor(hsv))
        }
        listOf(hueBar, satBar, valBar).forEach { bar ->
            bar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(b: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    updatePreview()
                }
                override fun onStartTrackingTouch(b: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(b: android.widget.SeekBar?) {}
            })
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(io.github.tabssh.R.string.theme_editor_pick_color_title))
            .setView(layout)
            .setPositiveButton(getString(io.github.tabssh.R.string.ok)) { _, _ ->
                hsv[0] = hueBar.progress.toFloat()
                hsv[1] = satBar.progress / 100f
                hsv[2] = valBar.progress / 100f
                onPick(Color.HSVToColor(hsv))
            }
            .setNegativeButton(getString(io.github.tabssh.R.string.cancel), null)
            .show()
    }

    private fun getColor(key: String): Int = when (key) {
        "background" -> background
        "foreground" -> foreground
        "cursor" -> cursor
        "selection" -> selection
        else -> if (key.startsWith("ansi")) ansi[key.removePrefix("ansi").toInt()] else 0
    }

    private fun setColor(key: String, c: Int) {
        when (key) {
            "background" -> background = c
            "foreground" -> foreground = c
            "cursor" -> cursor = c
            "selection" -> selection = c
            else -> if (key.startsWith("ansi")) ansi[key.removePrefix("ansi").toInt()] = c
        }
    }

    private fun refreshAllSwatches() {
        for ((key, view) in swatches) view.background = makeSwatch(getColor(key))
        // Keep the hex fields in sync with the working state — after a base
        // theme pick they would otherwise keep showing the old theme's values.
        for ((key, edit) in hexEdits) {
            val hex = toHex(getColor(key))
            if (edit.text.toString() != hex) edit.setText(hex)
        }
    }

    private fun refreshPreview() {
        val sb = StringBuilder()
        sb.appendLine("user@host:~$ ls -la")
        sb.appendLine("drwxr-xr-x  5 user staff  160 Apr 26 10:00 .")
        sb.appendLine("-rw-r--r--  1 user staff 1.2K Apr 26 09:12 README.md")
        sb.appendLine("-rwxr-xr-x  1 user staff  4.0K Apr 26 09:00 build.sh")
        sb.appendLine("user@host:~$ █")
        previewText.text = sb.toString()
        previewText.setBackgroundColor(background)
        previewText.setTextColor(foreground)
    }

    private fun saveTheme() {
        val name = nameInput?.text?.toString()?.trim().orEmpty()
        if (name.isBlank()) {
            Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(io.github.tabssh.R.string.port_forward_error_name), Snackbar.LENGTH_SHORT).show()
            return
        }
        val theme = Theme(
            // ThemeManager.saveCustomTheme assigns
            id = "",
            name = name,
            author = "user",
            isDark = isDark,
            isBuiltIn = false,
            background = background,
            foreground = foreground,
            cursor = cursor,
            selection = selection,
            highlight = selection,
            ansiColors = ansi.copyOf()
        )
        lifecycleScope.launch {
            when (val r = withContext(Dispatchers.IO) { app.themeManager.saveCustomTheme(theme) }) {
                is ImportThemeResult.Success -> {
                    Snackbar.make(findViewById<android.view.View>(android.R.id.content), getString(io.github.tabssh.R.string.cloud_accounts_toast_saved, r.theme.name), Snackbar.LENGTH_SHORT).show()
                    Logger.i(TAG, "Saved custom theme ${r.theme.id}")
                    hasUnsavedChanges = false
                    finish()
                }

                is ImportThemeResult.Error -> {
                    io.github.tabssh.ui.utils.DialogUtils.showErrorDialog(
                        this@ThemeEditorActivity,
                        getString(io.github.tabssh.R.string.theme_editor_save_failed_title),
                        r.message
                    )
                }
            }
        }
    }

    // ── helpers ─────────────────────────────────────────────────────────
    private fun sectionHeader(text: String): TextView = TextView(this).apply {
        this.text = text
        setPadding(0, dp(12), 0, dp(4))
        setTypeface(typeface, Typeface.BOLD)
    }

    private fun makeSwatch(c: Int): GradientDrawable = GradientDrawable().apply {
        setColor(c)
        // The outline role reads against the surface and any user-picked swatch color
        setStroke(2, androidx.core.content.ContextCompat.getColor(this@ThemeEditorActivity, io.github.tabssh.R.color.outline))
        cornerRadius = 6f
    }

    private fun toHex(c: Int): String = String.format("#%08X", c)

    /** Accepts #AARRGGBB, #RRGGBB, RRGGBB. Returns null on parse fail. */
    private fun parseHex(s: String): Int? {
        val t = s.trim().removePrefix("#")
        return try {
            when (t.length) {
                6 -> (0xFF000000.toInt() or t.toLong(16).toInt())
                8 -> t.toLong(16).toInt()
                else -> null
            }
        } catch (_: NumberFormatException) {
            null
        }
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
