package io.github.channelramble.multiappaudio.core

import android.content.ContentValues
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.Settings
import java.io.File
import java.time.LocalDateTime
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Everything needed to work out an audio problem after the fact, as plain text: the app's own
 * state, then the raw system dumps it reads (`dumpsys audio` where Android allows it,
 * `media.audio_flinger` and `media.audio_policy`). The raw dumps show what the short report
 * can't: each output and what's routed to it, every track's volume and mute flags, the effect
 * chains, the focus stack and the audio service's own event logs.
 *
 * Reports show which apps played and when, calls and car connections, and (full reports)
 * Android's audio, media and Bluetooth state. Before any of that leaves the app, Bluetooth
 * addresses are cut to their last two bytes and device names are taken out ([ReportRedactor]),
 * and every report starts by saying what's left in it ([PRIVACY_NOTE]): issues are public.
 *
 * Reports stay on the phone. Automatic ones (taken a little after a car or Bluetooth output
 * connects, which is when problems show up and nobody has a hand free) go to the app's own
 * folder, and only the newest few of each kind are kept.
 */
object ProblemReport {
    /** Android Auto's phone app. */
    const val ANDROID_AUTO = "com.google.android.projection.gearhead"

    /** What set off an automatic report ([saveAutomatic]); each kind keeps its own newest few. */
    const val TRIGGER_CAR = "car"
    const val TRIGGER_BLUETOOTH = "bt"
    const val TRIGGER_OTHER = "other"

    /**
     * How long a report made for an issue may be. GitHub refuses an issue over 65,536
     * characters; this leaves room for the user's own words around it.
     */
    const val ISSUE_CHARS = 60_000

    /** The first lines of every report. */
    const val PRIVACY_NOTE =
        "Before you share this report, read it: GitHub issues are public. It shows which apps played\n" +
            "and when, call and car connection times, your audio devices by type, and in a full report\n" +
            "Android's own audio, media and Bluetooth state. Bluetooth addresses (all but the last two\n" +
            "bytes), device names and the titles of what was playing have been taken out."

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
    private const val AUDIO_POLICY = "media.audio_policy"

    /** In a report for an issue, the most each of these may take; the helper log gets the rest. */
    private const val FOCUS_CHARS = 6_000
    private const val PLAYERS_CHARS = 6_000
    private const val AA_CHARS = 12_000

    /** The folder automatic reports go to, under the app's external files (getExternalFilesDir). */
    const val DIR = "reports"
    private val KEEP = mapOf(TRIGGER_CAR to 4, TRIGGER_BLUETOOTH to 2)
    private const val KEEP_OTHER = 2

    /** A save that has been unfinished this long was cut short (the process died). */
    private const val STALE_TEMP_MS = 10 * 60_000L

    /** How a save names the report it is still writing (File.createTempFile adds a number). */
    private const val TEMP_PREFIX = "report-"
    private const val TEMP_SUFFIX = ".tmp"

    /**
     * How automatic reports are named: "report-car-20261129-031616.txt", "-2" for a second one in
     * the same second; the test builds up to 0.6.0-rc8 gave no kind: "report-20261129-031616.txt"
     * (see [unredacted]). The groups are the kind (empty for those), the time and the number
     * (empty for the first).
     */
    val REPORT_FILE = Regex("""^report-(?:([a-z]+)-)?(\d{8}-\d{6})(?:-(\d+))?\.txt$""")

    /**
     * Whether [name] is a report saved without a kind. Kinds came with [ReportRedactor], so nothing
     * was taken out of such a report: it has full Bluetooth addresses, device names and titles,
     * and mustn't be listed or handed out. [trimAutomatic] deletes it by its age, like any other.
     */
    fun unredacted(name: String): Boolean = REPORT_FILE.matchEntire(name)?.groupValues?.get(1)?.isEmpty() == true

    /** Immutable, so safe from the report thread and the screen's at once (SimpleDateFormat isn't). */
    private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss", Locale.US)
    private val WHEN = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss zzz", Locale.US)

