package io.github.tabssh.terminal.recording

import android.content.Context
import io.github.tabssh.utils.RecordingFileNames
import io.github.tabssh.utils.VideoRecordingStorage
import io.github.tabssh.utils.logging.Logger
import java.io.OutputStreamWriter
import java.io.Writer
import org.json.JSONArray
import org.json.JSONObject

/**
 * Writes an [asciicast v2](https://docs.asciinema.org/manual/asciicast/v2/)
 * `.cast` file — a JSON-lines event stream of terminal output + timing.
 *
 * Companion to the mp4 side of the session video recorder:
 * SSH-tab-only, tapping the same
 * [io.github.tabssh.terminal.TermuxBridge] output hook mechanism the
 * plain-text [SessionRecorder] already uses, but through its own independent
 * `castRecorder` field so the two features (existing "Transcript" vs. this
 * new "Session Recording") never share or contend for state.
 *
 * API deliberately mirrors [SessionRecorder]'s shape (start/record/stop/
 * isRecording/getCurrentFilePath) for a consistent call-site pattern.
 */
class AsciinemaCastWriter(
    private val context: Context,
    private val connectionName: String,
    private val columns: Int,
    private val rows: Int
) {

    private companion object {
        // Same cap rationale as SessionRecorder.MAX_TRANSCRIPT_BYTES: bounds
        // worst-case storage for a runaway/looping remote output stream.
        const val MAX_CAST_BYTES = 32L * 1024 * 1024
    }

    // Guards writer/isRecording/bytesWritten/startElapsedNanos: recordOutput
    // runs on the bridge's IO read loop while start/stop run on Main.
    private val lock = Any()

    @Volatile
    private var isRecording = false
    private var currentFilename: String? = null
    private var writer: Writer? = null
    private var bytesWritten = 0L
    private var startNanos = 0L

    fun startRecording() {
        synchronized(lock) {
            if (isRecording) return

            var w: Writer? = null
            val filename = RecordingFileNames.create("cast", connectionName, "cast")
            try {
                val out = VideoRecordingStorage.openCastOutputStream(context, filename)
                    ?: throw java.io.IOException("Unable to open output stream for $filename")
                w = OutputStreamWriter(out, Charsets.UTF_8)

                val headerLine = encodeCastHeaderJson(
                    columns,
                    rows,
                    System.currentTimeMillis() / 1000L,
                    connectionName
                ) + "\n"
                w.write(headerLine)
                w.flush()

                writer = w
                currentFilename = filename
                bytesWritten = headerLine.toByteArray(Charsets.UTF_8).size.toLong()
                startNanos = System.nanoTime()
                isRecording = true
                Logger.i("AsciinemaCastWriter", "Started cast recording: $filename")
            } catch (e: Exception) {
                try {
                    w?.close()
                } catch (swallowed: Exception) {
                    io.github.tabssh.utils.logging.Logger.d("AsciinemaCastWriter", "Ignored ${swallowed.javaClass.simpleName}: ${swallowed.message}", swallowed)
                }
                writer = null
                VideoRecordingStorage.discardPendingFile(context, filename)
                Logger.e("AsciinemaCastWriter", "Failed to start", e)
            }
        }
    }

    fun recordOutput(data: String) {
        // Cheap unsynchronized pre-check, matching SessionRecorder.recordOutput
        // (same "SSH read loop vs. Main thread" rationale).
        if (!isRecording) return
        synchronized(lock) {
            val w = writer ?: return
            try {
                val elapsedSeconds = (System.nanoTime() - startNanos) / 1_000_000_000.0
                val event = JSONArray().apply {
                    put(elapsedSeconds)
                    put("o")
                    put(data)
                }
                val eventLine = event.toString() + "\n"
                val eventBytes = eventLine.toByteArray(Charsets.UTF_8)
                if (bytesWritten + eventBytes.size > MAX_CAST_BYTES) {
                    Logger.w("AsciinemaCastWriter", "Cast reached the ${MAX_CAST_BYTES / (1024 * 1024)}MB cap, stopping recording")
                    stopRecordingLocked()
                    return
                }
                w.write(eventLine)
                w.flush()
                bytesWritten += eventBytes.size
            } catch (e: Exception) {
                Logger.e("AsciinemaCastWriter", "Write failed", e)
                stopRecordingLocked()
            }
        }
    }

    fun stopRecording() {
        synchronized(lock) { stopRecordingLocked() }
    }

    /**
     * Close the cast file. Caller must hold [lock].
     */
    private fun stopRecordingLocked() {
        if (!isRecording) return

        val w = writer
        writer = null
        isRecording = false
        try {
            w?.close()
        } catch (e: Exception) {
            Logger.e("AsciinemaCastWriter", "Stop close failed", e)
        }
        currentFilename?.let { VideoRecordingStorage.finalizePendingFile(context, it) }
        Logger.i("AsciinemaCastWriter", "Stopped cast recording")
    }

    fun isRecording(): Boolean = isRecording

    fun getCurrentFilePath(): String? = synchronized(lock) { currentFilename }
}

internal fun encodeCastHeaderJson(columns: Int, rows: Int, timestampSeconds: Long, title: String): String = JSONObject().apply {
    put("version", 2)
    put("width", columns)
    put("height", rows)
    put("timestamp", timestampSeconds)
    put("title", title.take(256))
}.toString()
