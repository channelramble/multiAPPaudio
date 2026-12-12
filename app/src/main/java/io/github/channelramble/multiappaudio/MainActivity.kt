package io.github.channelramble.multiappaudio

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.ActivityManager
import android.app.AlertDialog
import android.app.Dialog
import android.app.StatusBarManager
import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Context
import android.content.DialogInterface
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.Icon
import android.graphics.drawable.InsetDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.provider.Settings
import android.text.format.Formatter
import android.util.TypedValue
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.CollectionInfo
import android.view.accessibility.AccessibilityNodeInfo.CollectionItemInfo
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import io.github.channelramble.multiappaudio.MainStatus.Level
import io.github.channelramble.multiappaudio.MainStatus.Notifications
import io.github.channelramble.multiappaudio.MainStatus.Status
import io.github.channelramble.multiappaudio.core.ActiveApps
import io.github.channelramble.multiappaudio.core.AppOpModes
import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.BalanceLevels
import io.github.channelramble.multiappaudio.core.MultiVolume
import io.github.channelramble.multiappaudio.core.ProblemReport
import io.github.channelramble.multiappaudio.ui.Expressive
import io.github.channelramble.multiappaudio.ui.Expressive.style
import io.github.channelramble.multiappaudio.ui.ExpressiveSlider
import io.github.channelramble.multiappaudio.ui.Haptics
import io.github.channelramble.multiappaudio.ui.Palette
import java.io.File
import java.lang.ref.WeakReference
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * ADB-only front end: one card per feature with a status line, its controls, and the details
 * folded under "Read more". Anything that needs shell privileges is shown as a one-time ADB
 * command; per-app volume and the Android Auto / call helpers run in [AudioControlService].
 *
 * Folding, unfolding and rotating don't recreate it (the manifest takes those changes and the
 * page reflows by itself). Dark mode, font size and the like still do, so it keeps what was open
 * across that, and background work reports to whichever instance is on screen once it's done.
 */