    private val BLUETOOTH = setOf(
        AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_BLE_HEADSET,
        AudioDeviceInfo.TYPE_BLE_SPEAKER, AudioDeviceInfo.TYPE_BLE_BROADCAST, AudioDeviceInfo.TYPE_HEARING_AID,
    )

    /**
     * The short report: what the app knows, without the raw dumps. [forIssue]: for pasting into a
     * GitHub issue, so cut to fit [ISSUE_CHARS] (the oldest log lines go first, and it says how
     * many) and fenced, so GitHub shows it as it is instead of as Markdown. Blocking.
     */
    fun summary(
        context: Context, settings: String, helper: String, log: String, capture: AudioDump.Capture, forIssue: Boolean = false,
    ): String {
        // The capture carries its own failure, so another thread's scan can't change what this says.
        val dump = capture.dump
        val failure = capture.problem
        val audio = context.getSystemService(AudioManager::class.java)
        val redactor = redactor(audio)
        val head = buildString {
            appendLine("Multi-App Audio report, ${WHEN.format(ZonedDateTime.now())}")
            appendLine("app: ${version(context)}")
            appendLine("device: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.DISPLAY}")
            appendLine("setting multi_audio_focus_enabled=${runCatching { Settings.System.getInt(context.contentResolver, "multi_audio_focus_enabled", 0) }.getOrDefault(-1)}")
            appendLine(settings)
            appendLine("outputs: " + outputs(audio))
            appendLine("media volume: " + mediaVolume(audio))
            appendLine("audio sessions: ${dump?.let { "readable (${it.source}, ${capture.ms} ms)" + (it.unparsed?.let { u -> ", players unreadable: $u" } ?: "") } ?: failure}")
            appendLine("helper: $helper")
            MultiVolume.read(context)?.let { appendLine("Motorola Multi-volume: " + describe(context, it)) }
        }
        val players = dump?.players?.map { p ->
            "${context.packageManager.packagesForUid(p.uid).firstOrNull() ?: "uid ${p.uid}"} $p"
        } ?: listOf("(unavailable: $failure)")
        val sections = listOfNotNull(
            Section("focus (dumpsys audio)", (dump?.focusSection() ?: "(unavailable: $failure)").lines(), maxChars = FOCUS_CHARS),
            Section("players", players, maxChars = PLAYERS_CHARS),
            androidAutoAudio(context)?.let { lines ->
                Section(
                    "Android Auto audio (its own log: what it asked the car for, and the answers)",
                    lines.ifEmpty { listOf("(nothing logged since the phone started)") }, newestLast = true, maxChars = AA_CHARS,
                )
            },
            Section("helper log", log.lines(), newestLast = true),
        ).map { it.copy(lines = redactor.redact(it.lines.joinToString("\n")).lines()) }
        // The note goes in as it is: no device name can change it, and full() can take it off.
        val note = PRIVACY_NOTE + "\n\n"
        if (!forIssue) return note + layout(redactor.redact(head), sections)
        val room = ISSUE_CHARS - note.length - FENCE.length * 2
        return FENCE + note + layout(redactor.redact(head), sections, room).trimEnd('\n') + "\n```"
    }

    private const val FENCE = "```\n"

