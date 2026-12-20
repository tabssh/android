package io.github.tabssh.ui.views

import android.content.Context
import android.util.AttributeSet
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.widget.FrameLayout
import android.widget.TextView
import androidx.cardview.widget.CardView
import io.github.tabssh.R
import io.github.tabssh.utils.Format
import io.github.tabssh.utils.performance.PerformanceMetrics
import kotlin.math.roundToInt

/**
 * Floating overlay view to display real-time performance metrics
 * Shows CPU, Memory, Battery, and Network stats
 * Draggable and dismissible
 */
class PerformanceOverlayView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val cardView: CardView
    private val textCpu: TextView
    private val textMemory: TextView
    private val textBattery: TextView
    private val textNetwork: TextView

    private var lastX = 0f
    private var lastY = 0f
    private var isDragging = false

    // Previous sample of the cumulative session byte counters, used to turn
    // the monotonically growing totals into a per-second rate. -1 marks
    // "no sample yet" so the first update shows 0 instead of the whole total.
    private var lastNetworkBytes = -1L
    private var lastNetworkTimestamp = 0L

    init {
        // Inflate layout
        LayoutInflater.from(context).inflate(R.layout.layout_performance_overlay, this, true)

        // Find views
        cardView = findViewById(R.id.card_performance_overlay)
        textCpu = findViewById(R.id.text_cpu)
        textMemory = findViewById(R.id.text_memory)
        textBattery = findViewById(R.id.text_battery)
        textNetwork = findViewById(R.id.text_network)

        // Setup dismiss on long press
        cardView.setOnLongClickListener {
            visibility = GONE
            true
        }

        // Initial position (top-right corner)
        val layoutParams = LayoutParams(
            LayoutParams.WRAP_CONTENT,
            LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END
        ).apply {
            setMargins(0, 100, 16, 0)
        }
        setLayoutParams(layoutParams)
    }

    /**
     * Update displayed metrics
     */
    fun updateMetrics(metrics: PerformanceMetrics) {
        textCpu.text = context.getString(R.string.perf_overlay_cpu_fmt, metrics.cpuUsagePercent.roundToInt())
        textMemory.text = context.getString(
            R.string.perf_overlay_memory_fmt,
            Format.size(context, metrics.memoryUsedMB * BYTES_PER_MB)
        )

        val batteryIcon = if (metrics.isCharging) "⚡" else "🔋"
        textBattery.text = context.getString(R.string.perf_overlay_battery_fmt, batteryIcon, metrics.batteryLevel)
        
        // The manager's counters are cumulative for the whole session; the
        // rate is the delta since the previous sample over the elapsed time.
        val totalBytes = metrics.networkBytesReceived + metrics.networkBytesSent
        val elapsedMs = metrics.lastUpdated - lastNetworkTimestamp
        val networkBytesPerSecond = if (lastNetworkBytes >= 0 && elapsedMs > 0) {
            ((totalBytes - lastNetworkBytes).coerceAtLeast(0) * 1000.0 / elapsedMs).toLong()
        } else {
            0L
        }
        lastNetworkBytes = totalBytes
        lastNetworkTimestamp = metrics.lastUpdated
        textNetwork.text = context.getString(
            R.string.perf_overlay_network_fmt,
            Format.rate(context, networkBytesPerSecond)
        )
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        when (event.action) {
            MotionEvent.ACTION_DOWN -> {
                lastX = event.rawX
                lastY = event.rawY
                isDragging = false
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                val deltaX = event.rawX - lastX
                val deltaY = event.rawY - lastY

                // Detect drag threshold
                if (!isDragging && (Math.abs(deltaX) > 10 || Math.abs(deltaY) > 10)) {
                    isDragging = true
                }

                if (isDragging) {
                    // Update position
                    translationX += deltaX
                    translationY += deltaY

                    lastX = event.rawX
                    lastY = event.rawY
                }
                return true
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                // Tap (no drag detected) routes through performClick so
                // accessibility services hear the click event.
                if (!isDragging && event.action == MotionEvent.ACTION_UP) {
                    performClick()
                }
                isDragging = false
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    override fun performClick(): Boolean {
        super.performClick()
        // No click side-effects today — overlay is drag-only — but
        // overriding satisfies the a11y contract and gives us a hook
        // if we ever want to expand/collapse the HUD on tap.
        return true
    }

    private companion object {
        const val BYTES_PER_MB = 1024L * 1024L
    }
}
