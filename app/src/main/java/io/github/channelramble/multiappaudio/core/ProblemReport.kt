package io.github.channelramble.multiappaudio.core

import android.content.ContentValues
import android.content.Context
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Everything needed to work out an audio problem after the fact, as plain text: the app's own
 * state, then the raw system dumps it reads (`dumpsys audio` where Android allows it, and
 * `dumpsys media.audio_flinger`). The raw dumps show what the short report can't: each output and
 * what's routed to it, every track's volume and mute flags, the effect chains, the focus stack
 * and the audio service's own event logs.
 *
 * Reports stay on the phone. Automatic ones (taken a little after a car or Bluetooth output
 * connects, which is when problems show up and nobody has a hand free) go to the app's own
 * folder and only the newest few are kept.
 */
object ProblemReport {
    /** Android Auto's phone app. */
    const val ANDROID_AUTO = "com.google.android.projection.gearhead"
    private const val AA_LINES = 60
    private const val MAX_SECTION_CHARS = 600_000
    private val AA_TIMESTAMP = Regex("""^\d\d-\d\d \d\d:\d\d:\d\d\.\d{3} """)
    private val AA_KEEP = listOf(
        "Requesting initial Android audio focus", "to HU for app", "Send focus request to HU", "Not sending focus request to HU",
        "not allowed while in call", "Deferring GAIN focus request", "Got audio focus state from car",
        "Received focus change from HU", "Received onAudioFocusGrant", "Received onAudioFocusLoss",
        "Requesting bottom half", "Couldn't get bottom half", "bottom half starts streaming", "focus gain, bottom half",
        "Critical error", "Car connection state changed",
    )
    /** Notification sounds take focus all the time; they say nothing about the car. */
    private val AA_DROP = listOf("packageName: com.android.systemui")
    private const val DIR = "reports"
    private const val KEEP = 6
    private val STAMP = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US)

    /** The short report: what the app knows, without the raw dumps. */
    fun summary(context: Context, settings: String, helper: String, log: String, dump: AudioDump?): String = buildString {
        appendLine("Multi-App Audio report, ${Date()}")
        appendLine("app: ${versionName(context)}")
        appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}")
        appendLine("setting multi_audio_focus_enabled=${runCatching { Settings.System.getInt(context.contentResolver, "multi_audio_focus_enabled", 0) }.getOrDefault(-1)}")
        appendLine(settings)
        appendLine("outputs: " + outputs(context))
        appendLine("audio sessions: ${dump?.let { "readable (${it.source}, ${AudioDump.lastCaptureMs} ms)" } ?: AudioDump.lastFailure}")
        appendLine("helper: $helper")
        MultiVolume.read(context)?.let { seen ->
            appendLine(
                "Motorola Multi-volume: ${seen.commands.size} level command(s) in the audio server's log, last " +
                    "${seen.lastAgeMs?.let { "${it / 1000} s ago" } ?: "none"}, turned down: ${seen.turnedDown}"
            )
        }
        appendLine()
        appendLine("---- focus (dumpsys audio) ----")
        appendLine(dump?.focusSection() ?: "(unavailable: ${AudioDump.lastFailure})")
        appendLine()
        appendLine("---- players ----")
        dump?.players?.forEach { p ->
            appendLine("${context.packageManager.packagesForUid(p.uid).firstOrNull() ?: "uid ${p.uid}"} $p")
        } ?: appendLine("(unavailable: ${AudioDump.lastFailure})")
        androidAutoAudio(context)?.let { lines ->
            appendLine()
            appendLine("---- Android Auto audio (its own log: what it asked the car for, and the answers) ----")
            if (lines.isEmpty()) appendLine("(nothing logged since the phone started)") else lines.forEach { appendLine(it) }
        }
        appendLine()
        appendLine("---- helper log ----")
        appendLine(log)
    }

    /** The short report followed by the raw dumps. Blocking; call off the main thread. */
    fun full(context: Context, reason: String, summary: String): String = buildString {
        appendLine("reason: $reason")
        append(summary)
        // Android Auto's own service dump carries its log of what it asked the car for and what
        // the car answered; media_session and bluetooth_manager show which app had the media
        // buttons and each Bluetooth device's remembered volume.
        val sections = listOf(
            "dumpsys ${AudioDump.AUDIO_SERVICE}" to Pair(AudioDump.AUDIO_SERVICE, emptyArray<String>()),
            "dumpsys ${AudioDump.AUDIO_FLINGER}" to Pair(AudioDump.AUDIO_FLINGER, emptyArray()),
            "dumpsys media_session" to Pair("media_session", emptyArray()),
            "dumpsys bluetooth_manager" to Pair("bluetooth_manager", emptyArray()),
        ) + if (isInstalled(context, ANDROID_AUTO)) {
            listOf("dumpsys activity service $ANDROID_AUTO" to Pair("activity", arrayOf("service", ANDROID_AUTO)))
        } else {
            emptyList()
        }
        for ((title, call) in sections) {
            appendLine()
            appendLine("======== $title ========")
            val text = AudioDump.raw(context, call.first, call.second)
            appendLine(text?.let(::capped) ?: "(not readable: ${AudioDump.rawFailure(context, call.first, call.second)})")
        }
    }

    /**
     * What Android Auto asked the car for and what the car answered, from Android Auto's own log
     * (its service dump; needs DUMP). Null when Android Auto isn't installed or can't be read.
     * Blocking; call off the main thread.
     */
    fun androidAutoAudio(context: Context, max: Int = AA_LINES): List<String>? {
        if (!isInstalled(context, ANDROID_AUTO)) return null
        val dump = AudioDump.raw(context, "activity", arrayOf("service", ANDROID_AUTO)) ?: return null
        return androidAutoFocusLines(dump, max)
    }

    /**
     * The telling lines of Android Auto's log, oldest first. Both of its services print the same
     * audio log, so lines are de-duplicated; the chatter around a session ending is left out.
     */
    fun androidAutoFocusLines(dump: String, max: Int = AA_LINES): List<String> = dump.lineSequence()
        .map { it.trim() }
        .filter { line -> AA_TIMESTAMP.containsMatchIn(line) && AA_KEEP.any { line.contains(it) } && AA_DROP.none { line.contains(it) } }
        .distinct()
        .sorted() // "MM-dd HH:mm:ss.SSS" prefixes sort by time within a year
        .toList()
        .takeLast(max)

    private fun capped(text: String): String =
        if (text.length <= MAX_SECTION_CHARS) text else text.take(MAX_SECTION_CHARS) + "\n(cut at $MAX_SECTION_CHARS characters)"

    private fun isInstalled(context: Context, pkg: String): Boolean =
        runCatching { context.packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    /** Saves an automatic report in the app's folder and trims old ones. Null if storage isn't there. */
    fun saveAutomatic(context: Context, text: String): File? = runCatching {
        val dir = context.getExternalFilesDir(DIR) ?: return null
        val file = File(dir, "report-${STAMP.format(Date())}.txt")
        file.writeText(text)
        dir.listFiles()?.sortedByDescending { it.lastModified() }?.drop(KEEP)?.forEach { it.delete() }
        file
    }.getOrNull()

    /** Saves a report the user asked for into Downloads, where the Files app shows it. Returns its name. */
    fun saveToDownloads(context: Context, text: String): String? = runCatching {
        val name = "MultiAppAudio-report-${STAMP.format(Date())}.txt"
        val values = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, name)
            put(MediaStore.Downloads.MIME_TYPE, "text/plain")
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
        }
        val uri = context.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) ?: return null
        context.contentResolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: return null
        name
    }.getOrNull()

    fun automaticCount(context: Context): Int =
        runCatching { context.getExternalFilesDir(DIR)?.listFiles()?.size ?: 0 }.getOrDefault(0)

    fun outputs(context: Context): String =
        context.getSystemService(AudioManager::class.java).getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .joinToString { "${it.type}:${it.productName}" }

    private fun versionName(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: "?"
}