    /** The short report followed by the raw dumps. Blocking; call off the main thread. */
    fun full(context: Context, reason: String, summary: String): String {
        // Android Auto's own service dump carries its log of what it asked the car for and what
        // the car answered; media_session and bluetooth_manager show which app had the media
        // buttons and each Bluetooth device's remembered volume, and audio_policy each output's
        // volume (AudioService's dump, which has the volume indexes, is locked on Android 17).
        val calls = listOf(
            "dumpsys ${AudioDump.AUDIO_SERVICE}" to Pair(AudioDump.AUDIO_SERVICE, emptyArray<String>()),
            "dumpsys ${AudioDump.AUDIO_FLINGER}" to Pair(AudioDump.AUDIO_FLINGER, emptyArray()),
            "dumpsys $AUDIO_POLICY" to Pair(AUDIO_POLICY, emptyArray()),
            "dumpsys media_session" to Pair("media_session", emptyArray()),
            "dumpsys bluetooth_manager" to Pair("bluetooth_manager", emptyArray()),
        ) + if (isInstalled(context, ANDROID_AUTO)) {
            listOf("dumpsys activity service $ANDROID_AUTO" to Pair("activity", arrayOf("service", ANDROID_AUTO)))
        } else {
            emptyList()
        }
        val dumps = calls.map { (title, call) ->
            // One dump each: readRaw says why it failed without reading it a second time.
            val raw = AudioDump.readRaw(context, call.first, call.second)
            title to (raw.text?.let(::capped) ?: "(not readable: ${raw.failure})")
        }
        val redactor = redactor(context.getSystemService(AudioManager::class.java), dumps.map { it.second })
        return buildString {
            appendLine(PRIVACY_NOTE)
            appendLine()
            appendLine("reason: $reason")
            append(redactor.redact(summary.removePrefix(PRIVACY_NOTE).trimStart('\n')))
            for ((title, text) in dumps) {
                appendLine()
                appendLine("======== $title ========")
                appendLine(redactor.redact(text))
            }
        }
    }

    /** One part of the short report. [newestLast]: its lines are oldest first, so cutting keeps the end. */
    data class Section(val title: String, val lines: List<String>, val newestLast: Boolean = false, val maxChars: Int? = null)

    /**
     * [head] and [sections] as report text. Within [limit], each section with a
     * [Section.maxChars] is cut to it and the others share what's left; whatever a section
     * leaves out, it says so, pointing at the full report.
     */
    fun layout(head: String, sections: List<Section>, limit: Int? = null): String {
        val kept = sections.map { s -> if (limit == null) s.lines else s.maxChars?.let { fit(s.lines, it, s.newestLast) } }
            .toMutableList()
        if (limit != null) {
            // What's fixed, counting each section's title and its note about what was left out.
            val used = head.length + sections.indices.sumOf { render(sections[it], kept[it].orEmpty()).length + NOTE_ALLOWANCE }
            val open = sections.indices.filter { kept[it] == null }
            val share = if (open.isEmpty()) 0 else (limit - used) / open.size
            for (i in open) kept[i] = fit(sections[i].lines, share, sections[i].newestLast)
        }
        return buildString {
            append(head)
            sections.forEachIndexed { i, s -> append(render(s, kept[i].orEmpty())) }
        }
    }

    private const val NOTE_ALLOWANCE = 80

    private fun render(section: Section, lines: List<String>): String = buildString {
        appendLine()
        appendLine("---- ${section.title} ----")
        lines.forEach { appendLine(it) }
        val left = section.lines.size - lines.size
        if (left > 0) {
            val which = if (section.newestLast) "older" else "more"
            appendLine("($left $which line(s) left out here; Save full report has them all.)")
        }
    }

