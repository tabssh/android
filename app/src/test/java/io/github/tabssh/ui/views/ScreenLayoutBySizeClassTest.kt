package io.github.tabssh.ui.views

import android.app.Application
import android.graphics.Rect
import android.os.Build
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * AI.md PART 7, "Layouts by size class": every screen laid out for the size class it runs in. Each converted screen is
 * inflated at the compact, medium, expanded and large widths; nothing may reach past its parent sideways, siblings in a
 * column or a row may not overlap, and a content block limited to a width must sit centered. One density unit equals
 * one pixel here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ScreenLayoutBySizeClassTest {

    private val widths = listOf(360, 700, 900, 1280)

    /** Light, dark, right-to-left and font scale 2.0, each at every width (AI.md PART 7, "Tests"). */
    private data class Env(val label: String, val night: Boolean, val rtl: Boolean, val fontScale: Float)

    private val envs = listOf(
        Env("light", night = false, rtl = false, fontScale = 1f),
        Env("dark", night = true, rtl = false, fontScale = 1f),
        Env("rtl", night = false, rtl = true, fontScale = 1f),
        Env("font2", night = false, rtl = false, fontScale = 2f)
    )

    /** Screens whose content is laid out by [ContentWidth] views, by layout resource name. */
    private val screens = listOf(
        "activity_domain_edit", "activity_vps_host_edit", "activity_vnc_host_edit", "activity_locale_edit",
        "activity_crash_report", "activity_audit_log_viewer", "activity_sync_log", "activity_log_viewer",
        "activity_cloud_manager", "activity_group_management", "activity_snippet_manager", "activity_domain_tracker",
        "activity_vps_tracker", "activity_multi_host_dashboard", "activity_libvirt_manager", "activity_oci_manager",
        "activity_proxmox_manager", "activity_vmware_manager", "activity_xcpng_manager", "activity_widget_config",
        "activity_container_host_edit", "activity_hypervisor_edit", "activity_network_route_edit",
        "activity_port_forward_edit", "activity_connection_edit", "activity_sync_settings", "activity_import_export",
        "activity_known_hosts", "activity_my_pastes", "activity_updates_overview", "activity_stack_logs",
        "activity_compose_editor", "activity_run_config_editor",
        "activity_cluster_command", "activity_container_detail", "activity_container_host_manager",
        "activity_import_from_qr", "activity_keyboard_customization", "activity_port_forwarding",
        "activity_recordings", "activity_settings", "activity_stack_detail", "activity_stats"
    )

    /**
     * Screens that deliberately use the whole window: the terminal, the SFTP dual pane and the pager hosts draw edge to
     * edge, and a dialog's window sets its own width. They are listed so a new screen cannot skip the table by accident.
     */
    private val fullBleed = setOf("activity_tab_terminal", "activity_sftp", "activity_main", "activity_tabssh_scaffold")

    /**
     * One themed context per width and environment. Robolectric never frees a native theme, so a new context per
     * inflation fills the test heap.
     */
    private val contexts = HashMap<Pair<Int, Env>, android.content.Context>()

    private fun themedContext(widthDp: Int, env: Env) = contexts.getOrPut(widthDp to env) {
        // A configuration context resolves the width, night, direction and font scale buckets of every resource.
        val base = ApplicationProvider.getApplicationContext<Application>()
        val config = android.content.res.Configuration(base.resources.configuration).apply {
            screenWidthDp = widthDp
            smallestScreenWidthDp = minOf(widthDp, 800)
            fontScale = env.fontScale
            uiMode = (uiMode and android.content.res.Configuration.UI_MODE_NIGHT_MASK.inv()) or
                (if (env.night) android.content.res.Configuration.UI_MODE_NIGHT_YES else android.content.res.Configuration.UI_MODE_NIGHT_NO)
            setLayoutDirection(if (env.rtl) java.util.Locale.forLanguageTag("ar") else java.util.Locale.US)
        }
        ContextThemeWrapper(base.createConfigurationContext(config), R.style.Theme_TabSSH)
    }

    private fun inflate(name: String, widthDp: Int, env: Env): View {
        val context = themedContext(widthDp, env)
        val id = context.resources.getIdentifier(name, "layout", context.packageName)
        val root = LayoutInflater.from(context).inflate(id, FrameHost(context), false)
        root.measure(
            View.MeasureSpec.makeMeasureSpec(widthDp, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(4000, View.MeasureSpec.EXACTLY)
        )
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        return root
    }

    private class FrameHost(context: android.content.Context) : android.widget.FrameLayout(context)

    private fun walk(view: View, visit: (View) -> Unit) {
        visit(view)
        if (view is ViewGroup) (0 until view.childCount).forEach { walk(view.getChildAt(it), visit) }
    }

    private val keyShape = Regex("^[a-z][a-z0-9_]*(\\.[a-z][a-z0-9_]*)+$")
    private val bracePlaceholder = Regex("\\{[A-Za-z_][A-Za-z0-9_]*}")
    private val formatPlaceholder = Regex("%(?:[1-9][0-9]*\\$)?[sd]")
    private val invalidBareText = setOf("null", "undefined", "nan")

    private fun isInvalidVisibleText(text: CharSequence?): Boolean {
        val value = text?.toString()?.trim().orEmpty()
        return value.isNotEmpty() && (
            (
                keyShape.matches(value) && value.substringAfterLast('.') !in setOf(
                    "yaml", "yml", "json", "txt", "md", "xml", "sh", "conf", "cfg", "ini",
                    "com", "org", "net", "io", "us", "st", "dev"
                )
                ) ||
                value.lowercase() in invalidBareText ||
                bracePlaceholder.containsMatchIn(value) ||
                formatPlaceholder.containsMatchIn(value)
            )
    }

    @Test
    fun `every screen holds at every width in light, dark, right-to-left and at font scale 2`() {
        val problems = mutableListOf<String>()
        for (name in screens) {
            for (env in envs) {
                for (width in widths) {
                    val where = "$name at ${width}dp (${env.label})"
                    val root = try {
                        inflate(name, width, env)
                    } catch (e: Exception) {
                        problems += "$where: cannot be inflated (${e.javaClass.simpleName}: ${e.message?.take(120)})"
                        continue
                    }
                    walk(root) { v ->
                        if (v is ViewGroup && v.visibility != View.GONE) {
                            val kids = (0 until v.childCount).map { v.getChildAt(it) }.filter { it.visibility != View.GONE }
                            // Nothing reaches past its parent sideways (a horizontal scroller scrolls its own content).
                            if (v !is android.widget.HorizontalScrollView) {
                                for (child in kids) {
                                    if (child.left < 0 || child.right > v.width) {
                                        problems += "$where: ${child.javaClass.simpleName} spans ${child.left}..${child.right} in a parent ${v.width} wide"
                                    }
                                }
                            }
                            // Siblings in a column or a row never overlap.
                            // A segmented toggle group draws its buttons one stroke width over each other on purpose.
                            if ((v is LinearLayout || v is ColumnsLayout) && v !is com.google.android.material.button.MaterialButtonToggleGroup) {
                                for (a in kids.indices) {
                                    for (b in a + 1 until kids.size) {
                                        val ra = Rect(kids[a].left, kids[a].top, kids[a].right, kids[a].bottom)
                                        val rb = Rect(kids[b].left, kids[b].top, kids[b].right, kids[b].bottom)
                                        if (!ra.isEmpty && !rb.isEmpty && Rect.intersects(ra, rb)) problems += "$where: $ra overlaps $rb"
                                    }
                                }
                            }
                        }
                        // A width limited block sits centered with equal sides.
                        val limited = v is ContentWidthNestedScrollView || v is ContentWidthScrollView ||
                            v is ContentWidthFrameLayout || v is ContentWidthLinearLayout || v is ContentWidthRecyclerView
                        if (limited && v.paddingLeft != v.paddingRight) problems += "$where: ${v.javaClass.simpleName} is off center"
                        // No visible text, accessibility label or tooltip exposes a key or unfilled placeholder.
                        if (v.visibility == View.VISIBLE && v.tag != "literal") {
                            val text = (v as? android.widget.TextView)?.takeUnless { it is android.widget.EditText }?.text
                            val tooltip = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) v.tooltipText else null
                            for ((kind, value) in listOf(
                                "text" to text,
                                "content description" to v.contentDescription,
                                "tooltip" to tooltip
                            )) {
                                if (isInvalidVisibleText(value)) problems += "$where: $kind exposes \"$value\""
                            }
                        }
                        // An icon-only control is named.
                        if ((v is android.widget.ImageButton || (v is android.widget.ImageView && v.isClickable)) &&
                            v.visibility == View.VISIBLE && v.contentDescription.isNullOrBlank()
                        ) {
                            problems += "$where: ${v.javaClass.simpleName} ${v.id} has no content description"
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} layout problems:\n" + problems.distinct().take(60).joinToString("\n"))
    }

    @Test
    fun `every interactive control is at least 48 dp`() {
        val problems = mutableListOf<String>()
        for (name in screens) {
            for (width in listOf(360, 1280)) {
                val root = try {
                    inflate(name, width, envs[0])
                } catch (e: Exception) {
                    continue
                }
                walk(root) { v ->
                    val visible = v.visibility == View.VISIBLE && v.width > 0 && v.height > 0
                    val interactive = (v.isClickable || v is android.widget.CompoundButton) && v.isEnabled
                    // A row, card or text field is tapped as a whole; the rule is for the controls themselves.
                    val control = v is android.widget.Button || v is android.widget.ImageButton || v is android.widget.CompoundButton
                    if (visible && interactive && control && (v.width < 48 || v.height < 48)) {
                        problems += "$name at ${width}dp: ${v.javaClass.simpleName} ${v.id} is ${v.width}x${v.height}"
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} controls below 48 dp:\n" + problems.distinct().take(60).joinToString("\n"))
    }

    @Test
    fun `every activity layout is converted or listed as full bleed`() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        val layoutDir = java.io.File(listOf("app/src/main/res/layout", "../app/src/main/res/layout").first { java.io.File(it).exists() })
        val unlisted = layoutDir.listFiles { f -> f.name.startsWith("activity_") && f.extension == "xml" }!!
            .map { it.nameWithoutExtension }
            .filter { it !in screens && it !in fullBleed }
        // Every remaining screen must at least use a width view or a column view somewhere in its tree.
        val bare = unlisted.filter { name ->
            val text = java.io.File(layoutDir, "$name.xml").readText()
            !text.contains("ContentWidth") && !text.contains("ColumnsLayout")
        }
        assertTrue(bare.isEmpty(), "activity layouts neither converted nor listed as full bleed: $bare ($context)")
    }

    @Test
    fun `a wide window leaves side room around a width limited block and a phone does not`() {
        for (name in listOf("activity_domain_edit", "activity_known_hosts")) {
            val narrow = inflate(name, 360, envs[0])
            val wide = inflate(name, 1280, envs[0])
            fun side(root: View): Int {
                var found = 0
                walk(root) { v ->
                    if (v is ContentWidthScrollView || v is ContentWidthNestedScrollView) found = maxOf(found, v.paddingLeft)
                }
                return found
            }
            assertTrue(side(wide) > side(narrow), "$name: no side room at 1280dp")
        }
    }

    @Test
    fun `a settings form is two columns from the expanded width and one below it`() {
        for (name in listOf("activity_connection_edit", "activity_network_route_edit", "activity_port_forward_edit", "activity_sync_settings", "activity_import_export")) {
            fun columns(root: View): Int {
                var most = 0
                walk(root) { v -> if (v is ColumnsLayout) most = maxOf(most, v.effectiveColumns) }
                return most
            }
            assertEquals(1, columns(inflate(name, 700, envs[0])), "$name: not one column at 700dp")
            assertEquals(2, columns(inflate(name, 900, envs[0])), "$name: not two columns at 900dp")
        }
    }

    @Test
    fun `an editor puts the editor and its options side by side from the expanded width`() {
        for (name in listOf("activity_compose_editor", "activity_run_config_editor")) {
            fun columns(root: View): Int {
                var most = 0
                walk(root) { v -> if (v is ColumnsLayout) most = maxOf(most, v.effectiveColumns) }
                return most
            }
            assertEquals(1, columns(inflate(name, 700, envs[0])), "$name: not one column at 700dp")
            assertEquals(2, columns(inflate(name, 900, envs[0])), "$name: editor and options not side by side at 900dp")
        }
    }

    @Test
    fun `a live list is one column at every width`() {
        val liveLists = listOf(
            "activity_cloud_manager", "activity_proxmox_manager", "activity_libvirt_manager", "activity_oci_manager",
            "activity_vmware_manager", "activity_xcpng_manager", "activity_stack_detail", "fragment_container_list",
            "fragment_container_hosts", "fragment_hypervisors"
        )
        for (name in liveLists) {
            for (width in widths) {
                walk(inflate(name, width, envs[0])) { v ->
                    if (v is ColumnsLayout) assertEquals(1, v.effectiveColumns, "$name: live list has ${v.effectiveColumns} columns at ${width}dp")
                }
            }
        }
    }

    @Test
    fun `an output region is bounded to output_max and opens full screen`() {
        val context = RuntimeEnvironment.getApplication()
        val max = context.resources.getDimensionPixelSize(R.dimen.output_max)
        val root = inflate("item_cluster_result", 360, envs[0])
        val region = root.findViewById<ViewGroup>(R.id.result_output_region)
        val scroller = region.getChildAt(0)
        val params = scroller.layoutParams as androidx.constraintlayout.widget.ConstraintLayout.LayoutParams
        assertEquals(max, params.matchConstraintMaxHeight, "output scroll region is not bounded by output_max")
        assertTrue(params.constrainedHeight, "output scroll region is not constrained")
        assertTrue(root.findViewById<View>(R.id.button_open_output) != null, "no action opens the output full screen")
    }

    @Test
    fun `every boolean setting is a switch row`() {
        val xml = java.io.File("src/main/res/xml").takeIf { it.isDirectory } ?: java.io.File("app/src/main/res/xml")
        for (file in xml.listFiles { f -> f.name.startsWith("preferences_") }!!) {
            assertTrue(!file.readText().contains("<CheckBoxPreference"), "${file.name}: a boolean setting is a checkbox, not a switch row")
        }
    }

    @Test
    fun `the cards of one grid share their end edges and their actions end at the same inset`() {
        for (name in screens) {
            val root = inflate(name, 1280, envs[0])
            walk(root) { v ->
                if (v is ColumnsLayout && v.effectiveColumns > 1) {
                    val cards = (0 until v.childCount).map { v.getChildAt(it) }.filter { it.visibility != View.GONE }
                    cards.groupBy { it.left }.values.forEach { column ->
                        assertEquals(1, column.map { it.right }.toSet().size, "$name: cards of one column end at different edges")
                    }
                    cards.groupBy { it.top }.values.filter { it.size > 1 }.forEach { row ->
                        val insets = row.mapNotNull { card ->
                            var last: View? = null
                            walk(card) { c -> if (c is com.google.android.material.button.MaterialButton && c.visibility == View.VISIBLE) last = c }
                            last?.let { b ->
                                var right = b.right
                                var p = b.parent as? View
                                while (p != null && p !== card) {
                                    right += p.left
                                    p = p.parent as? View
                                }
                                card.width - right
                            }
                        }
                        assertTrue(insets.toSet().size <= 1, "$name: card actions of one row end at different insets $insets")
                    }
                }
            }
        }
    }
}
