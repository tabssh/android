package io.github.tabssh.ui.dialogs

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.AutoCompleteTextView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.core.widget.NestedScrollView
import androidx.fragment.app.viewModels
import androidx.lifecycle.ViewModel
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.button.MaterialButton
import com.google.android.material.snackbar.Snackbar
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import io.github.tabssh.BuildConfig
import io.github.tabssh.utils.logging.Logger
import io.github.tabssh.utils.paste.PasteProviderFactory
import io.github.tabssh.utils.tabSSHApp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Bottom sheet that lets the user:
 *  1. Pick a paste service (overrides the setting for this upload only)
 *  2. Create Paste — upload content and display the URL to copy/share
 *  3. Open Issue  — upload + open a pre-filled GitHub issue in the browser
 *
 * Call [create] to attach log content, or [createStandalone] if you want
 * to paste arbitrary text (no pre-loaded log).
 */
class ReportIssueDialog : BottomSheetDialogFragment() {

    companion object {
        private const val ARG_LOG_TYPE = "log_type"

        // First upload attempt; a service that answers HTTP 413 gets half as much, newest lines first.
        private const val MAX_UPLOAD_BYTES = 1024 * 1024

        private val SERVICE_IDS = io.github.tabssh.utils.paste.PasteServices.IDS

        /**
         * Open the dialog pre-loaded with [logContent] (typically a debug or app log).
         * [logType] is "debug", "app", "error", "audit", or "host".
         */
        fun create(logContent: String, logType: String = "app"): ReportIssueDialog = ReportIssueDialog().apply {
            // The log never goes into the fragment arguments: they are saved through Binder when
            // the activity stops, and a log of a few hundred KB made that transaction fail and
            // crashed the app. It is handed to the dialog's ViewModel instead, which stays in memory.
            staged = logContent
            arguments = Bundle().apply { putString(ARG_LOG_TYPE, logType) }
        }

        // The log of the dialog being opened; the dialog's ViewModel takes it on first use
        @Volatile private var staged: String? = null

        /** Open with empty content — user can still manually paste anything they want. */
        fun createStandalone(): ReportIssueDialog = create("", "app")
    }

    /** The log being reported; survives rotation, and is empty after the process was killed. */
    class Content : ViewModel() {
        var text: String = ""
        var loaded = false
    }

    private val content: Content by viewModels()

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        val ctx = requireContext()
        if (!content.loaded) {
            content.text = staged ?: ""
            staged = null
            content.loaded = true
        }
        val logContent = content.text
        val logType = arguments?.getString(ARG_LOG_TYPE) ?: "app"

        val app = tabSSHApp
        val prefs = app.preferencesManager

        // ── dimension helpers ────────────────────────────────────────────────
        val density = ctx.resources.displayMetrics.density
        fun dp(n: Int) = (n * density).toInt()