    /** As many of [lines] as fit in [maxChars]: the newest (last) ones if [newestLast], else the first. */
    private fun fit(lines: List<String>, maxChars: Int, newestLast: Boolean): List<String> {
        var room = maxChars
        val ordered = if (newestLast) lines.asReversed() else lines
        val out = ArrayList<String>()
        for (line in ordered) {
            room -= line.length + 1
            if (room < 0) break
            out += line
        }
        return if (newestLast) out.asReversed() else out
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

    /**
     * What to take out of a report: the Bluetooth devices Android lists now, and any the [dumps]
     * name. The phone's own model stays: it's also the built-in speaker's name.
     */
    private fun redactor(audio: AudioManager, dumps: List<String> = emptyList()): ReportRedactor {
        val listed = runCatching {
            audio.getDevices(AudioManager.GET_DEVICES_ALL).filter { it.type in BLUETOOTH }.map { it.productName.toString() }
        }.getOrDefault(emptyList())
        return ReportRedactor(listed + dumps.flatMap { ReportRedactor.namesIn(it) }, keep = listOfNotNull(Build.MODEL, Build.MANUFACTURER))
    }

    /**
     * Saves an automatic report in the app's folder, then trims old ones. Each [trigger] keeps its
     * own newest few (four car reports, two of each other kind), so everyday earbud connections
     * can't push out the car's. Null if storage isn't there or the write failed; a failed write
     * leaves nothing behind.
     */
    fun saveAutomatic(context: Context, text: String, trigger: String = TRIGGER_OTHER): File? {
        val dir = runCatching { context.getExternalFilesDir(DIR) }.getOrNull() ?: return null
        return saveInto(dir, text, trigger, LocalDateTime.now())
    }

    /**
     * [saveAutomatic] into [dir], named for [now]. Written to a temporary file and renamed when
     * complete, so a full disk or a killed process can't leave half a report that counts as one.
     */
    fun saveInto(dir: File, text: String, trigger: String, now: LocalDateTime): File? {
        val kind = trigger.lowercase(Locale.US).filter { it in 'a'..'z' }.ifEmpty { TRIGGER_OTHER }
        val base = "report-$kind-${STAMP.format(now)}"
        val file = (1..99).asSequence().map { File(dir, if (it == 1) "$base.txt" else "$base-$it.txt") }
            .firstOrNull { !it.exists() } ?: return null
        var temp: File? = null
        val saved = runCatching {
            val t = File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, dir).also { temp = it }
            t.writeText(text)
            check(t.renameTo(file)) { "couldn't rename ${t.name}" }
            file
        }.getOrNull()
        if (saved == null) temp?.delete()
        runCatching { trim(dir) }
        return saved
    }

    /**
     * Deletes the automatic reports older than [maxAgeMs]. Only the newest few of each kind are
     * kept, but without this they'd stay on the phone for good, full system dumps and all.
     * Blocking; returns how many went.
     */
    fun trimAutomatic(context: Context, maxAgeMs: Long): Int {
        val dir = runCatching { context.getExternalFilesDir(DIR) }.getOrNull() ?: return 0
        return trimAutomatic(dir, maxAgeMs, System.currentTimeMillis())
    }

    /**
     * [trimAutomatic] in [dir], as of [now] (System.currentTimeMillis). It also drops what a
     * cut-short save left (not counted): with automatic reports off, no save comes to do it.
     */
    fun trimAutomatic(dir: File, maxAgeMs: Long, now: Long): Int {
        dropUnfinished(dir, now - STALE_TEMP_MS)
        return dir.listFiles().orEmpty().count { f ->
            // 0 when it can't be read: such a report stays, it may be new.
            val savedAt = f.lastModified()
            f.isFile && REPORT_FILE.matches(f.name) && savedAt > 0 && now - savedAt > maxAgeMs && f.delete()
        }
    }

    /**
     * Deletes what saves cut short (the process died while writing) left in [dir]: their
     * temporary files last written before [before], since a newer one may still be being
     * written. Returns how many went.
     */
    fun dropUnfinished(dir: File, before: Long): Int = dir.listFiles().orEmpty().count { f ->
        f.isFile && f.name.startsWith(TEMP_PREFIX) && f.name.endsWith(TEMP_SUFFIX) && f.lastModified() < before && f.delete()
    }

    /** Keeps the newest few reports of each kind and drops what a cut-short save left behind. */
    private fun trim(dir: File) {
        dropUnfinished(dir, System.currentTimeMillis() - STALE_TEMP_MS)
        dir.listFiles().orEmpty().mapNotNull { f -> REPORT_FILE.matchEntire(f.name)?.let { f to it } }
            .groupBy { (_, m) -> m.groupValues[1].ifEmpty { TRIGGER_OTHER } }
            .forEach { (kind, reports) ->
                reports.sortedWith(
                    compareByDescending<Pair<File, MatchResult>> { it.second.groupValues[2] }
                        .thenByDescending { it.second.groupValues[3].toIntOrNull() ?: 1 }
                ).drop(KEEP[kind] ?: KEEP_OTHER).forEach { it.first.delete() }
            }
    }

