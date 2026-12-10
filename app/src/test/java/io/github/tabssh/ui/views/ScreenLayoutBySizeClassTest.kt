package io.github.tabssh.ui.views

import android.app.Application
import android.graphics.Rect
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import androidx.test.core.app.ApplicationProvider
import io.github.tabssh.R
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * AI.md PART 7, "Layouts by size class": every screen laid out for the size class it runs in. Each converted screen is
 * inflated at the compact, medium, expanded and large widths; nothing may reach past its parent sideways, siblings in a
 * column or a row may not overlap, and a content block limited to a width must sit centered. One density unit equals
 * one pixel here.
 */
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ScreenLayoutBySizeClassTest {

    private val widths = listOf(360, 700, 900, 1300)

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
        "activity_compose_editor", "activity_run_config_editor"
    )

    private fun inflate(name: String, widthDp: Int): View {
        RuntimeEnvironment.setQualifiers("+w${widthDp}dp")
        val context = ContextThemeWrapper(ApplicationProvider.getApplicationContext<Application>(), R.style.Theme_TabSSH)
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

    @Test
    fun `no screen reaches past its parent sideways at any width`() {
        for (name in screens) for (width in widths) {
            walk(inflate(name, width)) { v ->
                if (v is ViewGroup && v.visibility != View.GONE) {
                    for (i in 0 until v.childCount) {
                        val child = v.getChildAt(i)
                        if (child.visibility == View.GONE) continue
                        assertTrue(
                            child.left >= 0 && child.right <= v.width,
                            "$name at ${width}dp: ${child.javaClass.simpleName} spans ${child.left}..${child.right} in a parent ${v.width} wide"
                        )
                    }
                }
            }
        }
    }

    @Test
    fun `siblings in a column or a row never overlap`() {
        for (name in screens) for (width in widths) {
            walk(inflate(name, width)) { v ->
                if (v is LinearLayout || v is ColumnsLayout) {
                    val kids = (0 until (v as ViewGroup).childCount).map { v.getChildAt(it) }.filter { it.visibility != View.GONE }
                    for (a in kids.indices) for (b in a + 1 until kids.size) {
                        val ra = Rect(kids[a].left, kids[a].top, kids[a].right, kids[a].bottom)
                        val rb = Rect(kids[b].left, kids[b].top, kids[b].right, kids[b].bottom)
                        if (ra.isEmpty || rb.isEmpty) continue
                        assertTrue(!Rect.intersects(ra, rb), "$name at ${width}dp: $ra overlaps $rb")
                    }
                }
            }
        }
    }

    @Test
    fun `a width limited block sits centered with equal sides`() {
        for (name in screens) for (width in widths) {
            walk(inflate(name, width)) { v ->
                val limited = v is ContentWidthNestedScrollView || v is ContentWidthScrollView ||
                    v is ContentWidthFrameLayout || v is ContentWidthLinearLayout || v is ContentWidthRecyclerView
                if (limited) {
                    assertEquals(v.paddingLeft, v.paddingRight, "$name at ${width}dp: ${v.javaClass.simpleName} is off center")
                }
            }
        }
    }

    @Test
    fun `a wide window leaves side room around a width limited block and a phone does not`() {
        for (name in listOf("activity_domain_edit", "activity_known_hosts")) {
            val narrow = inflate(name, 360)
            val wide = inflate(name, 1300)
            fun side(root: View): Int {
                var found = 0
                walk(root) { v ->
                    if (v is ContentWidthScrollView || v is ContentWidthNestedScrollView) found = maxOf(found, v.paddingLeft)
                }
                return found
            }
            assertTrue(side(wide) > side(narrow), "$name: no side room at 1300dp")
        }
    }
}
