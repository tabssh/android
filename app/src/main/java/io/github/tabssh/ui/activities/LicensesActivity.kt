package io.github.tabssh.ui.activities

import android.os.Bundle
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.core.view.setPadding
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import io.github.tabssh.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The app's LICENSE.md: its own licenses and those of everything bundled in it. */
class LicensesActivity : TabSSHActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }
        val appBar = layoutInflater.inflate(R.layout.include_app_bar, root, false)
        val toolbar = appBar.findViewById<Toolbar>(R.id.toolbar)
        toolbar.setTitle(R.string.action_license)
        root.addView(appBar)

        // The file is long, so it is shown one paragraph per row instead of in a single TextView
        val list = RecyclerView(this).apply {
            layoutManager = LinearLayoutManager(this@LicensesActivity)
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            clipToPadding = false
        }
        root.addView(list)

        setContentView(root)
        setSupportActionBar(toolbar)

        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                assets.open(ASSET).bufferedReader().use { it.readText() }
            }
            list.adapter = ParagraphAdapter(paragraphs(text))
        }
    }

    private class ParagraphAdapter(private val paragraphs: List<String>) : RecyclerView.Adapter<ParagraphAdapter.Holder>() {

        class Holder(val text: TextView) : RecyclerView.ViewHolder(text)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
            val density = parent.resources.displayMetrics.density
            val text = TextView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT,
                    RecyclerView.LayoutParams.WRAP_CONTENT
                )
                setPadding((PADDING_DP * density).toInt())
                setTextIsSelectable(true)
            }
            return Holder(text)
        }

        override fun onBindViewHolder(holder: Holder, position: Int) {
            holder.text.text = paragraphs[position]
        }

        override fun getItemCount(): Int = paragraphs.size
    }

    companion object {
        private const val ASSET = "LICENSE.md"
        private const val PADDING_DP = 8

        /** [text] split at blank lines, without the Markdown code fences and rules. */
        internal fun paragraphs(text: String): List<String> = text.lineSequence()
            .filterNot { it == "```" || it == "---" }
            .joinToString("\n")
            .split(Regex("\n\\s*\n"))
            .map { it.trim('\n') }
            .filter { it.isNotBlank() }
    }
}
