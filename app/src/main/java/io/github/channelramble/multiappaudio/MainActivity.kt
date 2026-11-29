package io.github.channelramble.multiappaudio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.app.StatusBarManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.content.res.ColorStateList
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.channelramble.multiappaudio.core.AppOpModes
import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.MultiVolume
import io.github.channelramble.multiappaudio.core.ProblemReport
import io.github.channelramble.multiappaudio.ui.Expressive
import io.github.channelramble.multiappaudio.ui.Expressive.style
import io.github.channelramble.multiappaudio.ui.Palette
import java.util.concurrent.Executors

/**
 * ADB-only front end: one card per feature with a status line, its controls, and the details
 * folded under "Read more". Anything that needs shell privileges is shown as a one-time ADB
 * command; per-app volume and the Android Auto / call helpers run in [AudioControlService].
 */
class MainActivity : Activity() {

    private enum class Level { OK, WARN, OFF }

    /** Selectable ADB commands with a Copy button; hidden while it has no lines. */
    private inner class CommandBlock(caption: String) {
        private val body = text("", 12f, mono = true).apply { setTextIsSelectable(true) }

        val view: LinearLayout = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, dp(8), 0, 0)
            addView(text(caption, 13f, secondary = true))
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                background = surfaceShape(palette.surfaceContainerHighest, 18, FROSTED_INNER_ALPHA)
                setPadding(dp(14), dp(10), dp(8), dp(8))
                addView(body)
                addView(tonalButton("Copy") { copy(body.text.toString()) }, wrap().apply { gravity = Gravity.END })
            })
            visibility = View.GONE
        }

        var lines: List<String> = emptyList()
            set(value) {
                field = value
                body.text = value.joinToString("\n")
                view.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
            }

        fun with(lines: List<String>) = apply { this.lines = lines }
    }

    private val config by lazy { Config.of(this) }
    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var dump: AudioDump? = null

    /** Motorola's own per-app volume: whether this phone has it, and what it was last seen doing. */
    private val hasMultiVolume by lazy { MultiVolume.isInstalled(packageManager) }
    private var multiVolume: MultiVolume.Seen? = null
    private var rendering = false

    private val palette by lazy { Palette(this) }
    private val accent get() = palette.primary
    private val primaryText get() = palette.onSurface
    private val secondaryText get() = palette.onSurfaceVariant

    /** Translucent over the blurred background where the phone blurs windows, solid where not. */
    private var frosted = false
    private val surfaces = ArrayList<Triple<GradientDrawable, Int, Float>>()
    private lateinit var blur: Expressive.Blur

    private lateinit var column: LinearLayout
    private lateinit var setupCard: View
    private lateinit var diagnosticsCard: View

    private lateinit var setupStatus: TextView
    private lateinit var setupMissing: CommandBlock
    private lateinit var setupDetail: TextView
    private lateinit var volumeStatus: TextView
    private lateinit var multiVolumeBox: LinearLayout
    private lateinit var multiVolumeStatus: TextView
    private lateinit var resetVolumes: View
    private lateinit var volumeDetail: TextView
    private lateinit var notificationSwitch: Switch
    private lateinit var boostSwitch: Switch
    private lateinit var stepValue: TextView
    private lateinit var multiStatus: TextView
    private lateinit var multiNote: TextView
    private lateinit var multiTurnOn: CommandBlock
    private lateinit var resumeSwitch: Switch
    private lateinit var aaStatus: TextView
    private lateinit var passThroughStatus: TextView
    private lateinit var passThroughOn: CommandBlock
    private lateinit var passThroughOff: CommandBlock
    private lateinit var passThroughStale: CommandBlock
    private lateinit var aaDetail: TextView
    private lateinit var guardSwitch: Switch
    private lateinit var proxySwitch: Switch
    private lateinit var callSwitch: Switch
    private lateinit var muteStatus: TextView
    private lateinit var muteOn: CommandBlock
    private lateinit var muteOff: CommandBlock
    private lateinit var muteStale: CommandBlock
    private lateinit var diagStatus: TextView
    private lateinit var reportSwitch: Switch
    private lateinit var usageAccess: CommandBlock
    private lateinit var diagText: TextView
    private lateinit var logText: TextView

    private val poll = object : Runnable {
        override fun run() {
            render()
            main.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Decide before the first frame, so the page doesn't flash clear or solid.
        frosted = Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled
        setContentView(buildUi())
        applySurfaces()
        blur = Expressive.Blur(this) { enabled ->
            frosted = enabled
            applySurfaces()
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    override fun onStart() {
        super.onStart()
        blur.start()
    }

    override fun onStop() {
        super.onStop()
        blur.stop()
    }

    override fun onResume() {
        super.onResume()
        AudioControlService.refresh(this)
        refreshDump()
        main.post(poll)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(poll)
    }

    // ------------------------------------------------------------------------------ layout

    private fun buildUi(): View {
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        val scroll = ScrollView(this).apply {
            clipToPadding = false
            addView(column)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom)
                insets
            }
        }

        column.addView(TextView(this).apply {
            text = "Multi-App Audio"
            style(Expressive.Type.DISPLAY, palette.onSurface)
            setPadding(dp(4), dp(28), dp(4), dp(6))
        })
        column.addView(TextView(this).apply {
            text = "Play several apps at once, set each app's volume, and stop Android Auto from " +
                "switching apps. No root needed."
            style(Expressive.Type.BODY_LARGE, palette.onSurfaceVariant)
            setPadding(dp(4), 0, dp(4), dp(8))
        })

        setupCard = card("Setup") {
            setupStatus = statusLine().also { addView(it) }
            addView(summary("One-time permissions, granted over ADB. They survive reboots and updates."))
            setupMissing = CommandBlock("Run once from a computer:").also { addView(it.view) }
            readMore {
                setupDetail = detail("").also { addView(it) }
                addView(
                    detail(
                        "App detection (DUMP) lets the app see which app is playing each sound, for " +
                            "per-app volume and diagnostics. Media control (notification access) lets it " +
                            "pause and resume players for the call and Android Auto helpers. It never " +
                            "reads your notifications."
                    )
                )
                addView(CommandBlock("Both commands:").with(listOf(Adb.grantDump(this@MainActivity), Adb.allowListener(this@MainActivity))).view)
                addView(
                    detail(
                        "Media control can also be turned on in Settings. Sideloaded apps may first need " +
                            "\"Allow restricted settings\" from the app's info page."
                    )
                )
                addView(flatButton("Open notification access settings") {
                    startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                })
            }
        }
        column.addView(setupCard)

        column.addView(card("App volume") {
            volumeStatus = statusLine().also { addView(it) }
            multiVolumeBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                multiVolumeStatus = statusLine().also { addView(it) }
                addView(
                    summary(
                        "Multi-volume is Motorola's own per-app volume, and the two clash: with both " +
                            "on, apps can go silent, over Bluetooth and in the car too. Turn it off " +
                            "and set app volumes here."
                    )
                )
                addView(flatButton("Open Multi-volume settings") { MultiVolume.openSettings(this@MainActivity) })
            }
            addView(multiVolumeBox)
            resetVolumes = flatButton("Reset all to 100%") {
                config.resetVolumes()
                AudioControlService.volumesChanged(this@MainActivity)
                render()
            }.also { addView(it) }
            addView(summary("Turn apps that are playing up or down, right from the notification shade."))
            addView(button("Open App volume") { startActivity(Intent(this@MainActivity, MixerActivity::class.java)) })
            addView(text("The volume panel opens from", 15f).apply { setPadding(0, dp(14), 0, dp(6)) })
            addView(connectedGroup(listOf("Top", "Bottom"), if (config.panelAtTop) 0 else 1) { chosen ->
                config.panelAtTop = chosen == 0
            })
            if (Build.VERSION.SDK_INT >= 33) addView(flatButton("Add Quick Settings tile") { requestTile() })
            notificationSwitch = switch("Keep the App volume notification", config.volumeNotification) { on ->
                config.volumeNotification = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(notificationSwitch)
            boostSwitch = switch("Allow boost above 100%", config.allowBoost) { on ->
                config.allowBoost = on
                AudioControlService.volumesChanged(this@MainActivity)
                render()
            }
            addView(boostSwitch)
            stepValue = TextView(this@MainActivity).apply { style(Expressive.Type.LABEL, accent) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(14), dp(4), dp(14))
                background = Expressive.ripple(null, Palette.alpha(palette.onSurface, 0.10f), Expressive.shape(Color.WHITE, dp(12).toFloat()))
                setOnClickListener { chooseStep() }
                addView(
                    text("Each - / + tap changes volume by", 15f).apply { setPadding(0, 0, dp(12), 0) },
                    LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f),
                )
                addView(stepValue)
            })
            readMore {
                volumeDetail = detail("").also { addView(it) }
                addView(
                    detail(
                        "Expand the App volume notification for - and + buttons, or tap it for sliders. " +
                            "The Quick Settings tile opens the same sliders. Only apps playing right now " +
                            "are listed; an app's level is kept and applies again whenever it plays."
                    )
                )
                addView(
                    detail(
                        "It works like an equalizer app: a volume effect on each app's audio. 100% is " +
                            "the app's normal volume and 0% is silent. Some low-latency game audio can't " +
                            "be adjusted."
                    )
                )
                addView(
                    detail(
                        "Boost lets levels go up to 200%, with a limiter so it can't clip. With boost " +
                            "off, boosted apps play at 100% and get their boost back when you turn it on."
                    )
                )
                addView(
                    detail(
                        "With the notification switch off, the notification only shows while per-app " +
                            "volume or the Android Auto and call helpers are in use."
                    )
                )
            }
        })

        column.addView(card("Multi-app audio") {
            multiStatus = statusLine().also { addView(it) }
            addView(
                summary(
                    "Media apps play together instead of pausing each other. Calls, alarms and " +
                        "navigation still interrupt."
                )
            )
            multiNote = summary("").also { addView(it) }
            multiTurnOn = CommandBlock("Turn on, then reboot once:").also { addView(it.view) }
            resumeSwitch = switch("Resume media after calls", config.resumeAfterCall) { on ->
                config.resumeAfterCall = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(resumeSwitch)
            readMore {
                addView(
                    detail(
                        "This is Android's own multi audio focus mode. Android stores the setting and " +
                            "re-applies it at every boot."
                    )
                )
                addView(CommandBlock("Turn off, then reboot once:").with(listOf(Adb.MULTI_FOCUS_OFF, Adb.REBOOT)).view)
                addView(
                    detail(
                        "Android 16 and 17 have a bug in this mode: apps don't get audio focus back after " +
                            "an interruption. \"Resume media after calls\" covers calls (needs media " +
                            "control). After a navigation prompt, music can stay quieter until you pause " +
                            "and play it."
                    )
                )
                addView(
                    CommandBlock(
                        "Google's own fix is behind a flag you can try. Newer builds may refuse it " +
                            "without root, which is harmless:"
                    ).with(listOf(Adb.FIX_FLAG_ON, Adb.REBOOT)).view
                )
            }
        })

        column.addView(card("Android Auto") {
            aaStatus = statusLine().also { addView(it) }
            addView(
                summary(
                    "Pass-through apps keep playing in the car alongside other audio, and Android Auto " +
                        "can't swap them out."
                )
            )
            passThroughStatus = statusLine().also { addView(it) }
            addView(flatButton("Choose apps") {
                pickApps("Pass-through apps", config.passThroughPackages) { chosen ->
                    config.passThroughPackages = chosen
                    render()
                    AudioControlService.refresh(this@MainActivity)
                }
            })
            passThroughOn = CommandBlock("Run once from a computer:").also { addView(it.view) }
            passThroughStale = CommandBlock(
                "No longer chosen here, but still set in Android. To give these apps audio focus back:"
            ).also { addView(it.view) }
            proxySwitch = switch("Play pass-through apps in the car on their own", config.aaProxy) { on ->
                config.aaProxy = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(proxySwitch)
            guardSwitch = switch("Undo automatic source switches", config.aaGuard) { on ->
                config.aaGuard = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(guardSwitch)
            callSwitch = switch("Pause pass-through apps during calls", config.pauseOnCall) { on ->
                config.pauseOnCall = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(callSwitch)
            readMore {
                aaDetail = detail("").also { addView(it) }
                addView(
                    detail(
                        "While projecting, Android Auto makes every audio focus decision itself: " +
                            "multi-app audio is bypassed, and it can pause YouTube to start YouTube Music. " +
                            "Pass-through apps never ask for audio focus, so Android Auto doesn't see them start."
                    )
                )
                addView(
                    detail(
                        "Play pass-through apps in the car on their own (needs media control): Android " +
                            "Auto only opens the car's audio when an app asks for audio focus, which a " +
                            "pass-through app never does. So when one is playing in the car and nothing " +
                            "else is, this app asks in its place. The pass-through app still can't be " +
                            "paused or swapped out."
                    )
                )
                addView(
                    detail(
                        "Undo automatic source switches (needs media control): if another app replaces a " +
                            "pass-through app within ${config.guardWindowSeconds}s of it starting while " +
                            "Android Auto is connected, that app is paused and the pass-through app " +
                            "resumed, at most twice a minute."
                    )
                )
                passThroughOff = CommandBlock(
                    "Some players won't start without audio focus. If a pass-through app won't play, undo it:"
                ).also { addView(it.view) }
                addView(
                    detail(
                        "Also worth doing once: in Android Auto's settings, turn off starting media " +
                            "automatically. In YouTube Music, turn off letting external devices start playback."
                    )
                )
            }
        })

        column.addView(card("Mute apps") {
            muteStatus = statusLine().also { addView(it) }
            addView(summary("Silence an app completely. Android remembers it, so no helper is needed."))
            addView(flatButton("Choose apps") {
                pickApps("Mute apps", config.mutedPackages) { chosen ->
                    config.mutedPackages = chosen
                    render()
                }
            })
            muteOn = CommandBlock("Run once from a computer:").also { addView(it.view) }
            muteStale = CommandBlock("No longer chosen here, but still muted in Android. To unmute:").also { addView(it.view) }
            readMore {
                addView(detail("Uses Android's PLAY_AUDIO app-op, which persists across reboots."))
                muteOff = CommandBlock("To undo:").also { addView(it.view) }
            }
        })

        diagnosticsCard = card("Diagnostics") {
            diagStatus = statusLine().also { addView(it) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(flatButton("Copy report") { copyReport() })
                addView(flatButton("Refresh") { refreshDump() }, wrap())
            })
            addView(flatButton("Save full report") { saveFullReport() })
            usageAccess = CommandBlock(
                "Optional: to include Android Auto's own log in reports (what it asked the car for), run once:"
            ).also { addView(it.view) }
            reportSwitch = switch("Save a report when a car or Bluetooth connects", config.autoReports) { on ->
                config.autoReports = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(reportSwitch)
            readMore("Show details") {
                addView(
                    detail(
                        "A full report adds Android's own audio state to the short one: every " +
                            "output, track, volume, mute and effect. Save one while a problem is " +
                            "happening and attach it to an issue. The automatic ones are taken about " +
                            "20 seconds and a minute after a car or Bluetooth output connects, stay on " +
                            "the phone in Android/data/$packageName/files/reports, and only the newest " +
                            "six are kept."
                    )
                )
                diagText = text("", 12f, mono = true).also { addView(it) }
                addView(flatButton("Clear log") {
                    AudioControlService.log.clear()
                    render()
                })
                logText = text("", 11f, mono = true).apply { setTextIsSelectable(true) }.also { addView(it) }
            }
        }
        column.addView(diagnosticsCard)

        column.addView(text("github.com/channelramble/multiAPPaudio", 13f, secondary = true).apply {
            setPadding(0, dp(16), 0, 0)
            setOnClickListener {
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/channelramble/multiAPPaudio")))
            }
        })
        return scroll
    }

    // ------------------------------------------------------------------------------ state

    private fun refreshDump() {
        io.execute {
            val d = AudioDump.capture(this)
            val seen = if (hasMultiVolume) MultiVolume.read(this) else null
            main.post {
                dump = d
                multiVolume = seen
                render()
            }
        }
    }

    private fun render() {
        rendering = true
        try {
            val hasDump = AudioDump.hasPermission(this)
            val hasAccess = Config.hasNotificationAccess(this)
            val service = AudioControlService.instance
            val snap = service?.snapshot()

            // Setup: at the top while something is missing, out of the way once done.
            val missing = listOfNotNull(
                Adb.grantDump(this).takeUnless { hasDump },
                Adb.allowListener(this).takeUnless { hasAccess },
            )
            when (missing.size) {
                0 -> setStatus(setupStatus, Level.OK, "All set")
                1 -> setStatus(setupStatus, Level.WARN, "One command left to run")
                else -> setStatus(setupStatus, Level.WARN, "Two commands to run")
            }
            setupMissing.lines = missing
            setupDetail.text = "App detection (DUMP): ${yes(hasDump)}\nMedia control (notification access): ${yes(hasAccess)}"
            placeSetupCard(atTop = missing.isNotEmpty())

            val changed = config.volumes.filterValues { it != 0f }
            val applied = snap?.volumes.orEmpty()
            when {
                service?.silentOutput == true -> setStatus(volumeStatus, Level.WARN, MixerNotification.SILENT_OUTPUT)
                !hasDump -> setStatus(volumeStatus, Level.WARN, "Needs setup: app detection")
                changed.isEmpty() -> setStatus(volumeStatus, Level.OFF, "All apps at 100%")
                else -> setStatus(
                    volumeStatus, Level.OK,
                    changed.entries.sortedBy { label(it.key).lowercase() }.joinToString(" · ") {
                        "${label(it.key)} ${MixerNotification.percentText(AppVolumes.dbToPercent(it.value))}"
                    },
                )
            }
            volumeDetail.text = when {
                !hasDump -> "Run the Setup command for app detection first."
                changed.isEmpty() -> "No app is turned up or down right now."
                service == null -> "Helper starting…"
                service?.canReadPlayers == false -> "Can't read which apps are playing: ${AudioDump.lastFailure ?: "unknown"}"
                applied.isEmpty() -> "Waiting for those apps to play."
                else -> "Applied to ${applied.size} active stream(s)."
            }
            // Only what Multi-volume does can be read, not its switch (see MultiVolume).
            multiVolumeBox.visibility = if (hasMultiVolume) View.VISIBLE else View.GONE
            if (hasMultiVolume) {
                val turnedDown = multiVolume?.turnedDown.orEmpty()
                val recently = multiVolume?.lastAgeMs?.let { it <= MULTI_VOLUME_RECENT_MS } == true
                when {
                    turnedDown.isNotEmpty() -> setStatus(
                        multiVolumeStatus, Level.WARN,
                        "Motorola's Multi-volume has turned down " + turnedDown.entries.joinToString(", ") {
                            "${label(nameForUid(it.key))} (${Math.round(it.value * 100)}%)"
                        },
                    )
                    recently -> setStatus(multiVolumeStatus, Level.WARN, "Motorola's Multi-volume is setting app volumes too")
                    else -> setStatus(multiVolumeStatus, Level.OFF, "Keep Motorola's Multi-volume off")
                }
            }
            resetVolumes.visibility = if (changed.isEmpty()) View.GONE else View.VISIBLE
            notificationSwitch.isChecked = config.volumeNotification
            boostSwitch.isChecked = config.allowBoost
            stepValue.text = "${config.volumeStep}%"

            val stored = storedMultiFocus()
            val live = dump?.multiAudioFocusEnabled ?: snap?.multiFocusLive
            // Some builds keep the mode's switch but don't act on it. Motorola's is known; any
            // other shows itself by a media app sitting in the ordinary focus stack while it's on.
            val motorola = Build.MANUFACTURER.equals("motorola", ignoreCase = true)
            val notApplied = live == true && dump?.externalFocusPolicy != true && dump?.mediaGainInFocusStack == true
            when {
                motorola && stored == 1 -> setStatus(multiStatus, Level.WARN, "On, but this phone only uses it with Smart Connect")
                motorola -> setStatus(multiStatus, Level.OFF, "Not available on this phone")
                stored == 1 && live == false -> setStatus(multiStatus, Level.WARN, "Reboot once to turn it on")
                stored != 1 && live == true -> setStatus(multiStatus, Level.WARN, "Reboot once to turn it off")
                stored == 1 && notApplied -> setStatus(multiStatus, Level.WARN, "On, but this phone isn't using it")
                // live is unknown without DUMP, and on Android 17 (AudioService's dump is locked).
                stored == 1 -> setStatus(multiStatus, Level.OK, "On")
                else -> setStatus(multiStatus, Level.OFF, "Off")
            }
            multiNote.text = when {
                motorola -> "Motorola applies this mode only while Smart Connect shows a desktop on another " +
                    "screen. To play apps together on the phone itself, make them pass-through apps " +
                    "under Android Auto below: a pass-through app plays alongside everything else."
                stored == 1 && notApplied -> "The mode is switched on, but apps are still taking audio focus from " +
                    "each other, so this phone's software doesn't apply it. Pass-through apps (under " +
                    "Android Auto below) still play alongside everything else."
                else -> ""
            }
            multiNote.visibility = if (multiNote.text.isEmpty()) View.GONE else View.VISIBLE
            multiTurnOn.lines = if (stored == 1 || motorola) emptyList() else listOf(Adb.MULTI_FOCUS_ON, Adb.REBOOT)
            resumeSwitch.isChecked = config.resumeAfterCall

            val car = snap?.car
            setStatus(
                aaStatus,
                if (car == "Android Auto connected" || car == "car mode") Level.OK else Level.OFF,
                when (car) {
                    null -> "Helper not running"
                    "not watched" -> "Connection not watched (source-switch undo is off)"
                    else -> car.replaceFirstChar { it.uppercase() }
                },
            )
            // Read each app-op back: a command can be lost (see Adb.REBOOT) or never run.
            val pass = config.passThroughPackages.sorted()
            val passPending = pass.filter { AppOpModes.isIgnored(this, it, AppOpModes.TAKE_AUDIO_FOCUS) == false }
            val passStale = staleApps(config.knownPassThrough - pass.toSet(), AppOpModes.TAKE_AUDIO_FOCUS)
            when {
                pass.isEmpty() -> setStatus(passThroughStatus, Level.OFF, "No pass-through apps chosen")
                passPending.isEmpty() -> setStatus(passThroughStatus, Level.OK, "Pass-through: " + names(pass))
                else -> setStatus(passThroughStatus, Level.WARN, "Not set yet for " + names(passPending))
            }
            passThroughOn.lines = passPending.map { Adb.passThrough(it, true) }
            passThroughOff.lines = pass.map { Adb.passThrough(it, false) }
            passThroughStale.lines = passStale.map { Adb.passThrough(it, false) }
            val ext = dump?.externalFocusPolicy ?: snap?.externalFocusPolicy
            aaDetail.text = "Android Auto deciding audio focus right now: " + when {
                ext != null -> if (ext) "yes" else "no"
                !hasDump -> "unknown (needs app detection)"
                else -> "unknown (Android 17 doesn't let apps see this)"
            }
            guardSwitch.isChecked = config.aaGuard
            proxySwitch.isChecked = config.aaProxy
            callSwitch.isChecked = config.pauseOnCall

            val muted = config.mutedPackages.sorted()
            val mutePending = muted.filter { AppOpModes.isIgnored(this, it, AppOpModes.PLAY_AUDIO) == false }
            val muteStaleApps = staleApps(config.knownMuted - muted.toSet(), AppOpModes.PLAY_AUDIO)
            when {
                muted.isEmpty() -> setStatus(muteStatus, Level.OFF, "No apps chosen")
                mutePending.isEmpty() -> setStatus(muteStatus, Level.OK, "Muted: " + names(muted))
                else -> setStatus(muteStatus, Level.WARN, "Not muted yet: " + names(mutePending))
            }
            muteOn.lines = mutePending.map { Adb.mute(it, true) }
            muteOff.lines = muted.map { Adb.mute(it, false) }
            muteStale.lines = muteStaleApps.map { Adb.mute(it, false) }

            reportSwitch.isChecked = config.autoReports
            usageAccess.lines = if (
                packageInstalled(ProblemReport.ANDROID_AUTO) &&
                checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) != PackageManager.PERMISSION_GRANTED
            ) listOf(Adb.grantUsageStats(this)) else emptyList()
            setStatus(
                diagStatus, if (service != null) Level.OK else Level.OFF,
                buildString {
                    append(if (service != null) "Helper running" else "Helper not running")
                    if (snap?.sessionsWatched == true) append(" · ${snap.sessions.size} media session(s)")
                },
            )
            diagText.text = buildString {
                append("helper: ${if (service != null) "running" else "not running"}\n")
                append("audio sessions: ${dump?.let { "readable (${it.source})" } ?: AudioDump.lastFailure ?: "not read yet"}\n")
                append("last scan: ${snap?.scan ?: "none yet"}\n")
                append("media sessions: ${if (snap?.sessionsWatched == true) "watched" else "not watched"}\n")
                append("guard fixes: ${snap?.guardFixes ?: 0}\n")
                append("car focus helper: ${snap?.proxy ?: "off"}\n")
                snap?.sessions?.forEach { append("  $it\n") }
                snap?.volumes?.forEach { append("  $it\n") }
                dump?.players?.filter { it.state == "started" }?.forEach { p ->
                    append("  playing: ${label(nameForUid(p.uid))} ${p.usage} session ${p.sessionId}")
                    if (p.muted.isNotBlank() && p.muted != "none") append(" muted:${p.muted}")
                    append("\n")
                }
            }.trimEnd()
            logText.text = AudioControlService.log.dump().lines().takeLast(LOG_LINES).joinToString("\n")
        } finally {
            rendering = false
        }
    }

    private fun placeSetupCard(atTop: Boolean) {
        val index = column.indexOfChild(setupCard)
        val wanted = if (atTop) FIRST_CARD_INDEX else column.indexOfChild(diagnosticsCard) - 1
        if (index == wanted) return
        column.removeView(setupCard)
        column.addView(setupCard, if (atTop) FIRST_CARD_INDEX else column.indexOfChild(diagnosticsCard))
    }

    // ------------------------------------------------------------------------------ actions

    private fun shortReport(): String = ProblemReport.summary(
        this, config.describe(this), AudioControlService.instance?.describe() ?: "not running",
        AudioControlService.log.dump(), AudioDump.capture(this),
    )

    private fun copyReport() {
        io.execute {
            val report = shortReport()
            main.post { copy(report, "Report copied to the clipboard.") }
        }
    }

    /** The short report plus the raw system dumps, as a file: too big for the clipboard. */
    private fun saveFullReport() {
        Toast.makeText(this, "Saving the report…", Toast.LENGTH_SHORT).show()
        io.execute {
            val name = ProblemReport.saveToDownloads(this, ProblemReport.full(this, "saved from the app", shortReport()))
            main.post {
                val message = if (name != null) "Saved to Downloads as $name" else "Couldn't save the report."
                Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun chooseStep() {
        val steps = Config.VOLUME_STEPS
        AlertDialog.Builder(this)
            .setTitle("Each - / + tap changes volume by")
            .setSingleChoiceItems(steps.map { "$it%" }.toTypedArray(), steps.indexOf(config.volumeStep)) { dialog, which ->
                config.volumeStep = steps[which]
                render()
                dialog.dismiss()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }

    private fun pickApps(title: String, current: Set<String>, onDone: (Set<String>) -> Unit) =
        AppPicker.show(this, io, title, current, onDone)

    /** Android 13+: the system's own "Add tile?" prompt, instead of editing Quick Settings by hand. */
    private fun requestTile() {
        if (Build.VERSION.SDK_INT < 33) return
        getSystemService(StatusBarManager::class.java).requestAddTileService(
            ComponentName(this, MixerTileService::class.java),
            getString(R.string.mixer_title),
            Icon.createWithResource(this, R.drawable.ic_mixer),
            mainExecutor,
        ) { result ->
            val message = when (result) {
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ADDED -> "Tile added to Quick Settings."
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_ALREADY_ADDED -> "The tile is already in Quick Settings."
                StatusBarManager.TILE_ADD_REQUEST_RESULT_TILE_NOT_ADDED -> "Tile not added."
                else -> "Couldn't ask here. Edit Quick Settings and drag in App volume."
            }
            Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copy(textToCopy: String, message: String = "Copied. Paste into a terminal with adb.") {
        getSystemService(ClipboardManager::class.java)
            .setPrimaryClip(ClipData.newPlainText("Multi-App Audio", textToCopy))
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------------------ helpers

    private fun storedMultiFocus(): Int = runCatching {
        Settings.System.getInt(contentResolver, AudioControlService.MULTI_FOCUS_SETTING, 0)
    }.getOrDefault(-1)

    private fun packageInstalled(pkg: String) = runCatching { packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    private fun names(pkgs: Collection<String>) = pkgs.map(::label).sorted().joinToString(", ")

    /**
     * Of the apps that were once chosen for [op] and no longer are, the ones Android still has set
     * to ignore. The rest have been undone (or uninstalled) and are dropped from the record.
     */
    private fun staleApps(unchosen: Set<String>, op: String): List<String> {
        if (unchosen.isEmpty()) return emptyList()
        // Anything not back at Android's default is still in effect, including MODE_DEFAULT left by
        // the old "… default" undo command, which audio treats as not allowed.
        val (stillSet, undone) = unchosen.partition { AppOpModes.isRestored(this, it, op) == false }
        if (undone.isNotEmpty()) {
            if (op == AppOpModes.TAKE_AUDIO_FOCUS) config.knownPassThrough -= undone.toSet()
            else config.knownMuted -= undone.toSet()
        }
        return stillSet.sorted()
    }

    private fun nameForUid(uid: Int): String = packageManager.getPackagesForUid(uid)?.firstOrNull() ?: "uid $uid"

    private fun label(pkg: String): String = runCatching {
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    }.getOrDefault(pkg)

    private fun yes(b: Boolean) = if (b) "granted" else "not granted"

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()

    private fun wrap() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    /** Window and surfaces: frosted glass over the blurred background, or solid colours. */
    private fun applySurfaces() {
        window.setBackgroundDrawable(
            ColorDrawable(if (frosted) Palette.alpha(palette.surface, if (palette.dark) PAGE_ALPHA_DARK else PAGE_ALPHA_LIGHT) else palette.surface)
        )
        Expressive.Blur.background(window, if (frosted) dp(BLUR_DP) else 0)
        for ((shape, color, alpha) in surfaces) shape.setColor(if (frosted) Palette.alpha(color, alpha) else color)
    }

    /** A rounded surface that turns translucent ([frostedAlpha]) over the blur. */
    private fun surfaceShape(color: Int, radiusDp: Int, frostedAlpha: Float): GradientDrawable =
        Expressive.shape(if (frosted) Palette.alpha(color, frostedAlpha) else color, dp(radiusDp).toFloat())
            .also { surfaces += Triple(it, color, frostedAlpha) }

    private fun text(s: String, size: Float, bold: Boolean = false, secondary: Boolean = false, mono: Boolean = false) =
        TextView(this).apply {
            text = s
            setTextSize(TypedValue.COMPLEX_UNIT_SP, size)
            typeface = when {
                mono -> Typeface.MONOSPACE
                bold -> Typeface.create(Typeface.DEFAULT, 600, false)
                else -> Typeface.DEFAULT
            }
            // A bare TextView defaults to the secondary color; be explicit either way.
            setTextColor(if (secondary) secondaryText else primaryText)
            setPadding(0, dp(4), 0, dp(4))
        }

    private fun summary(s: String) = TextView(this).apply {
        text = s
        style(Expressive.Type.BODY, palette.onSurfaceVariant)
        setPadding(0, dp(4), 0, dp(4))
    }

    private fun detail(s: String) = TextView(this).apply {
        text = s
        style(Expressive.Type.BODY_SMALL, palette.onSurfaceVariant)
        setPadding(0, dp(6), 0, dp(2))
    }

    /** A status pill: a dot and a short message on a tinted container. */
    private fun statusLine() = TextView(this).apply {
        style(Expressive.Type.LABEL, palette.onSurface)
        gravity = Gravity.CENTER_VERTICAL
        compoundDrawablePadding = dp(8)
        setPadding(dp(12), dp(7), dp(14), dp(7))
        layoutParams = wrap().apply {
            topMargin = dp(6)
            bottomMargin = dp(6)
        }
    }

    private fun setStatus(view: TextView, level: Level, message: String) {
        view.text = message
        val (container, content) = when (level) {
            Level.OK -> palette.okContainer to palette.onOkContainer
            Level.WARN -> palette.warnContainer to palette.onWarnContainer
            Level.OFF -> palette.surfaceContainerHighest to palette.onSurfaceVariant
        }
        view.background = Expressive.shape(container, dp(16).toFloat())
        view.setTextColor(content)
        view.setCompoundDrawablesRelativeWithIntrinsicBounds(dot(content), null, null, null)
    }

    private fun dot(color: Int) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        setColor(color)
        setSize(dp(8), dp(8))
    }

    /** Gives [view] the expressive press: its corners tighten while held. */
    private fun morphOnPress(view: View, shape: GradientDrawable, restDp: Int, pressedDp: Int) {
        val morph = Expressive.PressMorph(shape, dp(restDp).toFloat(), dp(pressedDp).toFloat())
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> morph.press()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> morph.release()
            }
            false
        }
    }

    private fun pillButton(label: String, container: Int, content: Int, height: Int, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            stateListAnimator = null
            style(Expressive.Type.LABEL, content)
            minHeight = dp(height)
            minimumHeight = dp(height)
            minWidth = 0
            minimumWidth = 0
            setPadding(dp(22), 0, dp(22), 0)
            val shape = Expressive.shape(container, dp(height / 2).toFloat())
            background = Expressive.ripple(shape, Palette.alpha(content, 0.14f))
            morphOnPress(this, shape, height / 2, height / 4)
            setOnClickListener { onClick() }
        }

    /** The one filled button per card, for its main action. */
    private fun button(label: String, onClick: () -> Unit) =
        pillButton(label, palette.primary, palette.onPrimary, 48, onClick).apply {
            layoutParams = wrap().apply {
                topMargin = dp(10)
                bottomMargin = dp(4)
            }
        }

    /** Secondary action, tonal. */
    private fun tonalButton(label: String, onClick: () -> Unit) =
        pillButton(label, palette.secondaryContainer, palette.onSecondaryContainer, 40, onClick)

    /** Text-style button; pulled left so its label lines up with the text above. */
    private fun flatButton(label: String, onClick: () -> Unit) =
        Button(this).apply {
            text = label
            isAllCaps = false
            stateListAnimator = null
            style(Expressive.Type.LABEL, palette.primary)
            minHeight = dp(44)
            minimumHeight = dp(44)
            setPadding(dp(12), 0, dp(12), 0)
            background = Expressive.ripple(null, Palette.alpha(palette.primary, 0.12f), Expressive.shape(Color.WHITE, dp(22).toFloat()))
            setOnClickListener { onClick() }
            layoutParams = wrap().apply { marginStart = -dp(12) }
        }

    /**
     * M3 Expressive connected button group: one choice of [options]; the chosen one is filled and
     * fully round, the others squarer where they meet.
     */
    private fun connectedGroup(options: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout {
        val group = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(6) }
        }
        val buttons = ArrayList<Button>()
        val shapes = ArrayList<GradientDrawable>()
        fun paint(chosen: Int) {
            val outer = dp(24).toFloat()
            val inner = dp(8).toFloat()
            buttons.forEachIndexed { i, b ->
                val on = i == chosen
                val start = if (i == 0 || on) outer else inner
                val end = if (i == buttons.size - 1 || on) outer else inner
                val rtl = group.layoutDirection == View.LAYOUT_DIRECTION_RTL
                val (l, r) = if (rtl) end to start else start to end
                shapes[i].cornerRadii = Expressive.corners(l, r, r, l)
                shapes[i].setColor(if (on) palette.primary else palette.surfaceContainerHighest)
                b.setTextColor(if (on) palette.onPrimary else palette.onSurface)
                b.isSelected = on
                b.stateDescription = if (on) "Selected" else "Not selected"
            }
        }
        options.forEachIndexed { i, label ->
            val shape = GradientDrawable()
            val b = Button(this).apply {
                text = label
                isAllCaps = false
                stateListAnimator = null
                style(Expressive.Type.LABEL, palette.onSurface)
                minHeight = dp(48)
                minimumHeight = dp(48)
                background = Expressive.ripple(shape, Palette.alpha(palette.onSurface, 0.12f))
                setOnClickListener {
                    performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK)
                    paint(i)
                    onSelect(i)
                }
            }
            buttons += b
            shapes += shape
            group.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (i > 0) marginStart = dp(2) })
        }
        paint(selected)
        return group
    }

    private fun switch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        style(Expressive.Type.BODY_LARGE, palette.onSurface)
        isChecked = checked
        minHeight = dp(52)
        switchPadding = dp(16)
        setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { _, on -> if (!rendering) onChange(on) }
    }

    /** A "Read more" toggle with [content] folded underneath it. */
    private fun LinearLayout.readMore(label: String = "Read more", content: LinearLayout.() -> Unit) {
        val details = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            content()
        }
        val toggle = TextView(this@MainActivity).apply {
            style(Expressive.Type.LABEL, accent)
            setPadding(dp(12), dp(10), dp(12), dp(10))
            background = Expressive.ripple(null, Palette.alpha(accent, 0.12f), Expressive.shape(Color.WHITE, dp(20).toFloat()))
        }
        fun show(open: Boolean) {
            details.visibility = if (open) View.VISIBLE else View.GONE
            toggle.text = if (open) "Show less  ▴" else "$label  ▾"
            toggle.stateDescription = if (open) "Expanded" else "Collapsed"
        }
        toggle.setOnClickListener { show(details.visibility != View.VISIBLE) }
        show(false)
        addView(toggle, wrap().apply { marginStart = -dp(12) })
        addView(details)
    }

    private fun card(title: String, content: LinearLayout.() -> Unit): View = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(20), dp(18), dp(20), dp(12))
        background = surfaceShape(palette.surfaceContainerLow, CARD_RADIUS_DP, FROSTED_CARD_ALPHA)
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = dp(12) }
        addView(TextView(this@MainActivity).apply {
            text = title
            style(Expressive.Type.TITLE_LARGE, palette.onSurface)
            setPadding(0, 0, 0, dp(4))
        })
        content()
    }

    companion object {
        private const val BLUR_DP = 36
        private const val PAGE_ALPHA_LIGHT = 0.55f
        private const val PAGE_ALPHA_DARK = 0.62f
        private const val FROSTED_CARD_ALPHA = 0.82f
        private const val FROSTED_INNER_ALPHA = 0.9f
        private const val CARD_RADIUS_DP = 28
        private const val POLL_MS = 2_500L
        private const val LOG_LINES = 80

        /** Multi-volume counts as in use if it set a level this recently. */
        private const val MULTI_VOLUME_RECENT_MS = 30 * 60_000L
        /** After the title and the one-line intro. */
        private const val FIRST_CARD_INDEX = 2
    }
}