class MainActivity : Activity() {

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
                // Copy is drawn 4dp inside its touch target, so it still sits 8dp from the corner.
                setPadding(dp(14), dp(10), dp(8), dp(4))
                addView(body)
                addView(tonalButton("Copy") { copy(body.text.toString()) }, wrap().apply { gravity = Gravity.END })
            })
            visibility = View.GONE
        }

        var lines: List<String> = emptyList()
            set(value) {
                field = value
                body.update(value.joinToString("\n"))
                view.visibility = if (value.isEmpty()) View.GONE else View.VISIBLE
            }

        fun with(lines: List<String>) = apply { this.lines = lines }
    }

    /** A "Read more" section: its toggle and what it folds away. */
    private class Fold(private val details: View, private val toggle: TextView, private val label: String) {
        var open = false
            set(value) {
                field = value
                details.visibility = if (value) View.VISIBLE else View.GONE
                toggle.text = if (value) "Show less  ▴" else "$label  ▾"
                toggle.stateDescription = if (value) "Expanded" else "Collapsed"
            }
    }

    /** The two app pickers. */
    private enum class Pick(val title: String) {
        PASS_THROUGH("Pass-through apps"),
        MUTE("Mute apps"),

        /** Ticked: the apps that go back to 100% when they close. What is saved is the rest. */
        RESET("Reset when closed"),

        /** Ticked: the background apps, which Music balance holds under the rest. */
        BALANCE("Background apps"),
    }

    /** What the screen reads for itself, off the main thread (see [refreshReadings]). */
    private class Readings(val capture: AudioDump.Capture, val multiVolume: MultiVolume.Seen?, val savedReports: Int)

    private val config by lazy { Config.of(this) }
    private val main = Handler(Looper.getMainLooper())
    private var dump: AudioDump? = null

    /**
     * Why the screen's own last read couldn't see the players, or null. Its own: what the helper's
     * scans hit is AudioDump.lastFailure.
     */
    private var dumpProblem: String? = null

    /** When [refreshReadings] last asked (elapsedRealtime). */
    private var readAt = 0L

    /** Motorola's own per-app volume: whether this phone has it, and what it was last seen doing. */
    private val hasMultiVolume by lazy { MultiVolume.isInstalled(packageManager) }
    private var multiVolume: MultiVolume.Seen? = null

    /** Automatic problem reports on the phone (see SavedReports). */
    private var savedReports = 0
    private var rendering = false

    /** Dialogs this screen opened; closed with it, since one left open leaks the window. */
    private val dialogs = ArrayList<Dialog>()

    /** The app picker on screen and its ticks so far, kept across a recreation. */
    private var picking: Pick? = null
    private var ticks: Set<String> = emptySet()

    private val palette by lazy { Palette(this) }
    private val accent get() = palette.primary
    private val primaryText get() = palette.onSurface
    private val secondaryText get() = palette.onSurfaceVariant

    /** Translucent over the blurred background where the phone blurs windows, solid where not. */
    private var frosted = false
    private val surfaces = ArrayList<Triple<GradientDrawable, Int, Float>>()
    private lateinit var blur: Expressive.Blur

    private lateinit var scroll: ScrollView
    private lateinit var column: LinearLayout
    private lateinit var setupCard: View
    private lateinit var diagnosticsCard: View
    private val folds = ArrayList<Fold>()

    private lateinit var setupStatus: TextView
    private lateinit var setupMissing: CommandBlock
    private lateinit var notificationsBox: LinearLayout
    private lateinit var notificationsNote: TextView
    private lateinit var startBox: LinearLayout
    private lateinit var startNote: TextView
    private lateinit var startCommands: CommandBlock
    private lateinit var setupDetail: TextView
    private lateinit var volumeStatus: TextView
    private lateinit var multiVolumeBox: LinearLayout
    private lateinit var multiVolumeStatus: TextView
    private lateinit var resetVolumes: View
    private lateinit var volumeDetail: TextView
    private lateinit var notificationSwitch: Switch
    private lateinit var boostSwitch: Switch
    private lateinit var resetOnCloseSwitch: Switch
    private lateinit var balanceStatus: TextView
    private lateinit var balanceSwitch: Switch
    private lateinit var balanceBox: View
    private lateinit var balanceAllow: View

    /** How loud the music stays: Normal, Low or Lowest, or the slider while its switch is on. */
    private lateinit var balanceChoice: Choice
    private lateinit var balanceSliderSwitch: Switch
    private lateinit var balanceSliderBox: View
    private lateinit var balanceSlider: ExpressiveSlider
    private lateinit var balanceAim: TextView

    /**
     * The app to make a background app once Android has let the app measure sound ("" for
     * none: the switch alone was turned on); null while nothing has been asked.
     */
    private var balanceWaiting: String? = null

    /** Whether the explanation that comes before Android's permission prompt is showing. */
    private var balanceExplaining = false

    /** When Android was last asked for the permission to measure sound (elapsedRealtime): an answer that comes at once was its own. */
    private var measureAskedAt = 0L
    private lateinit var resetOnCloseBox: View
    private lateinit var resetOnCloseStatus: TextView
    private lateinit var stepValue: TextView
    private lateinit var multiStatus: TextView
    private lateinit var multiNote: TextView
    private lateinit var multiSummary: TextView
    private lateinit var multiPassStatus: TextView
    private lateinit var multiPassButton: View
    private lateinit var multiPassOn: CommandBlock
    private lateinit var multiMore: View
    private lateinit var multiTurnOn: CommandBlock
    private lateinit var resumeSwitch: Switch
    private lateinit var aaStatus: TextView
    private lateinit var aaHelperStatus: TextView
    private lateinit var passThroughStatus: TextView
    private lateinit var passThroughOn: CommandBlock
    private lateinit var passThroughOff: CommandBlock
    private lateinit var passThroughStale: CommandBlock
    private lateinit var aaDetail: TextView
    private lateinit var guardSwitch: Switch
    private lateinit var proxySwitch: Switch
    private lateinit var callSwitch: Switch
    private lateinit var carExitSwitch: Switch
    private lateinit var needsAccessNote: TextView
    private lateinit var muteStatus: TextView
    private lateinit var muteOn: CommandBlock
    private lateinit var muteOff: CommandBlock
    private lateinit var muteStale: CommandBlock
    private lateinit var diagStatus: TextView
    private lateinit var reportSwitch: Switch
    private lateinit var reportsButton: Button
    private lateinit var usageAccess: CommandBlock
    private lateinit var diagText: TextView
    private lateinit var logText: TextView

    private val poll = object : Runnable {
        override fun run() {
            refreshReadings()
            render()
            main.postDelayed(this, POLL_MS)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        shown = WeakReference(this)
        // Decide before the first frame, so the page doesn't flash clear or solid.
        frosted = Build.VERSION.SDK_INT >= 31 && windowManager.isCrossWindowBlurEnabled
        setContentView(buildUi())
        applySurfaces()
        blur = Expressive.Blur(this) { enabled ->
            frosted = enabled
            applySurfaces()
        }
        if (savedInstanceState != null) {
            restore(savedInstanceState)
        } else if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            // When the screen opens, not again each time it's recreated. After two "Don't allow"s
            // Android stops asking; Setup then shows the command and the way to Settings.
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 1)
        }
    }

    /** The panel's balance button sent the user here (Config.balanceRequest): it can't ask for the permission itself. */
    private fun balanceAsked() {
        val pkg = config.takeBalanceRequest(System.currentTimeMillis()) ?: return
        if (Config.canMeasure(this)) {
            config.setBalanced(pkg, true)
            AudioControlService.volumesChanged(this)
        } else {
            askToMeasure(pkg)
        }
    }

    /**
     * Music balance needs Android's leave to measure how loud apps play. Says first what the
     * prompt that follows is for: it asks about recording audio, and nothing is recorded.
     */
    private fun askToMeasure(pkg: String) {
        balanceWaiting = pkg
        balanceExplaining = true
        show(
            AlertDialog.Builder(this)
                .setTitle("Let Multi-App Audio measure sound?")
                .setMessage(
                    "To balance music, the app has to measure how loud each app plays. Android only " +
                        "allows that with the \"Record audio\" permission, the one a recording app asks " +
                        "for, so that is what the next prompt says. Choose \"While using the app\" there: " +
                        "what is allowed \"Only this time\" is taken away again a while after you leave.\n\n" +
                        "Multi-App Audio doesn't use the microphone, and it keeps no sound: it only reads " +
                        "how loud apps play, on this phone."
                )
                .setPositiveButton("Continue") { _, _ ->
                    balanceExplaining = false
                    measureAskedAt = SystemClock.elapsedRealtime()
                    requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), REQUEST_MEASURE)
                }
                .setNegativeButton("Not now") { _, _ -> measureRefused() }
                .setOnCancelListener { measureRefused() }
        )
    }

    /**
     * The permission to measure sound wasn't given. Music balance is off then, plainly: left
     * switched on without it, the card would ask for the permission with no way to say no.
     */
    private fun measureRefused() {
        balanceWaiting = null
        balanceExplaining = false
        if (config.musicBalance && !Config.canMeasure(this)) {
            config.musicBalance = false
            AudioControlService.refresh(this)
            AudioControlService.volumesChanged(this)
        }
        render()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != REQUEST_MEASURE) return
        val pkg = balanceWaiting
        balanceWaiting = null
        if (Config.canMeasure(this)) {
            // For one app (the panel's button sent the user here), it alone becomes a
            // background app if the balance was off: not the ones chosen before it was.
            if (!pkg.isNullOrEmpty()) config.setBalanced(pkg, true) else config.musicBalance = true
            AudioControlService.refresh(this)
            AudioControlService.volumesChanged(this)
            render()
            return
        }
        // Android answers at once, without showing anything, once it was told "Don't allow"
        // twice: from then on only its settings can give the permission. It says so too, by
        // no longer wanting a reason given (which also covers a slow phone's late answer).
        val unasked = SystemClock.elapsedRealtime() - measureAskedAt < UNASKED_MS ||
            !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)
        measureRefused()
        if (unasked) {
            show(
                AlertDialog.Builder(this)
                    .setTitle("Android won't ask again")
                    .setMessage(
                        "The permission was turned down, and Android won't ask for it again. To use Music " +
                            "balance, allow it in the app's settings: Permissions, Microphone, " +
                            "\"Allow only while using the app\". Nothing is recorded: the app only reads " +
                            "how loud apps play."
                    )
                    .setPositiveButton("Open settings") { _, _ -> openAppInfo() }
                    .setNegativeButton("Not now", null)
            )
        } else {
            Toast.makeText(this, "Music balance stays off without it.", Toast.LENGTH_LONG).show()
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
        balanceAsked()
        AudioControlService.refresh(this)
        refreshReadings(force = true)
        render()
        // render() asked the helper for a fresh snapshot; show it as soon as it's ready.
        main.postDelayed(poll, FIRST_POLL_MS)
    }

    override fun onPause() {
        super.onPause()
        main.removeCallbacks(poll)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        // The views have no ids, so nothing of this is kept by Android itself.
        outState.putBooleanArray(KEY_FOLDS, BooleanArray(folds.size) { folds[it].open })
        outState.putInt(KEY_SCROLL, scroll.scrollY)
        picking?.let {
            outState.putString(KEY_PICKER, it.name)
            outState.putStringArrayList(KEY_TICKS, ArrayList(ticks))
        }
        balanceWaiting?.let { outState.putString(KEY_BALANCE_WAITING, it) }
        outState.putBoolean(KEY_BALANCE_EXPLAINING, balanceExplaining)
        outState.putLong(KEY_MEASURE_ASKED_AT, measureAskedAt)
    }

    override fun onDestroy() {
        for (dialog in dialogs) if (dialog.isShowing) dialog.dismiss()
        dialogs.clear()
        main.removeCallbacksAndMessages(null)
        if (shown.get() === this) shown.clear()
        super.onDestroy()
    }

    /** Puts back what the last instance had open: the Read more sections, the scroll, a picker. */
    private fun restore(state: Bundle) {
        balanceWaiting = state.getString(KEY_BALANCE_WAITING)
        measureAskedAt = state.getLong(KEY_MEASURE_ASKED_AT)
        // The explanation was up when the screen was made anew (turned, folded): up again.
        if (state.getBoolean(KEY_BALANCE_EXPLAINING) && !Config.canMeasure(this)) main.post { askToMeasure(balanceWaiting.orEmpty()) }
        state.getBooleanArray(KEY_FOLDS)?.forEachIndexed { i, open -> folds.getOrNull(i)?.open = open }
        val y = state.getInt(KEY_SCROLL)
        if (y > 0) {
            // Once laid out, with the text the first render() fills in.
            scroll.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
                override fun onPreDraw(): Boolean {
                    scroll.viewTreeObserver.removeOnPreDrawListener(this)
                    scroll.scrollTo(0, y)
                    return true
                }
            })
        }
        val pick = Pick.entries.firstOrNull { it.name == state.getString(KEY_PICKER) }
        if (pick != null) pickApps(pick, state.getStringArrayList(KEY_TICKS)?.toSet())
    }

    // ------------------------------------------------------------------------------ layout

    private fun buildUi(): View {
        column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(16), dp(8), dp(16), dp(24))
        }
        scroll = ScrollView(this).apply {
            clipToPadding = false
            addView(column)
        }
        // The page scrolls under the navigation bar but not under the status bar, where its text
        // ran through the clock and the icons: the frame's top padding clips it there.
        val page = FrameLayout(this).apply {
            addView(scroll)
            setOnApplyWindowInsetsListener { v, insets ->
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                v.setPadding(0, bars.top, 0, 0)
                scroll.setPadding(bars.left, 0, bars.right, bars.bottom)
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
            notificationsBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                notificationsNote = summary("").also { addView(it) }
                addView(flatButton("Open notification settings") { NotificationSettings.open(this@MainActivity) })
            }
            addView(notificationsBox)
            // Opening the app starts the helper, which hides a start that failed in the
            // background; this says so until the helper can start by itself again.
            startBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                startNote = summary("").also { addView(it) }
                addView(
                    summary(
                        "To let the helper start by itself, set this app's battery use to Unrestricted: App " +
                            "info > App battery usage (or Battery). On Samsung phones, also add the app to Never " +
                            "sleeping apps: Settings > Battery > Background usage limits."
                    )
                )
                startCommands = CommandBlock("Or run once from a computer; it lasts across restarts:").also { addView(it.view) }
                addView(flatButton("Open app info") { openAppInfo() })
            }
            addView(startBox)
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
            // Shown while any app has a level: also the way out for one that isn't running,
            // which the panel doesn't list.
            resetVolumes = tonalButton("Reset all to 100%") { confirmReset() }.also {
                addView(it, wrap().apply {
                    topMargin = dp(6)
                    bottomMargin = dp(8)
                })
            }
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
                // Setup's notification warning depends on it (see MainStatus.notifications).
                render()
            }
            addView(notificationSwitch)
            boostSwitch = switch("Allow boost above 100%", config.allowBoost) { on ->
                config.allowBoost = on
                AudioControlService.volumesChanged(this@MainActivity)
                render()
            }
            addView(boostSwitch)
            resetOnCloseSwitch = switch("Reset an app to 100% when it closes", config.resetOnClose) { on ->
                config.resetOnClose = on
                // The helper looks right away: an app that isn't running goes back at once.
                AudioControlService.volumesChanged(this@MainActivity)
                render()
            }
            addView(resetOnCloseSwitch)
            resetOnCloseBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                resetOnCloseStatus = summary("").also { addView(it) }
                addView(
                    summary(
                        "Closed means ended: swiped away, stopped, or cleared from memory by Android " +
                            "after a while in the background. An app that is paused but still running " +
                            "keeps its level."
                    )
                )
                addView(flatButton("Choose apps") { pickApps(Pick.RESET) })
            }
            addView(resetOnCloseBox)
            stepValue = TextView(this@MainActivity).apply { style(Expressive.Type.LABEL, accent) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = dp(TOUCH_DP)
                setPadding(0, dp(14), dp(4), dp(14))
                background = Expressive.ripple(null, Palette.alpha(palette.onSurface, 0.10f), Expressive.shape(Color.WHITE, dp(12).toFloat()))
                setOnClickListener {
                    Haptics.play(it, Haptics.Feel.TAP)
                    chooseStep()
                }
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
                            "are listed; an app's level is kept and applies again whenever it plays, " +
                            "unless you have it reset when the app closes. \"Reset all to 100%\" above " +
                            "also reaches apps that aren't running."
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
                        "Boost lets levels go up to 200%, with a limiter against clipping. With boost " +
                            "off, boosted apps play at 100% and get their boost back when you turn it on."
                    )
                )
                addView(
                    detail(
                        "Keep the App volume notification on: the App volume notification lists what's " +
                            "playing with - / + for each app, and keeps the helper running. Off: the helper " +
                            "runs only while app levels, the Android Auto or the call helpers need it, with a " +
                            "plain \"Helper running for …\" notification instead (its channel is \"Background " +
                            "helper\"), which still warns when the phone's media volume is 0."
                    )
                )
            }
        })

        column.addView(card("Music balance") {
            balanceStatus = statusLine().also { addView(it) }
            addView(
                summary(
                    "Keeps music in the background: while something else plays, an app you choose is " +
                        "turned down to sit under it, and kept there from song to song. When it plays " +
                        "alone again, it comes back up."
                )
            )
            balanceSwitch = switch("Music balance", config.musicBalance) { on -> balanceSwitched(on) }
            addView(balanceSwitch)
            balanceAllow = flatButton("Allow measuring sound") { askToMeasure("") }.also { addView(it) }
            balanceBox = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                addView(flatButton("Choose background apps") { pickApps(Pick.BALANCE) })
                addView(text("How loud the music stays", 15f).apply { setPadding(0, dp(14), 0, dp(6)) })
                // From the quietest on the left to Normal on the right, as they stand on the
                // slider underneath: further right is louder, as on any volume control.
                balanceChoice = choice(BalanceLevels.NAMES.reversed(), shownLevel(config.balanceLevel)) { chosen ->
                    config.balanceLevel = shownLevel(chosen)
                    balanceAimChanged()
                }
                addView(balanceChoice.view)
                balanceSliderSwitch = switch("Fine-tune with a slider", config.balanceCustom) { on -> balanceSliderSwitched(on) }
                addView(balanceSliderSwitch)
                balanceSliderBox = LinearLayout(this@MainActivity).apply {
                    orientation = LinearLayout.VERTICAL
                    visibility = View.GONE
                    balanceSlider = ExpressiveSlider(this@MainActivity, palette).apply {
                        max = BalanceLevels.SLIDER_MAX
                        marks = BalanceLevels.MARKS
                        contentDescription = "How loud the music stays"
                        // TalkBack reads where it stands the way the line under it does.
                        describe = { BalanceLevels.describe(BalanceLevels.downOf(it)) }
                        setValue(BalanceLevels.sliderOf(config.balanceCustomDb))
                        listener = object : ExpressiveSlider.Listener {
                            override fun onValueChanged(value: Int, fromUser: Boolean) {
                                if (!fromUser) return
                                config.balanceCustomDb = BalanceLevels.downOf(value)
                                balanceAimChanged()
                            }
                        }
                    }
                    addView(balanceSlider, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(TOUCH_DP)))
                    addView(scale(balanceSlider, BalanceLevels.MARKS, BalanceLevels.NAMES))
                    balanceAim = text("", 14f, secondary = true).apply { setPadding(0, dp(6), 0, dp(8)) }
                    addView(balanceAim)
                }
                addView(balanceSliderBox)
            }
            addView(balanceBox)
            readMore {
                addView(
                    detail(
                        "Choose the app that should stay in the background (your music app) here, or with " +
                            "the balance button beside its speaker in the App volume panel. Nothing else to " +
                            "set: alone, the app plays at its own level as always. When a video or a podcast " +
                            "starts in another app, the music dips under it within a second. Each song is " +
                            "held by its loud parts, all the way through: a louder song is taken down, and " +
                            "a quiet intro or break isn't turned up. Every other app keeps its level; its " +
                            "sound is only measured."
                    )
                )
                addView(
                    detail(
                        "Want the music louder or quieter under the video? Move its slider while both " +
                            "play: where you put it is how far under it stays from then on. With the video " +
                            "paused, turning it up plays it that loud until the video plays on, and all the " +
                            "way up gives you the music back. The slider shows where the music is right " +
                            "now, and its level button puts everything back to normal. The music is never " +
                            "played louder than its own level, so leave that at 100% to give the balance room."
                    )
                )
                addView(
                    detail(
                        "How loud the music stays is yours to choose. Normal is the balance as it comes; " +
                            "Low keeps the music a little further under what else plays, Lowest a good way " +
                            "further, and the slider is for anything between and around them (its marks " +
                            "show where the three stand). None of them is a fixed volume: the music is " +
                            "still measured and held song by song, only with a lower aim."
                    )
                )
                addView(
                    detail(
                        "Half a minute after the other app has gone quiet, the music comes back up, " +
                            "gently; ten seconds after it, if that app has closed. With media control, a " +
                            "song it has heard under something before is right from its first second. One " +
                            "it hasn't can't be known before it plays: the first moment of a much louder one " +
                            "is still loud, and a much quieter one takes a few minutes to come up, that " +
                            "once. Which songs those were is not kept, only a code for each."
                    )
                )
                addView(
                    detail(
                        "To measure how loud apps play, Android requires the \"Record audio\" permission. " +
                            "Multi-App Audio doesn't use the microphone and keeps no sound. Games and a few " +
                            "apps with special audio can't be measured; the music then plays as if they " +
                            "weren't there."
                    )
                )
            }
        })

        column.addView(card("Multi-app audio") {
            multiStatus = statusLine().also { addView(it) }
            multiSummary = summary("").also { addView(it) }
            // Where Android's own mode can't be used, pass-through apps do the job, right here.
            multiPassStatus = statusLine().also { addView(it) }
            multiPassButton = flatButton("Choose apps") { pickApps(Pick.PASS_THROUGH) }.also { addView(it) }
            multiPassOn = CommandBlock("Run once from a computer, or untick the app in Choose apps:").also { addView(it.view) }
            multiNote = summary("").also { addView(it) }
            multiTurnOn = CommandBlock("Turn on, then reboot once:").also { addView(it.view) }
            resumeSwitch = switch("Resume media after calls", config.resumeAfterCall) { on ->
                config.resumeAfterCall = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(resumeSwitch)
            multiMore = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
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
                    // The override is sticky, and the flag is meant for desktops.
                    addView(
                        CommandBlock("If audio focus behaves worse with it, undo it, then reboot once:")
                            .with(listOf(Adb.FIX_FLAG_OFF, Adb.REBOOT)).view
                    )
                }
            }
            addView(multiMore)
        })

        column.addView(card("Android Auto") {
            aaStatus = statusLine().also { addView(it) }
            aaHelperStatus = statusLine().apply { visibility = View.GONE }.also { addView(it) }
            addView(
                summary(
                    "Pass-through apps keep playing in the car alongside other audio, and Android Auto " +
                        "can't swap them out."
                )
            )
            passThroughStatus = statusLine().also { addView(it) }
            addView(flatButton("Choose apps") { pickApps(Pick.PASS_THROUGH) })
            passThroughOn = CommandBlock("Run once from a computer, or untick the app in Choose apps:").also { addView(it.view) }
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
            carExitSwitch = switch("Pause pass-through apps when Android Auto disconnects", config.pauseOnCarExit) { on ->
                config.pauseOnCarExit = on
                AudioControlService.refresh(this@MainActivity)
            }
            addView(carExitSwitch)
            // The switches above that pause and play apps do nothing without media control.
            needsAccessNote = detail(
                "Undo automatic source switches and the two pause switches need media control: see Setup."
            ).apply { visibility = View.GONE }.also { addView(it) }
            readMore {
                aaDetail = detail("").also { addView(it) }
                addView(
                    detail(
                        "While projecting, Android Auto works one of two ways, depending on the phone " +
                            "and car (the line above says which). Either it decides every audio focus " +
                            "request itself: multi-app audio is bypassed, and it can pause YouTube to " +
                            "start YouTube Music. Or it holds focus like an app, and asks the car for " +
                            "its audio only when an app takes focus from it. Pass-through apps never ask " +
                            "for audio focus, so either way Android Auto can't pause or swap them out."
                    )
                )
                addView(
                    detail(
                        "Play pass-through apps in the car on their own (needs app detection or media " +
                            "control): Android Auto only opens the car's audio when an app asks for audio " +
                            "focus, which a pass-through app never does. So when one is playing in the " +
                            "car and nothing else is, this app asks in its place. The pass-through app " +
                            "still can't be paused or swapped out."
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
                addView(
                    detail(
                        "Pause pass-through apps when Android Auto disconnects (needs media control): " +
                            "Android Auto pauses every other app as the phone leaves the car, but a " +
                            "pass-through app never hears of it and would play on, out of the phone or " +
                            "earbuds. This pauses it too."
                    )
                )
                // Undoing an app that's still chosen would only bring back "Not set yet" for it.
                passThroughOff = CommandBlock(
                    "Some players won't start without audio focus. If a pass-through app won't play, " +
                        "untick it in Choose apps, then run its line:"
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
            addView(flatButton("Choose apps") { pickApps(Pick.MUTE) })
            muteOn = CommandBlock("Run once from a computer, or untick the app in Choose apps:").also { addView(it.view) }
            muteStale = CommandBlock("No longer chosen here, but still muted in Android. To unmute:").also { addView(it.view) }
            readMore {
                addView(detail("Uses Android's PLAY_AUDIO app-op, which persists across reboots."))
                muteOff = CommandBlock("To unmute an app, untick it in Choose apps, then run its line:").also { addView(it.view) }
            }
        })

        diagnosticsCard = card("Diagnostics") {
            diagStatus = statusLine().also { addView(it) }
            addView(LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.HORIZONTAL
                addView(flatButton("Copy report") { copyReport() })
                addView(flatButton("Refresh") { refreshReadings(force = true) }, wrap())
            })
            addView(flatButton("Save full report") { saveFullReport() })
            usageAccess = CommandBlock(
                "Optional: to include Android Auto's own log in reports (what it asked the car for), run once:"
            ).also { addView(it.view) }
            reportSwitch = switch("Save a report when a car or Bluetooth connects", config.autoReports) { on ->
                config.autoReports = on
                AudioControlService.refresh(this@MainActivity)
                if (!on) offerToDeleteReports()
            }
            addView(reportSwitch)
            reportsButton = flatButton("Saved reports") { showReports() }.apply { visibility = View.GONE }
            addView(reportsButton)
            readMore("Show details") {
                addView(
                    detail(
                        "A full report adds Android's own audio state to the short one: every " +
                            "output, track, volume, mute and effect. Save one while a problem is " +
                            "happening and attach it to an issue. The automatic ones are taken about " +
                            "20 seconds and a minute after a car connects, a few seconds after a sign the " +
                            "car went quiet, and 20 seconds after a Bluetooth output connects. The newest " +
                            "four from the car and two from Bluetooth are kept, on this phone alone " +
                            "(backups leave them out). Once there is one, a Saved reports button here " +
                            "opens, shares or deletes them."
                    )
                )
                addView(
                    detail(
                        "Reports show which apps played and when, and call and car times; Bluetooth " +
                            "addresses, device names, song titles and dialed numbers are taken out. Read " +
                            "one before you post it: issues are public."
                    )
                )
                addView(
                    CommandBlock("Or copy them to a computer:")
                        .with(listOf("adb pull /sdcard/Android/data/$packageName/files/${SavedReports.DIR}")).view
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

        // The build too, so a tester can tell which one is installed (a test build says -rcN).
        val version = versionName()
        val link = "github.com/channelramble/multiAPPaudio"
        column.addView(text(if (version != null) "Version $version · $link" else link, 13f, secondary = true).apply {
            setPadding(0, dp(16), 0, 0)
            minHeight = dp(TOUCH_DP) // the space goes below the line, which stays where it was
            setOnClickListener {
                Haptics.play(it, Haptics.Feel.TAP)
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://$link")))
            }
        })
        return page
    }

    // ------------------------------------------------------------------------------ state

    /**
     * Reads Android's audio state (and Multi-volume's log, and the saved reports) again: when the
     * screen opens, on Refresh, and every [READINGS_MS] while it's on screen, so what it shows
     * follows the phone (Android Auto connecting, say) instead of staying as it was on opening.
     */
    private fun refreshReadings(force: Boolean = false) {
        val now = SystemClock.elapsedRealtime()
        if (readingsBusy || (!force && now - readAt < READINGS_MS)) return
        readAt = now
        readingsBusy = true
        val app = applicationContext
        val withMultiVolume = hasMultiVolume
        io.execute {
            val readings = try {
                Readings(
                    // read(), not capture(): only the helper's own scans set AudioDump.lastFailure.
                    AudioDump.read(app),
                    if (withMultiVolume) MultiVolume.read(app) else null,
                    SavedReports.list(SavedReports.dir(app)).size,
                )
            } finally {
                readingsBusy = false
            }
            ui.post {
                live()?.let { screen ->
                    screen.dump = readings.capture.dump
                    screen.dumpProblem = readings.capture.problem
                    screen.multiVolume = readings.multiVolume
                    screen.savedReports = readings.savedReports
                    screen.render()
                }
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

            // Setup: at the top while something is missing, out of the way once done. The
            // notification only counts while the helper has a reason to run and show it.
            val helperRuns = config.needsService(this)
            val notificationsNow = NotificationSettings.state(this)
            val notifications = MainStatus.notifications(notificationsNow, helperRuns, config.volumeNotification)
            val missing = listOfNotNull(
                Adb.grantDump(this).takeUnless { hasDump },
                Adb.allowListener(this).takeUnless { hasAccess },
                // From Android 13, notifications are a permission, and a grant turns them back on.
                Adb.grantNotifications(this).takeIf { notifications == Notifications.BLOCKED && Build.VERSION.SDK_INT >= 33 },
            )
            // Whether the helper can start by itself after a restart or an update.
            val restricted = runCatching { getSystemService(ActivityManager::class.java).isBackgroundRestricted }.getOrDefault(false)
            val allowlisted = runCatching { getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(packageName) }
                .getOrNull()
            val bootCount = runCatching { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1) }.getOrDefault(-1)
            val start = MainStatus.startProblem(
                restricted = helperRuns && restricted,
                startFailure = config.startFailure,
                missedBoot = helperRuns && MainStatus.missedBoot(config.lastBootSeen, bootCount, SystemClock.elapsedRealtime()),
            )
            setStatus(setupStatus, MainStatus.setup(missing.size, notifications, start?.status))
            setupMissing.lines = missing
            notificationsBox.visibility = if (notifications == Notifications.SHOWN) View.GONE else View.VISIBLE
            // Switched off, the helper's own notification is the plain one, which only has the warning.
            val hidden = if (config.volumeNotification) {
                "the App volume notification doesn't show: no - / + buttons in the notification shade, and no " +
                    "warning when the phone's media volume is 0"
            } else {
                "the helper's notification doesn't show, nor its warning when the phone's media volume is 0"
            }
            notificationsNote.update(
                when (notifications) {
                    Notifications.BLOCKED -> "Notifications are off for this app, so $hidden. The helper keeps running. " +
                        "Turn them on in Settings" + (if (Build.VERSION.SDK_INT >= 33) ", or run the command above." else ".")
                    Notifications.CHANNEL_OFF -> "The App volume notification is turned off in Settings, so its - / + " +
                        "buttons and the warning when the phone's media volume is 0 don't show. The helper " +
                        "keeps running."
                    Notifications.SHOWN -> ""
                }
            )
            startBox.visibility = if (start == null) View.GONE else View.VISIBLE
            startNote.update(start?.why.orEmpty())
            // The allowlist is what Unrestricted adds, and it's enough to start; Restricted is undone on its own.
            startCommands.lines = if (start == null) emptyList() else listOfNotNull(
                Adb.unrestrict(this).takeIf { restricted },
                Adb.allowInBackground(this).takeIf { allowlisted != true },
            )
            setupDetail.update(
                "App detection (DUMP): ${yes(hasDump)}\nMedia control (notification access): ${yes(hasAccess)}\n" +
                    "Notifications: " + when (notificationsNow) {
                        Notifications.SHOWN -> "on"
                        Notifications.BLOCKED -> "off"
                        Notifications.CHANNEL_OFF -> "on, but the App volume notification is off"
                    } + "\nBattery use: " + when {
                        restricted -> "Restricted"
                        allowlisted == true -> "Unrestricted"
                        allowlisted == false -> "Optimized (Android's default)"
                        else -> "unknown"
                    }
            )
            placeSetupCard(atTop = missing.isNotEmpty() || notifications != Notifications.SHOWN || start != null)

            val changed = config.volumes.filterValues { it != 0f }
            val playing = service?.mixerApps.orEmpty()
            // Where Music balance holds an app under something right now is its level for now.
            val held = service?.balanceLevels.orEmpty().filter { (pkg, level) -> pkg in config.balancing && level < config.level(pkg) }
            // Apps showing "Can't adjust": their level isn't reaching their audio right now (see Blocked).
            val blocked = playing.filter { it.blocked }
            // Only live effects: one kept for an app's next player isn't applied to anything.
            val appliedNow = playing.filter { it.state == ActiveApps.State.PLAYING && !it.blocked && it.pkg in changed }.map { it.pkg }
            setStatus(
                volumeStatus,
                MainStatus.volume(
                    silentOutput = service?.silentOutput == true,
                    hasDump = hasDump,
                    canRead = service?.canReadPlayers,
                    blocked = blocked.map { label(it.pkg) }.sorted(),
                    levels = (changed.keys + held.keys).sortedBy { label(it).lowercase() }.map {
                        MainStatus.levelText(label(it), config.level(it), held[it])
                    },
                ),
            )
            volumeDetail.update(
                MainStatus.volumeDetail(
                    hasDump = hasDump,
                    unreadable = if (service?.canReadPlayers == false) AudioDump.lastFailure ?: "unknown" else null,
                    // In the same order as the panel's list, so both say the same.
                    blocked = blocked.map { label(it.pkg) to it.blockReason },
                    changed = changed.isNotEmpty(),
                    running = service != null,
                    appliedNow = appliedNow.map(::label).sorted(),
                    held = held.keys.map(::label).sorted(),
                )
            )
            // Only what Multi-volume does can be read, not its switch (see MultiVolume).
            multiVolumeBox.visibility = if (hasMultiVolume) View.VISIBLE else View.GONE
            if (hasMultiVolume) {
                val seen = multiVolume
                val latest = seen?.latest.orEmpty()
                fun apps(levels: Map<Int, Float>?) = levels.orEmpty().map { (uid, level) ->
                    MainStatus.TurnedDown(label(nameForUid(uid)), level, latest[uid]?.let { seen?.ageMs(it) })
                }
                setStatus(
                    multiVolumeStatus,
                    MainStatus.multiVolume(
                        turnedDown = apps(seen?.turnedDown),
                        setsLevels = seen?.lastAgeMs?.let { it <= MultiVolume.RECENT_MS } == true,
                        earlier = apps(seen?.turnedDownEarlier),
                    ),
                )
            }
            resetVolumes.visibility = if (changed.isEmpty()) View.GONE else View.VISIBLE
            notificationSwitch.isChecked = config.volumeNotification
            boostSwitch.isChecked = config.allowBoost
            val canMeasure = Config.canMeasure(this)
            val background = config.balancedPackages
            setStatus(
                balanceStatus,
                MainStatus.balance(
                    on = config.musicBalance, canMeasure = canMeasure,
                    apps = background.map(::label).sorted(), trouble = service?.balanceTrouble,
                    level = BalanceLevels.label(config.balanceDownDb),
                ),
            )
            // While the slider is in use the three levels can't be chosen: it is the slider
            // that says how loud. One of them is lit all the same when the slider stands on it.
            val slider = config.balanceCustom
            balanceSliderSwitch.isChecked = slider
            balanceSliderBox.visibility = if (slider) View.VISIBLE else View.GONE
            balanceChoice.enable(!slider)
            val level = if (slider) BalanceLevels.DOWN_DB.indexOf(config.balanceCustomDb) else config.balanceLevel
            balanceChoice.choose(if (level < 0) -1 else shownLevel(level))
            if (slider) {
                balanceSlider.setValue(BalanceLevels.sliderOf(config.balanceCustomDb))
                val aim = "Now: ${BalanceLevels.describe(config.balanceCustomDb)}"
                if (balanceAim.text.toString() != aim) balanceAim.text = aim
            }
            balanceSwitch.isChecked = config.musicBalance && canMeasure
            balanceAllow.visibility = if (config.musicBalance && !canMeasure) View.VISIBLE else View.GONE
            balanceBox.visibility = if (config.musicBalance && canMeasure) View.VISIBLE else View.GONE
            resetOnCloseSwitch.isChecked = config.resetOnClose
            resetOnCloseBox.visibility = if (config.resetOnClose) View.VISIBLE else View.GONE
            if (config.resetOnClose) resetOnCloseStatus.text = MainStatus.resetOnClose(config.keepOnClose.map(::label).sorted())
            stepValue.update("${config.volumeStep}%")

            val stored = storedMultiFocus()
            val live = dump?.multiAudioFocusEnabled ?: snap?.multiFocusLive
            // Some builds keep the mode's switch but don't act on it. Motorola's is known; any
            // other shows itself by a media app sitting in the ordinary focus stack while it's on.
            val motorola = Build.MANUFACTURER.equals("motorola", ignoreCase = true)
            val notApplied = live == true && dump?.externalFocusPolicy != true && dump?.mediaGainInFocusStack == true
            when {
                // On a Motorola the card is about what does play apps together there: its status
                // comes from the pass-through apps, further down.
                motorola -> Unit
                stored == 1 && live == false -> setStatus(multiStatus, Level.WARN, "Reboot once to turn it on")
                stored != 1 && live == true -> setStatus(multiStatus, Level.WARN, "Reboot once to turn it off")
                stored == 1 && notApplied -> setStatus(multiStatus, Level.WARN, "On, but this phone isn't using it")
                // live is unknown without DUMP, and on Android 17 (AudioService's dump is locked).
                stored == 1 -> setStatus(multiStatus, Level.OK, "On")
                else -> setStatus(multiStatus, Level.OFF, "Off")
            }
            // The switch only does something while the mode's setting is on, which a Motorola
            // without it has no use for: a switch that does nothing there is left out.
            resumeSwitch.visibility = if (motorola && stored != 1) View.GONE else View.VISIBLE
            // Apps do play together on a Motorola, through pass-through, so that is what its card
            // shows: "not available" for Android's own switch read as if the app didn't work.
            multiSummary.update(
                if (motorola) {
                    "The apps you choose here keep playing alongside everything else: on the phone, over " +
                        "Bluetooth and in the car. They are this app's pass-through apps, the same ones as " +
                        "under Android Auto below."
                } else {
                    "Media apps play together instead of pausing each other. Calls, alarms and navigation " +
                        "still interrupt."
                }
            )
            multiNote.update(
                when {
                    motorola -> "Android also has a switch of its own that lets every media app play at once. " +
                        "It isn't used on this phone: Motorola only applies it while Smart Connect shows a " +
                        "desktop on another screen." + if (stored == 1) " It is switched on here, which does no harm." else ""
                    stored == 1 && notApplied -> "The mode is switched on, but apps are still taking audio focus from " +
                        "each other, so this phone's software doesn't apply it. Pass-through apps still play " +
                        "alongside everything else."
                    else -> ""
                }
            )
            val passInstead = motorola || stored == 1 && notApplied
            // On a Motorola the card's own status line says it; elsewhere it's an extra line.
            multiPassStatus.visibility = if (passInstead && !motorola) View.VISIBLE else View.GONE
            multiPassButton.visibility = if (passInstead) View.VISIBLE else View.GONE
            // Turning the setting off, and the fixes for its bugs, only matter where it is on.
            multiMore.visibility = if (motorola && stored != 1) View.GONE else View.VISIBLE
            multiNote.visibility = if (multiNote.text.isEmpty()) View.GONE else View.VISIBLE
            multiTurnOn.lines = if (stored == 1 || motorola) emptyList() else listOf(Adb.MULTI_FOCUS_ON, Adb.REBOOT)
            resumeSwitch.isChecked = config.resumeAfterCall

            val car = snap?.car
            setStatus(aaStatus, MainStatus.car(car, config.aaProxy, config.aaGuard, config.pauseOnCarExit, hasAccess))
            // While connected, what the car helper is doing: the line that explains a silent car.
            val canSee = (hasDump && service?.canReadPlayers == true) || hasAccess
            val helper = if (MainStatus.connected(car)) {
                MainStatus.carHelper(snap?.proxy ?: "off", config.aaProxy, canSee, refused = snap?.proxyRefused)
            } else {
                null
            }
            aaHelperStatus.visibility = if (helper == null) View.GONE else View.VISIBLE
            if (helper != null) setStatus(aaHelperStatus, helper)
            // Read each app-op back: a command can be lost (see Adb.REBOOT) or never run.
            val pass = MainStatus.chosen(
                config.passThroughPackages, { AppOpModes.isIgnored(this, it, AppOpModes.TAKE_AUDIO_FOCUS) }, ::packageInstalled,
            )
            val passStatus = MainStatus.chosenStatus(pass, "No pass-through apps chosen", "Pass-through: ", "Not set yet for ", ::names)
            setStatus(passThroughStatus, passStatus)
            setStatus(multiPassStatus, passStatus)
            if (motorola) {
                setStatus(multiStatus, MainStatus.chosenStatus(pass, "No apps chosen yet", "On for ", "Not set yet for ", ::names))
            }
            multiPassOn.lines = if (passInstead) pass.pending.map { Adb.passThrough(it, true) } else emptyList()
            passThroughOn.lines = pass.pending.map { Adb.passThrough(it, true) }
            passThroughOff.lines = (pass.set + pass.unreadable).sorted().map { Adb.passThrough(it, false) }
            passThroughStale.lines = staleApps(config.knownPassThrough - config.passThroughPackages, AppOpModes.TAKE_AUDIO_FOCUS)
                .map { Adb.passThrough(it, false) }
            val ext = dump?.externalFocusPolicy ?: snap?.externalFocusPolicy
            aaDetail.update(
                "Android Auto deciding audio focus right now: " +
                    MainStatus.focusPolicy(ext, hasDump, dump?.source, Build.VERSION.SDK_INT, readFailed = dumpProblem != null)
            )
            guardSwitch.isChecked = config.aaGuard
            proxySwitch.isChecked = config.aaProxy
            callSwitch.isChecked = config.pauseOnCall
            carExitSwitch.isChecked = config.pauseOnCarExit
            needsAccessNote.visibility =
                if (!hasAccess && (config.aaGuard || config.pauseOnCall || config.pauseOnCarExit)) View.VISIBLE else View.GONE

            val mute = MainStatus.chosen(config.mutedPackages, { AppOpModes.isIgnored(this, it, AppOpModes.PLAY_AUDIO) }, ::packageInstalled)
            setStatus(muteStatus, MainStatus.chosenStatus(mute, "No apps chosen", "Muted: ", "Not muted yet: ", ::names))
            muteOn.lines = mute.pending.map { Adb.mute(it, true) }
            muteOff.lines = (mute.set + mute.unreadable).sorted().map { Adb.mute(it, false) }
            muteStale.lines = staleApps(config.knownMuted - config.mutedPackages, AppOpModes.PLAY_AUDIO).map { Adb.mute(it, false) }

            reportSwitch.isChecked = config.autoReports
            reportsButton.visibility = if (savedReports > 0) View.VISIBLE else View.GONE
            reportsButton.update("Saved reports ($savedReports)")
            usageAccess.lines = if (
                packageInstalled(ProblemReport.ANDROID_AUTO) &&
                checkSelfPermission(Manifest.permission.PACKAGE_USAGE_STATS) != PackageManager.PERMISSION_GRANTED
            ) listOf(Adb.grantUsageStats(this)) else emptyList()
            setStatus(
                diagStatus, if (service != null) Level.OK else Level.OFF,
                buildString {
                    append(if (service != null) "Helper running" else "Helper not running")
                    if (snap?.sessionsWatched == true) {
                        append(" · ${snap.sessions.size} media session${if (snap.sessions.size == 1) "" else "s"}")
                    }
                },
            )
            diagText.update(
                buildString {
                    append("helper: ${if (service != null) "running" else "not running"}\n")
                    // This screen's own read, as the report says it.
                    val sessions = dump?.let { d -> "readable (${d.source})" + (d.unparsed?.let { ", players unreadable: $it" } ?: "") }
                    append("audio sessions: ${sessions ?: dumpProblem ?: "not read yet"}\n")
                    append("last scan: ${snap?.scan ?: "none yet"}\n")
                    append("media sessions: ${if (snap?.sessionsWatched == true) "watched" else "not watched"}\n")
                    append("guard fixes: ${snap?.guardFixes ?: 0}\n")
                    append("car focus helper: ${snap?.proxy ?: "off"}\n")
                    snap?.sessions?.forEach { append("  $it\n") }
                    snap?.volumes?.forEach { append("  $it\n") }
                    snap?.balance?.forEach { append("  balance: $it\n") }
                    dump?.players?.filter { it.state == "started" }?.forEach { p ->
                        append("  playing: ${label(nameForUid(p.uid))} ${p.usage} session ${p.sessionId}")
                        if (p.muted.isNotBlank() && p.muted != "none") append(" muted:${p.muted}")
                        append("\n")
                    }
                }.trimEnd()
            )
            // Leave the log alone while part of it is selected, to copy.
            if (!logText.hasSelection()) {
                logText.update(AudioControlService.log.dump().lines().takeLast(LOG_LINES).joinToString("\n"))
            }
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

    private fun copyReport() {
        val app = applicationContext
        io.execute {
            val report = shortReport(app, forIssue = true)
            ui.post { toClipboard(app, report, "Report copied. Read it before you post it: issues are public.") }
        }
    }

    /** The short report plus the raw system dumps, as a file: too big for the clipboard. */
    private fun saveFullReport() {
        Toast.makeText(this, "Saving the report…", Toast.LENGTH_SHORT).show()
        val app = applicationContext
        io.execute {
            val name = ProblemReport.saveToDownloads(app, ProblemReport.full(app, "saved from the app", shortReport(app)))
            ui.post {
                val message = if (name != null) "Saved to Downloads as $name" else "Couldn't save the report."
                Toast.makeText(app, message, Toast.LENGTH_LONG).show()
            }
        }
    }

    /** The automatic reports on this phone, newest first: tap one to open it, or share or delete them all. */
    private fun showReports() {
        val files = SavedReports.list(SavedReports.dir(this))
        savedReports = files.size
        if (files.isEmpty()) {
            render()
            Toast.makeText(this, "No automatic reports saved.", Toast.LENGTH_SHORT).show()
            return
        }
        val format = DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.MEDIUM)
        val items = files.map { "${format.format(Date(it.lastModified()))} · ${Formatter.formatShortFileSize(this, it.length())}" }
        show(
            AlertDialog.Builder(this)
                .setTitle("Automatic reports")
                .setItems(items.toTypedArray()) { _, which -> openReport(files[which]) }
                .setPositiveButton("Share all") { _, _ -> shareReports(files) }
                .setNeutralButton("Delete all") { _, _ -> confirmDeleteReports(files.size, "Delete all automatic reports?", "Cancel") }
                .setNegativeButton("Close", null)
        )
    }

    private fun openReport(file: File) {
        val view = Intent(Intent.ACTION_VIEW)
            .setDataAndType(ReportsProvider.uri(this, file), ReportsProvider.MIME)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(view)
        } catch (e: ActivityNotFoundException) {
            // Nothing on this phone shows text files: send it somewhere instead.
            shareReports(listOf(file))
        }
    }

    /** Through the share sheet: to email, Drive, a chat, a computer nearby. */
    private fun shareReports(files: List<File>) {
        val uris = files.map { ReportsProvider.uri(this, it) }
        val send = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        }
        send.type = ReportsProvider.MIME
        send.putExtra(Intent.EXTRA_SUBJECT, "Multi-App Audio report")
        // The read grant travels with the clip, through the share sheet to the app picked there.
        send.clipData = ClipData.newRawUri("Multi-App Audio reports", uris[0]).apply {
            for (uri in uris.drop(1)) addItem(ClipData.Item(uri))
        }
        send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try {
            startActivity(Intent.createChooser(send, "Share reports"))
        } catch (e: ActivityNotFoundException) {
            Toast.makeText(this, "No app here can take the reports.", Toast.LENGTH_SHORT).show()
        }
    }

    /** Turning automatic reports off leaves the saved ones on the phone: offer to delete them too. */
    private fun offerToDeleteReports() {
        val count = SavedReports.list(SavedReports.dir(this)).size
        if (count > 0) confirmDeleteReports(count, "Delete the saved reports too?", "Keep")
    }

    private fun confirmDeleteReports(count: Int, title: String, keep: String) {
        show(
            AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage(if (count == 1) "1 automatic report is saved on this phone." else "$count automatic reports are saved on this phone.")
                .setPositiveButton("Delete") { _, _ -> deleteReports() }
                .setNegativeButton(keep, null)
        )
    }

    private fun deleteReports() {
        val dir = SavedReports.dir(this)
        val gone = SavedReports.deleteAll(dir)
        savedReports = SavedReports.list(dir).size
        render()
        Toast.makeText(this, if (gone == 1) "Deleted 1 report." else "Deleted $gone reports.", Toast.LENGTH_SHORT).show()
    }

    /** App info, where its battery use is set (see the Setup card's start problems). */
    private fun openAppInfo() {
        runCatching { startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName"))) }
    }

    /**
     * The Music balance switch. On needs Android's leave to measure sound, asked for once; the
     * switch stays off until it is given.
     */
    private fun balanceSwitched(on: Boolean) {
        if (on && !Config.canMeasure(this)) {
            askToMeasure("")
        } else {
            config.musicBalance = on
            AudioControlService.refresh(this)
            AudioControlService.volumesChanged(this)
        }
        render()
    }

    /**
     * The switch under the three levels of how loud the music stays. On, the slider says it:
     * where it was left the last time it was on, or, the first time, the level that is chosen,
     * so that nothing changes until it is moved. Off, the chosen level is in effect again: the
     * one lit, which the slider never changed.
     */
    private fun balanceSliderSwitched(on: Boolean) {
        config.balanceCustom = on
        balanceAimChanged()
    }

    /** Where a level of BalanceLevels stands among the buttons, which go from the quietest to Normal; and back. */
    private fun shownLevel(level: Int): Int = BalanceLevels.NAMES.size - 1 - level

    /** How loud the music stays was changed: the helper holds it there from now, at once if it holds anything. */
    private fun balanceAimChanged() {
        AudioControlService.volumesChanged(this)
        render()
    }

    /** "Reset all to 100%" undoes every level at once, boosts and mutes included, so it asks first. */
    private fun confirmReset() {
        show(
            AlertDialog.Builder(this)
                .setTitle("Reset every app to 100%?")
                .setMessage("Apps turned down, muted or boosted here go back to their normal level.")
                .setPositiveButton("Reset") { _, _ ->
                    config.resetVolumes()
                    AudioControlService.volumesChanged(this)
                    render()
                }
                .setNegativeButton("Cancel", null)
        )
    }

    private fun chooseStep() {
        val steps = Config.VOLUME_STEPS
        show(
            AlertDialog.Builder(this)
                .setTitle("Each - / + tap changes volume by")
                .setSingleChoiceItems(steps.map { "$it%" }.toTypedArray(), steps.indexOf(config.volumeStep)) { dialog, which ->
                    config.volumeStep = steps[which]
                    render()
                    dialog.dismiss()
                }
                .setNegativeButton("Cancel", null)
        )
    }

    /**
     * Lists the apps off the main thread, then shows the picker on the instance that is on screen
     * by then (see AppPicker), with [ticked] checked, or the apps chosen now.
     */
    private fun pickApps(pick: Pick, ticked: Set<String>? = null) {
        if (pickerLoading) return
        pickerLoading = true
        val current = when (pick) {
            Pick.PASS_THROUGH -> config.passThroughPackages
            Pick.MUTE -> config.mutedPackages
            Pick.RESET -> config.keepOnClose
            Pick.BALANCE -> config.balancedPackages
        }
        val app = applicationContext
        io.execute {
            val apps = runCatching { AppPicker.load(app, current) }.getOrNull()
            ui.post {
                pickerLoading = false
                // For Pick.RESET the apps saved are the ones left out: every other one is ticked.
                val chosen = if (pick == Pick.RESET) apps?.mapTo(HashSet()) { it.pkg }.orEmpty() - current else current
                if (apps != null) live()?.showPicker(pick, apps, ticked ?: chosen)
            }
        }
    }

    private fun showPicker(pick: Pick, apps: List<AppPicker.App>, ticked: Set<String>) {
        picking = pick
        ticks = ticked
        val dialog = AppPicker.dialog(this, pick.title, apps, ticked, onChange = { ticks = it }) { chosen ->
            when (pick) {
                Pick.PASS_THROUGH -> {
                    config.passThroughPackages = chosen
                    render()
                    AudioControlService.refresh(this)
                }
                Pick.MUTE -> {
                    config.mutedPackages = chosen
                    render()
                }
                Pick.RESET -> {
                    config.keepOnClose = apps.mapTo(HashSet()) { it.pkg } - chosen
                    render()
                    AudioControlService.volumesChanged(this)
                }
                Pick.BALANCE -> {
                    val before = config.balancedPackages
                    for (pkg in chosen - before) config.setBalanced(pkg, true)
                    for (pkg in before - chosen) config.setBalanced(pkg, false)
                    render()
                    AudioControlService.refresh(this)
                    AudioControlService.volumesChanged(this)
                }
            }
        }
        dialog.setOnDismissListener { if (picking == pick) picking = null }
        keep(dialog).show()
        feel(dialog)
    }

    /** Shows [builder]'s dialog, to be closed with the activity. */
    private fun show(builder: AlertDialog.Builder): Dialog = keep(builder.show().also { feel(it) })

    /**
     * Gives a dialog that is showing the feel of the rest of the app: a tap on its buttons, a
     * notch on a row of its list. Android handles those touches itself, so this listens beside
     * it: for a button, a finger lifted inside it is what Android takes for the tap.
     */
    @SuppressLint("ClickableViewAccessibility")
    private fun feel(dialog: AlertDialog) {
        for (which in intArrayOf(DialogInterface.BUTTON_POSITIVE, DialogInterface.BUTTON_NEGATIVE, DialogInterface.BUTTON_NEUTRAL)) {
            dialog.getButton(which)?.setOnTouchListener { v, e ->
                val inside = e.x >= 0 && e.x < v.width && e.y >= 0 && e.y < v.height
                if (e.actionMasked == MotionEvent.ACTION_UP && inside) Haptics.play(v, Haptics.Feel.TAP)
                false
            }
        }
        val list = dialog.listView ?: return
        val androids = list.onItemClickListener ?: return
        list.setOnItemClickListener { parent, row, position, id ->
            Haptics.play(row ?: parent, Haptics.Feel.NOTCH)
            androids.onItemClick(parent, row, position, id)
        }
    }

    private fun keep(dialog: Dialog): Dialog {
        dialogs.removeAll { !it.isShowing }
        dialogs += dialog
        return dialog
    }

    /** Android 13+: the system's own "Add tile?" prompt, instead of editing Quick Settings by hand. */
    private fun requestTile() {
        if (Build.VERSION.SDK_INT < 33) return
        val app = applicationContext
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
            // The answer can come after this screen was recreated.
            Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
        }
    }

    private fun copy(textToCopy: String, message: String = "Copied. Paste into a terminal with adb.") =
        toClipboard(this, textToCopy, message)

    // ------------------------------------------------------------------------------ helpers

    private fun storedMultiFocus(): Int = runCatching {
        Settings.System.getInt(contentResolver, AudioControlService.MULTI_FOCUS_SETTING, 0)
    }.getOrDefault(-1)

    private fun packageInstalled(pkg: String) = runCatching { packageManager.getApplicationInfo(pkg, 0) }.isSuccess

    /** This build's version, e.g. "0.6.0-rc9", or null. */
    @Suppress("DEPRECATION") // the flags overload is Android 13+ only, and asks for nothing more
    private fun versionName(): String? = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull()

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

    /**
     * Sets the text only when it changed. The page renders every [POLL_MS], and setting a text,
     * even to the same one, cancels a selection in it and has TalkBack read it out again.
     */
    private fun TextView.update(value: String) {
        if (text.toString() != value) text = value
    }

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

    private fun setStatus(view: TextView, status: Status) = setStatus(view, status.level, status.text)

    private fun setStatus(view: TextView, level: Level, message: String) {
        // Unchanged: leave it be (see update).
        if (view.tag == level && view.text.toString() == message) return
        view.tag = level
        view.text = message
        val (container, content) = when (level) {
            Level.OK -> palette.okContainer to palette.onOkContainer
            Level.WARN -> palette.warnContainer to palette.onWarnContainer
            // In the light theme the highest surface tone is nearly the card's own, and the pill
            // disappeared: a touch of the text colour gives it its shape back.
            Level.OFF -> Palette.mix(palette.surfaceContainerHighest, palette.onSurface, if (palette.dark) 0f else 0.08f) to
                palette.onSurfaceVariant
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
            minWidth = 0
            minimumWidth = 0
            val shape = Expressive.shape(container, dp(height / 2).toFloat())
            touchTarget(this, Expressive.ripple(shape, Palette.alpha(content, 0.14f)), height, sideDp = 22)
            morphOnPress(this, shape, height / 2, height / 4)
            setOnClickListener {
                Haptics.play(it, Haptics.Feel.TAP)
                onClick()
            }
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
            // No wider than its label: Button's minimum width centred a short one ("Clear log"),
            // which then stood further in than the buttons above it.
            minWidth = 0
            minimumWidth = 0
            style(Expressive.Type.LABEL, palette.primary)
            val ripple = Expressive.ripple(null, Palette.alpha(palette.primary, 0.12f), Expressive.shape(Color.WHITE, dp(22).toFloat()))
            touchTarget(this, ripple, 44, sideDp = 12)
            setOnClickListener {
                Haptics.play(it, Haptics.Feel.TAP)
                onClick()
            }
            layoutParams = wrap().apply { marginStart = -dp(12) }
        }

    /**
     * Gives [view] [drawable] as its background, drawn [visualDp] tall in the middle of a touch
     * target at least Android's 48dp minimum tall, so the control keeps its look but is easy to
     * hit. [sideDp] pads the label left and right.
     */
    private fun touchTarget(view: TextView, drawable: Drawable, visualDp: Int, sideDp: Int) {
        val inset = dp(maxOf(0, TOUCH_DP - visualDp) / 2)
        view.minHeight = dp(maxOf(visualDp, TOUCH_DP))
        view.minimumHeight = dp(maxOf(visualDp, TOUCH_DP))
        view.background = if (inset == 0) drawable else InsetDrawable(drawable, 0, inset, 0, inset)
        // After the background, which brings padding of its own. The inset as padding keeps a
        // large font's label inside the drawn shape.
        view.setPadding(dp(sideDp), inset, dp(sideDp), inset)
    }

    /**
     * A connected button group (see [choice]) whose state code can set too: [choose] lights an
     * option (none for -1) without telling anyone, and [enable] says whether the user can
     * choose from it at all; it is dimmed while they can't.
     */
    private class Choice(val view: LinearLayout, val choose: (Int) -> Unit, val enable: (Boolean) -> Unit)

    private fun connectedGroup(options: List<String>, selected: Int, onSelect: (Int) -> Unit): LinearLayout =
        choice(options, selected, onSelect).view

    /**
     * M3 Expressive connected button group: one choice of [options]; the chosen one is filled and
     * fully round, the others squarer where they meet.
     */
    private fun choice(options: List<String>, selected: Int, onSelect: (Int) -> Unit): Choice {
        val buttons = ArrayList<Button>()
        val shapes = ArrayList<GradientDrawable>()
        var chosen = selected
        var enabled = true
        fun paint(rtl: Boolean) {
            val outer = dp(24).toFloat()
            val inner = dp(8).toFloat()
            buttons.forEachIndexed { i, b ->
                val on = i == chosen
                val start = if (i == 0 || on) outer else inner
                val end = if (i == buttons.size - 1 || on) outer else inner
                val (l, r) = if (rtl) end to start else start to end
                shapes[i].cornerRadii = Expressive.corners(l, r, r, l)
                shapes[i].setColor(if (on) palette.primary else palette.surfaceContainerHighest)
                b.setTextColor(if (on) palette.onPrimary else palette.onSurface)
                b.isSelected = on
                b.isEnabled = enabled
            }
        }
        // Right to left puts the first option on the right, so the outer corners swap sides. The
        // direction is only known once the group is laid out on screen: paint again then.
        val group = object : LinearLayout(this) {
            override fun onRtlPropertiesChanged(layoutDirection: Int) {
                super.onRtlPropertiesChanged(layoutDirection)
                paint(layoutDirection == LAYOUT_DIRECTION_RTL)
            }
        }.apply {
            orientation = LinearLayout.HORIZONTAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                .apply { bottomMargin = dp(6) }
            // TalkBack: one choice of so many, not a row of buttons.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    @Suppress("DEPRECATION") // the constructor is API 33; obtain() is the same
                    info.collectionInfo = CollectionInfo.obtain(1, options.size, false, CollectionInfo.SELECTION_MODE_SINGLE)
                }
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
                // A third of a narrow screen, and large text: one line, smaller if it must be.
                minWidth = 0
                minimumWidth = 0
                isSingleLine = true
                setPadding(dp(4), 0, dp(4), 0)
                val largest = textSize.toInt().coerceAtLeast(2)
                setAutoSizeTextTypeUniformWithConfiguration((largest * 0.6f).toInt().coerceIn(1, largest - 1), largest, 1, TypedValue.COMPLEX_UNIT_PX)
                background = Expressive.ripple(shape, Palette.alpha(palette.onSurface, 0.12f))
                accessibilityDelegate = object : View.AccessibilityDelegate() {
                    override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                        super.onInitializeAccessibilityNodeInfo(host, info)
                        info.className = RadioButton::class.java.name
                        info.isCheckable = true
                        info.isChecked = host.isSelected
                        @Suppress("DEPRECATION")
                        info.collectionItemInfo = CollectionItemInfo.obtain(0, 1, i, 1, false, host.isSelected)
                    }
                }
                setOnClickListener {
                    if (chosen != i) Haptics.play(it, Haptics.Feel.NOTCH)
                    chosen = i
                    paint(group.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                    onSelect(i)
                }
            }
            buttons += b
            shapes += shape
            group.addView(b, LinearLayout.LayoutParams(0, dp(48), 1f).apply { if (i > 0) marginStart = dp(2) })
        }
        paint(group.layoutDirection == View.LAYOUT_DIRECTION_RTL)
        return Choice(
            group,
            choose = { i ->
                if (i != chosen) {
                    chosen = i
                    paint(group.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                }
            },
            enable = { on ->
                if (on != enabled) {
                    enabled = on
                    group.alpha = if (on) 1f else DISABLED_ALPHA
                    paint(group.layoutDirection == View.LAYOUT_DIRECTION_RTL)
                }
            },
        )
    }

    /**
     * The [names] of a slider's [marks], each centred under its mark, in a line of their own
     * under the slider. Only for the eye: TalkBack hears where the slider stands from the
     * slider itself.
     */
    private fun scale(slider: ExpressiveSlider, marks: List<Int>, names: List<String>): View {
        val labels = names.map { name ->
            TextView(this).apply {
                text = name
                style(Expressive.Type.BODY_SMALL, palette.onSurfaceVariant)
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
            }
        }
        val frame = FrameLayout(this)
        // From the left edge whatever the reading direction: the slider says where its marks are in its own pixels.
        for (label in labels) {
            frame.addView(label, FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.LEFT or Gravity.TOP))
        }
        val base = labels.first().textSize
        // Room enough between two names that they don't read as one ("Low Normal").
        val gap = dp(16).toFloat()
        // Measured with a paint of its own: the labels' own are theirs to keep in step with their size.
        val measure = Paint(labels.first().paint)
        // Each name centred under its mark, kept inside the line; smaller, down to two thirds,
        // where large text would have two run into each other, and a name left out where
        // even that isn't enough (the slider still says where it stands).
        val place = Runnable {
            if (frame.width <= 0) return@Runnable
            fun layout(size: Float): List<Float>? {
                measure.textSize = size
                val widths = labels.map { measure.measureText(it.text.toString()) }
                val xs = widths.mapIndexed { i, w -> (slider.xOf(marks[i]) - w / 2f).coerceIn(0f, (frame.width - w).coerceAtLeast(0f)) }
                val order = xs.indices.sortedBy { xs[it] }
                for (k in 0 until order.size - 1) {
                    val a = order[k]
                    val b = order[k + 1]
                    if (xs[a] + widths[a] + gap > xs[b]) return null
                }
                return xs
            }
            var size = base
            var xs = layout(size)
            while (xs == null && size > base * 2 / 3) {
                size -= base / 12
                xs = layout(size)
            }
            labels.forEach { it.setTextSize(TypedValue.COMPLEX_UNIT_PX, size) }
            val fits = xs ?: layout(size)
            labels.forEachIndexed { i, label ->
                // Not fitting even so: the middle names give way to the ends.
                label.visibility = if (fits != null || i == 0 || i == labels.size - 1) View.VISIBLE else View.INVISIBLE
                val w = measure.measureText(label.text.toString())
                label.translationX = fits?.get(i) ?: (slider.xOf(marks[i]) - w / 2f).coerceIn(0f, (frame.width - w).coerceAtLeast(0f))
            }
        }
        val listener = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> place.run() }
        slider.addOnLayoutChangeListener(listener)
        frame.addOnLayoutChangeListener(listener)
        return frame
    }

    private fun switch(label: String, checked: Boolean, onChange: (Boolean) -> Unit) = Switch(this).apply {
        text = label
        style(Expressive.Type.BODY_LARGE, palette.onSurface)
        isChecked = checked
        minHeight = dp(52)
        switchPadding = dp(16)
        setPadding(0, dp(8), 0, dp(8))
        setOnCheckedChangeListener { view, on ->
            if (!rendering) {
                Haptics.play(view, if (on) Haptics.Feel.ON else Haptics.Feel.OFF)
                onChange(on)
            }
        }
    }

    /** A "Read more" toggle with [content] folded underneath it; kept open across a recreation. */
    private fun LinearLayout.readMore(label: String = "Read more", content: LinearLayout.() -> Unit) {
        val details = LinearLayout(this@MainActivity).apply {
            orientation = LinearLayout.VERTICAL
            content()
        }
        val toggle = TextView(this@MainActivity).apply {
            style(Expressive.Type.LABEL, accent)
            gravity = Gravity.CENTER_VERTICAL
            touchTarget(this, Expressive.ripple(null, Palette.alpha(accent, 0.12f), Expressive.shape(Color.WHITE, dp(20).toFloat())), 40, sideDp = 12)
        }
        val fold = Fold(details, toggle, label).also { folds += it }
        toggle.setOnClickListener {
            Haptics.play(it, Haptics.Feel.TAP)
            fold.open = !fold.open
        }
        fold.open = false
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
        // Light text areas need more of the page's own colour over a dark wallpaper: at 0.55 the
        // grey subtitle under the title was hard to read on a razr fold's default wallpaper.
        private const val PAGE_ALPHA_LIGHT = 0.80f
        private const val PAGE_ALPHA_DARK = 0.62f
        private const val FROSTED_CARD_ALPHA = 0.82f
        private const val FROSTED_INNER_ALPHA = 0.9f
        private const val CARD_RADIUS_DP = 28
        private const val POLL_MS = 2_500L

        /** Android's minimum touch target (see touchTarget). */
        private const val TOUCH_DP = 48

        /** How faint a control is drawn while it can't be used (Material's disabled content). */
        private const val DISABLED_ALPHA = 0.38f

        /** The first poll after the screen opens, once the helper has built a fresh snapshot. */
        private const val FIRST_POLL_MS = 400L

        /** How often the screen reads Android's audio state itself while it's on screen. */
        private const val READINGS_MS = 10_000L
        private const val LOG_LINES = 80

        /** After the title and the one-line intro. */
        private const val FIRST_CARD_INDEX = 2

        private const val KEY_FOLDS = "folds"
        private const val KEY_SCROLL = "scroll"
        private const val KEY_PICKER = "picker"
        private const val KEY_TICKS = "picker_ticks"
        private const val KEY_BALANCE_WAITING = "balance_waiting"
        private const val KEY_BALANCE_EXPLAINING = "balance_explaining"
        private const val KEY_MEASURE_ASKED_AT = "measure_asked_at"

        /** A permission answer that comes back sooner than this was Android's own: no prompt was shown. */
        private const val UNASKED_MS = 350L
        private const val REQUEST_MEASURE = 2

        /**
         * One worker thread for every instance of the screen. A fold, rotation or dark mode switch
         * makes a new instance, and a thread of its own would outlive each one, keeping it alive
         * with its queued work. This one ends when idle. Work runs on the application context and
         * hands results to [live].
         */
        private val io = ThreadPoolExecutor(1, 1, 30, TimeUnit.SECONDS, LinkedBlockingQueue()) { r ->
            Thread(r, "main-screen")
        }.apply { allowCoreThreadTimeOut(true) }

        private val ui = Handler(Looper.getMainLooper())

        /** The instance on screen; results that arrive after a recreation go to it. Main thread only. */
        private var shown = WeakReference<MainActivity>(null)

        /** [refreshReadings] has a read on [io] that hasn't finished. */
        @Volatile
        private var readingsBusy = false

        /** An app list is loading for a picker. Main thread only. */
        private var pickerLoading = false

        /** The instance on screen, unless it's closing: a dialog on a destroyed one crashes the app. */
        private fun live(): MainActivity? = shown.get()?.takeUnless { it.isFinishing || it.isDestroyed }

        /** [forIssue]: cut to fit a GitHub issue, for Copy report; the saved full report keeps everything. */
        private fun shortReport(context: Context, forIssue: Boolean = false): String = ProblemReport.summary(
            context, Config.of(context).describe(context), AudioControlService.instance?.describe() ?: "not running",
            // read(), not capture(): only the helper's own scans set what the screens show.
            AudioControlService.log.dump(), AudioDump.read(context), forIssue,
        )

        private fun toClipboard(context: Context, text: String, message: String) {
            context.getSystemService(ClipboardManager::class.java)
                .setPrimaryClip(ClipData.newPlainText("Multi-App Audio", text))
            Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
        }
    }
}