    /**
     * Saves a report the user asked for into Downloads, where the Files app shows it. Returns its
     * name as saved (Downloads adds " (1)" if the name is taken), or null; a failed save leaves no
     * file behind.
     */
    fun saveToDownloads(context: Context, text: String): String? {
        val resolver = context.contentResolver
        val name = "MultiAppAudio-report-${STAMP.format(LocalDateTime.now())}.txt"
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, name)
            put(MediaStore.MediaColumns.MIME_TYPE, "text/plain")
            put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            // Hidden from other apps, and the Files app, until it's complete.
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = runCatching { resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values) }.getOrNull() ?: return null
        val written = runCatching {
            resolver.openOutputStream(uri)?.use { it.write(text.toByteArray()) } ?: error("no stream")
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            check(resolver.update(uri, done, null, null) == 1) { "not published" }
        }.isSuccess
        if (!written) {
            runCatching { resolver.delete(uri, null, null) }
            return null
        }
        return runCatching {
            resolver.query(uri, arrayOf(MediaStore.MediaColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull() ?: name
    }

    /** How many automatic reports are kept on the phone. */
    fun automaticCount(context: Context): Int = runCatching {
        context.getExternalFilesDir(DIR)?.listFiles()?.count { REPORT_FILE.matches(it.name) } ?: 0
    }.getOrDefault(0)

    /**
     * Each output as type:name. A Bluetooth one goes by its address as Android shows it to apps
     * (all but the last two bytes masked), since its name is often a person's.
     */
    fun outputs(context: Context): String = outputs(context.getSystemService(AudioManager::class.java))

    private fun outputs(audio: AudioManager): String =
        audio.getDevices(AudioManager.GET_DEVICES_OUTPUTS).joinToString { describe(it) }

    private fun describe(device: AudioDeviceInfo): String =
        if (device.type in BLUETOOTH) "${device.type}:bluetooth ${device.address}".trimEnd() else "${device.type}:${device.productName}"

    /**
     * The phone's media volume and where media goes now: the first thing to check when a car is
     * silent, since Android remembers a volume per output and a 0 there plays nothing.
     */
    private fun mediaVolume(audio: AudioManager): String = runCatching {
        val music = AudioManager.STREAM_MUSIC
        val level = "${audio.getStreamVolume(music)} of ${audio.getStreamMaxVolume(music)}" +
            if (audio.isStreamMute(music)) ", muted" else ""
        // Where media is routed can only be asked from Android 13.
        val route = if (Build.VERSION.SDK_INT >= 33) {
            val media = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build()
            audio.getAudioDevicesForAttributes(media).joinToString { describe(it) }.ifEmpty { "nothing" }
        } else {
            null
        }
        if (route == null) level else "$level, media plays to $route"
    }.getOrElse { "unknown (${it.javaClass.simpleName})" }

    /** Multi-volume's part, by app, with how long ago each level was set. */
    private fun describe(context: Context, seen: MultiVolume.Seen): String {
        fun levels(apps: Map<Int, Float>): String = apps.entries.joinToString { (uid, level) ->
            val app = context.packageManager.packagesForUid(uid).firstOrNull() ?: "uid $uid"
            val age = seen.latest[uid]?.let(seen::ageMs)?.let { ", ${it / 1000} s ago" }.orEmpty()
            "$app ${Math.round(level * 100)}%$age"
        }.ifEmpty { "none" }
        val last = seen.lastAgeMs?.let { "${it / 1000} s ago" } ?: "none, or reset since"
        return "${seen.commands.size} command(s) in the audio server's log; last sign it's on: $last; " +
            "turned down now: ${levels(seen.turnedDown)}; earlier: ${levels(seen.turnedDownEarlier)}"
    }

    private fun version(context: Context): String = runCatching {
        val info = context.packageManager.getPackageInfo(context.packageName, 0)
        "${info.versionName} (versionCode ${info.longVersionCode})"
    }.getOrNull() ?: "?"
}