        // ── root layout ──────────────────────────────────────────────────────
        val root = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(16), dp(16), dp(24))
        }

        fun lp(
            w: Int = LinearLayout.LayoutParams.MATCH_PARENT,
            h: Int = LinearLayout.LayoutParams.WRAP_CONTENT,
            bottomMargin: Int = dp(12)
        ) = LinearLayout.LayoutParams(w, h).also { it.bottomMargin = bottomMargin }

        // ── heading ──────────────────────────────────────────────────────────
        root.addView(
            TextView(ctx).apply {
                text = ctx.getString(io.github.tabssh.R.string.report_issue_heading)
                textSize = 20f
                setTypeface(null, Typeface.BOLD)
            },
            lp(bottomMargin = dp(16))
        )

        // ── service picker ───────────────────────────────────────────────────
        var selectedServiceId = prefs.getPasteService().let {
            io.github.tabssh.utils.paste.PasteServices.normalise(it)
        }

        val serviceLabels = SERVICE_IDS.map { PasteProviderFactory.labelForService(it, prefs) }

        val serviceLayout = TextInputLayout(
            ctx,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = ctx.getString(io.github.tabssh.R.string.report_issue_paste_service_hint)
            endIconMode = TextInputLayout.END_ICON_DROPDOWN_MENU
        }
        // The server address of the chosen service, editable right here (a blank value means the service default)
        val urlLayout = TextInputLayout(
            ctx,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = ctx.getString(io.github.tabssh.R.string.report_issue_paste_url_hint)
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }
        var urlProgrammatic = false
        val urlEdit = TextInputEditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_URI
            maxLines = 1
            setSingleLine(true)
            setText(prefs.getPasteUrl(selectedServiceId))
            addTextChangedListener(object : android.text.TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) = Unit
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) = Unit
                override fun afterTextChanged(s: android.text.Editable?) {
                    if (!urlProgrammatic) prefs.setPasteUrl(selectedServiceId, s?.toString().orEmpty().trim())
                }
            })
        }
        urlLayout.addView(urlEdit)

        val serviceSpinner = AutoCompleteTextView(ctx).apply {
            setAdapter(ArrayAdapter(ctx, android.R.layout.simple_dropdown_item_1line, serviceLabels))
            setText(PasteProviderFactory.labelForService(selectedServiceId, prefs), false)
            onItemClickListener = AdapterView.OnItemClickListener { _, _, pos, _ ->
                selectedServiceId = SERVICE_IDS[pos]
                prefs.setPasteService(selectedServiceId)
                urlProgrammatic = true
                urlEdit.setText(prefs.getPasteUrl(selectedServiceId))
                urlProgrammatic = false
            }
        }
        serviceLayout.addView(serviceSpinner)
        root.addView(serviceLayout, lp())
        root.addView(urlLayout, lp())

        // ── title field ──────────────────────────────────────────────────────
        val titleLayout = TextInputLayout(
            ctx,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = ctx.getString(io.github.tabssh.R.string.report_issue_title_hint)
            helperText = ctx.getString(io.github.tabssh.R.string.report_issue_title_helper)
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }
        val titleEdit = TextInputEditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            maxLines = 1
            setSingleLine(true)
        }
        titleLayout.addView(titleEdit)
        root.addView(titleLayout, lp())

        // ── description field (hidden until Open Issue is tapped) ────────────
        val descLayout = TextInputLayout(
            ctx,
            null,
            com.google.android.material.R.attr.textInputOutlinedStyle
        ).apply {
            hint = ctx.getString(io.github.tabssh.R.string.report_issue_description_hint)
            visibility = View.GONE
            endIconMode = TextInputLayout.END_ICON_CLEAR_TEXT
        }
        val descEdit = TextInputEditText(ctx).apply {
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
            minLines = 4
            maxLines = 7
            gravity = android.view.Gravity.TOP or android.view.Gravity.START
        }
        descLayout.addView(descEdit)
        root.addView(descLayout, lp())

        // ── progress ─────────────────────────────────────────────────────────
        val progress = ProgressBar(ctx).apply { visibility = View.GONE }
        root.addView(
            progress,
            lp(
                w = LinearLayout.LayoutParams.WRAP_CONTENT,
                bottomMargin = dp(8)
            ).also { it.gravity = android.view.Gravity.CENTER_HORIZONTAL }
        )

        // ── result row (URL + Copy) — hidden until upload succeeds ────────────
        val resultRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        // The link wraps over as many lines as it needs and the Copy button sits under it, so nothing is cut off
        val resultUrl = TextView(ctx).apply {
            textSize = 16f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextIsSelectable(true)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        val copyBtn = MaterialButton(
            ctx,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = ctx.getString(io.github.tabssh.R.string.copy_button)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).also {
                it.topMargin = dp(8)
                it.gravity = android.view.Gravity.END
            }
        }
        resultRow.addView(resultUrl)
        resultRow.addView(copyBtn)
        root.addView(resultRow, lp(bottomMargin = dp(16)))

        // ── action buttons ───────────────────────────────────────────────────
        val buttonRow = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }

        val pasteBtn = MaterialButton(ctx).apply {
            text = ctx.getString(io.github.tabssh.R.string.report_issue_heading)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                .also { it.marginEnd = dp(8) }
        }
        val issueBtn = MaterialButton(
            ctx,
            null,
            com.google.android.material.R.attr.materialButtonOutlinedStyle
        ).apply {
            text = ctx.getString(io.github.tabssh.R.string.report_issue_open_issue_button)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        buttonRow.addView(pasteBtn)
        buttonRow.addView(issueBtn)
        root.addView(buttonRow, lp(bottomMargin = 0))

        // ── helpers ───────────────────────────────────────────────────────────

        fun setUploading(uploading: Boolean) {
            progress.visibility = if (uploading) View.VISIBLE else View.GONE
            pasteBtn.isEnabled = !uploading
            issueBtn.isEnabled = !uploading
        }

        fun showResult(url: String) {
            resultUrl.text = url
            resultRow.visibility = View.VISIBLE
            copyBtn.setOnClickListener {
                io.github.tabssh.utils.ClipboardHelper.copy(ctx, ctx.getString(io.github.tabssh.R.string.report_issue_clipboard_label), url, sensitive = false)
                com.google.android.material.snackbar.Snackbar.make(
                    root,
                    io.github.tabssh.R.string.report_issue_url_copied_toast,
                    com.google.android.material.snackbar.Snackbar.LENGTH_SHORT
                ).show()
            }
        }

        fun preparedContent(maxBytes: Int): String {
            // Both debug and app logs are sanitized at write time in Logger —
            // no post-hoc full-blob regex pass needed here.
            val tidied = io.github.tabssh.utils.paste.PasteText.tidy(logContent)
            return io.github.tabssh.utils.paste.LogUploadFit.fit(tidied, maxBytes)
        }

        fun upload(
            onSuccess: (url: String) -> Unit
        ) {
            setUploading(true)
            lifecycleScope.launch {
                try {
                    val title = titleEdit.text.toString().trim().ifBlank {
                        io.github.tabssh.utils.paste.PasteText.defaultTitle(io.github.tabssh.BuildConfig.VERSION_NAME)
                    }
                    val url = withContext(Dispatchers.IO) {
                        val provider = PasteProviderFactory.createForService(selectedServiceId, prefs, app.uiTextResolver)
                        var limit = MAX_UPLOAD_BYTES
                        var result: io.github.tabssh.utils.paste.PasteResult
                        while (true) {
                            try {
                                result = provider.create(title, preparedContent(limit))
                                break
                            } catch (e: CancellationException) {
                                throw e
                            } catch (e: Exception) {
                                val next = if (io.github.tabssh.utils.paste.LogUploadFit.isTooLarge(e)) {
                                    io.github.tabssh.utils.paste.LogUploadFit.smaller(limit)
                                } else {
                                    null
                                }
                                if (next == null) throw e
                                io.github.tabssh.utils.logging.Logger.w("ReportIssueDialog", "Paste service refused $limit bytes as too large; retrying with $next")
                                limit = next
                            }
                        }
                        // Remember the paste so it can be reviewed and deleted from My pastes.
                        io.github.tabssh.utils.paste.PasteTracker
                            .from(app.database, prefs)
                            .record(result, title)
                        result.url
                    }
                    setUploading(false)
                    showResult(url)
                    onSuccess(url)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    setUploading(false)
                    Snackbar.make(root, ctx.getString(io.github.tabssh.R.string.error_mapper_generic), Snackbar.LENGTH_LONG)
                        .setAction(io.github.tabssh.R.string.retry) { upload(onSuccess) }
                        .show()
                }
            }
        }

        // ── "Create Paste" ────────────────────────────────────────────────────
        pasteBtn.setOnClickListener {
            upload { /* just show the result row — nothing else to do */ }
        }

        // ── "Open Issue" ──────────────────────────────────────────────────────
        issueBtn.setOnClickListener {
            // First tap: reveal the description field so the user can fill it.
            // Second tap (description already visible): validate and proceed.
            if (descLayout.visibility != View.VISIBLE) {
                descLayout.visibility = View.VISIBLE
                issueBtn.text = ctx.getString(io.github.tabssh.R.string.report_issue_submit_button)
                return@setOnClickListener
            }

            val issueTitle = titleEdit.text.toString().trim()
            val description = descEdit.text.toString().trim()
            if (issueTitle.isBlank()) {
                titleLayout.error = ctx.getString(io.github.tabssh.R.string.report_issue_title_required)
                return@setOnClickListener
            }
            titleLayout.error = null
            if (description.isBlank()) {
                descLayout.error = ctx.getString(io.github.tabssh.R.string.report_issue_description_required)
                return@setOnClickListener
            }
            descLayout.error = null

            upload { url ->
                val deviceInfo = buildString {
                    appendLine("- App: TabSSH ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("- Commit: ${BuildConfig.GIT_COMMIT_ID}")
                    // Matches the build_epoch line in the release's version.txt, so a
                    // report can be tied to the exact build that produced it
                    appendLine("- Build epoch: ${BuildConfig.BUILD_EPOCH}")
                    appendLine("- Android: ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
                    appendLine("- Device: ${Build.MANUFACTURER} ${Build.MODEL}")
                    append("- Log type: $logType")
                }
                val body = buildString {
                    appendLine("## Description")
                    appendLine(description)
                    appendLine()
                    appendLine("## Log")
                    appendLine(url)
                    appendLine()
                    appendLine("## Environment")
                    append(deviceInfo)
                }
                val githubUrl = "https://github.com/tabssh/android/issues/new" +
                    "?title=${Uri.encode(issueTitle)}" +
                    "&body=${Uri.encode(body)}" +
                    "&labels=bug"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(githubUrl)))
                dismiss()
            }
        }

        // Wrap in a NestedScrollView so content is always reachable on small
        // screens regardless of sheet expansion state.
        val scroll = NestedScrollView(ctx).apply {
            isFillViewport = true
            addView(root)
        }
        return scroll
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)
        // Expand the sheet immediately so the form is fully visible without
        // the user having to swipe it up. Also set a sensible peek height
        // (240 dp) so partial-expand still shows the primary action buttons.
        val sheet = (dialog as? BottomSheetDialog) ?: return
        val density = resources.displayMetrics.density
        val behavior = sheet.behavior
        behavior.skipCollapsed = true
        behavior.peekHeight = (240 * density).toInt()
        behavior.state = BottomSheetBehavior.STATE_EXPANDED
    }
}
