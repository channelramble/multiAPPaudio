package io.github.channelramble.multiappaudio

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.InsetDrawable
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.VelocityTracker
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.accessibility.AccessibilityNodeInfo
import android.view.animation.PathInterpolator
import android.widget.Button
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import io.github.channelramble.multiappaudio.core.ActiveApps
import io.github.channelramble.multiappaudio.core.AppLabels
import io.github.channelramble.multiappaudio.core.AppVolumes
import io.github.channelramble.multiappaudio.core.AudioDump
import io.github.channelramble.multiappaudio.core.Blocked
import io.github.channelramble.multiappaudio.ui.Expressive
import io.github.channelramble.multiappaudio.ui.Expressive.style
import io.github.channelramble.multiappaudio.ui.ExpressiveSlider
import io.github.channelramble.multiappaudio.ui.Haptics
import io.github.channelramble.multiappaudio.ui.Palette

/**
 * The App volume panel: a sheet over whatever app is open, with a slider for each app that's
 * playing. It drops down from the top of the screen, next to the notification shade it's usually
 * opened from, or rises from the bottom (Settings > App volume panel). The app behind is blurred
 * where the phone allows it. Changes apply while you drag. Swipe it away, tap outside it, or go
 * back to close it.
 *
 * The panel fills a transparent [window] it is given and draws everything itself, so it can live
 * in a screen of its own ([MixerActivity]: from the notification and the main screen) or in a
 * dialog ([MixerDialog]: from the Quick Settings tile). Whoever hosts it sets [view] as the
 * window's content, calls [attached] once, passes on [start], [resume], [pause] and [stop], and
 * sends Back to [close].
 */
class MixerPanel(private val context: Context, private val window: Window, private val host: Host) {

    /** What the panel asks of the screen or dialog it lives in. */
    interface Host {
        /** Takes the panel off screen for good; its closing animation has already run. */
        fun dismiss()

        /** Opens another screen (the app's main screen, notification settings) in a task of its own. */
        fun startActivity(intent: Intent)
    }

    private class Row(
        val name: String,
        val item: LinearLayout,
        val itemBackground: GradientDrawable,
        val state: TextView,
        /** The level's own line: -, the slider and +, with the whole width for the slider. */
        val controls: LinearLayout,
        val slider: ExpressiveSlider,
        val percent: TextView,
        val mute: ImageButton,
        val muteBackground: GradientDrawable,
        val balance: ImageButton,
        val balanceBackground: GradientDrawable,
        val down: ImageButton,
        val up: ImageButton,
    ) {
        /** The level the label and mute button show (-1 before the first). */
        var shownLevel = -1

        /** Whether the level controls take input; not while Android mutes the app. */
        var enabled = true

        /** Whether the balance button shows the app as a background app (null before the first look). */
        var balanced: Boolean? = null

        /** What the balance button last said of itself: on or off, and where it holds the app. */
        var balanceSaid: String? = null

        /**
         * When a control last set the level of an app that Music balance may hold (uptimeMillis):
         * the helper takes a moment to follow, and the slider mustn't flick back meanwhile.
         */
        var setAt = 0L

        /** What the state button shows now: its text and whether it is a button, to redo it only on a change. */
        var shownState: String? = null

        /** Whether the app plays, as the state button shows it: what a tap on it turns around. */
        var playing = false

        /**
         * The state a tap on the button just asked for, shown until [expectedUntil] (uptimeMillis)
         * or until the app has followed: it takes a moment, and the button mustn't flick back.
         */
        var expected: ActiveApps.State? = null
        var expectedUntil = 0L
    }

    private val config by lazy { Config.of(context) }
    private val labels by lazy { AppLabels(context.packageManager) }
    private val palette by lazy { Palette(context) }
    private val main = Handler(Looper.getMainLooper())
    private val rows = HashMap<String, Row>()
    private var shown: List<String>? = null
    private var dragging = 0
    private var closing = false
    private var frosted = false
    private var blurRadius = 0
    private var blurAnimator: ValueAnimator? = null
    private val atTop by lazy { config.panelAtTop }
    private lateinit var blur: Expressive.Blur

    private lateinit var scrim: View
    private lateinit var sheet: LinearLayout
    private lateinit var sheetBackground: GradientDrawable
    private lateinit var statusText: TextView
    private lateinit var rowList: LinearLayout
    private lateinit var emptyText: TextView
    private lateinit var notificationButton: View

    private val audio by lazy { context.getSystemService(AudioManager::class.java) }
    private val media by lazy { AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).build() }

    /**
     * The line saying the App volume notification's controls don't show, or null. Read as the
     * panel opens: changing that in Settings means leaving the panel, which closes it.
     */
    private var notificationsHint: String? = null

    private val poll = object : Runnable {
        override fun run() {
            render()
            // A level that Music balance holds moves by itself: its slider follows closely.
            // Also before it holds anything, with a background app in the list: when
            // something starts over it, its slider is there with it.
            val service = AudioControlService.instance
            val background = config.balancing
            val close = service != null && (service.balanceLevels.isNotEmpty() ||
                (background.isNotEmpty() && service.mixerApps.any { it.pkg in background }))
            main.postDelayed(this, if (close) POLL_HELD_MS else POLL_MS)
        }
    }

    /** A look right after the helper has had time to follow a control. */
    private val lookAgain = Runnable { render() }

    /** The panel's content, to set as the window's. */
    val view: View by lazy { buildUi() }

    /** Once, after [view] has become the window's content: the bars, the blur and the way in. */
    fun attached() {
        // The bar the sheet sits under takes the sheet's contrast; the other sits on the scrim.
        // The decor view's controller, after the content is set: the window's own throws (it
        // doesn't return null) until the window has a decor view, and the crash would take the
        // helper's process with it. Not on screen yet, the decor view applies it once it is.
        val light = !palette.dark
        window.decorView.windowInsetsController?.setSystemBarsAppearance(
            (if (light && atTop) WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS else 0) or
                (if (light && !atTop) WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS else 0),
            WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
        )
        blur = Expressive.Blur(context) { enabled ->
            frosted = enabled
            applySurfaces()
            if (!closing) animateBlur(if (enabled) dp(BLUR_DP) else 0, BLUR_IN_MS)
        }
        animateIn()
    }

    fun start() {
        blur.start()
    }

    fun resume() {
        // The helper keeps the app list current; make sure it runs while the panel is open.
        AudioControlService.panelOpen = true
        AudioControlService.refresh(context)
        AudioControlService.instance?.requestRescan()
        notificationsHint = MixerStatus.notifications(NotificationSettings.state(context), config.volumeNotification)
        notificationButton.visibility = if (notificationsHint == null) View.GONE else View.VISIBLE
        main.post(poll)
    }

    fun pause() {
        main.removeCallbacksAndMessages(null) // the poll, and any held - / + still repeating
        AudioControlService.panelOpen = false
        AudioControlService.refresh(context)
    }

    fun stop() {
        blur.stop()
    }

    // ------------------------------------------------------------------------------ layout

    private fun buildUi(): View {
        val root = FrameLayout(context)
        scrim = View(context).apply {
            alpha = 0f
            setOnClickListener { close() }
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        root.addView(scrim, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))

        val r = dp(SHEET_RADIUS_DP).toFloat()
        sheetBackground = Expressive.shape(
            palette.surfaceContainer,
            radii = if (atTop) Expressive.corners(0f, 0f, r, r) else Expressive.corners(r, r, 0f, 0f),
        )
        sheet = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            isClickable = true // taps on the sheet must not reach the scrim
            background = sheetBackground
            accessibilityPaneTitle = context.getString(R.string.mixer_title)
        }
        val wide = context.resources.configuration.screenWidthDp >= WIDE_SCREEN_DP
        root.addView(
            sheet,
            FrameLayout.LayoutParams(
                if (wide) dp(SHEET_MAX_WIDTH_DP) else ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (if (atTop) Gravity.TOP else Gravity.BOTTOM) or Gravity.CENTER_HORIZONTAL,
            )
        )
        root.setOnApplyWindowInsetsListener { _, insets ->
            val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
            val side = dp(SHEET_PADDING_DP)
            sheet.setPadding(
                side + bars.left,
                if (atTop) bars.top + dp(12) else dp(6),
                side + bars.right,
                if (atTop) dp(6) else bars.bottom + dp(12),
            )
            insets
        }

        val handle = LinearLayout(context).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(10))
            addView(View(context).apply {
                background = Expressive.shape(Palette.alpha(palette.onSurfaceVariant, 0.4f), dp(2).toFloat())
            }, LinearLayout.LayoutParams(dp(32), dp(4)))
            contentDescription = "Close"
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }
        val header = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(4), dp(4), dp(4), dp(10))
            addView(TextView(context).apply {
                text = context.getString(R.string.mixer_title)
                style(Expressive.Type.HEADLINE, palette.onSurface)
                isFocusable = true
            })
            statusText = TextView(context).apply {
                style(Expressive.Type.BODY_SMALL, palette.onSurfaceVariant)
                setPadding(0, dp(2), 0, 0)
            }
            addView(statusText)
        }
        val drag = SheetDrag()
        handle.setOnTouchListener(drag)
        header.setOnTouchListener(drag)

        rowList = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
        val maxListHeight = (context.resources.displayMetrics.heightPixels * LIST_MAX_SCREEN_FRACTION).toInt()
        val list = MaxHeightScrollView(context, maxListHeight).apply {
            isVerticalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
            addView(rowList)
        }
        emptyText = TextView(context).apply {
            text = "Nothing is playing right now. Start music or a video and it shows up here."
            style(Expressive.Type.BODY, palette.onSurfaceVariant)
            setPadding(dp(4), dp(8), dp(4), dp(12))
            visibility = View.GONE
        }
        // Only while the notification's own controls are hidden (see notificationsHint).
        notificationButton = textButton("Notification settings") {
            NotificationSettings.open(context, newTask = true, start = host::startActivity)
            close()
        }.apply { visibility = View.GONE }
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(8), 0, 0)
            addView(notificationButton)
            addView(View(context), LinearLayout.LayoutParams(0, 0, 1f))
            addView(textButton("Settings") { openSettings() })
        }

        if (atTop) {
            sheet.addView(header)
            sheet.addView(list)
            sheet.addView(emptyText)
            sheet.addView(footer)
            sheet.addView(handle)
        } else {
            sheet.addView(handle)
            sheet.addView(header)
            sheet.addView(list)
            sheet.addView(emptyText)
            sheet.addView(footer)
        }
        applySurfaces()
        return root
    }

    private fun buildRow(app: ActiveApps.App): Row {
        val pkg = app.pkg
        val name = labels.label(pkg)
        val itemBackground = Expressive.shape(palette.surfaceContainerHighest, dp(ITEM_RADIUS_DP).toFloat())
        // Two lines. On top: the app, then mute, its state and its level, which is also the
        // button that resets it. Below: - and + with the slider between them and nothing else,
        // so the slider is as long as the item allows. The buttons' 48dp touch areas reach into
        // the item's padding, which is narrow for that.
        val item = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = itemBackground
            setPaddingRelative(dp(8), dp(2), dp(6), dp(4))
        }

        val top = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            // The icon's edge over the - button's, 4dp into its touch area.
            setPaddingRelative(dp(4), 0, 0, 0)
        }
        top.addView(ImageView(context).apply {
            setImageDrawable(runCatching { context.packageManager.getApplicationIcon(pkg) }.getOrNull())
            importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
        }, LinearLayout.LayoutParams(dp(32), dp(32)).apply { marginEnd = dp(12) })
        top.addView(TextView(context).apply {
            text = name
            // Two lines if it takes them: with four buttons beside it, "YouTube Music" has no
            // room on one, and half a name is worse than a name on two lines. Set smaller on a
            // narrow screen, where a line wouldn't hold "YouTube" either.
            style(if (roomy) Expressive.Type.TITLE else Expressive.Type.LABEL, palette.onSurface)
            maxLines = 2
            setLineSpacing(0f, 0.9f)
            ellipsize = TextUtils.TruncateAt.END
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        val state = TextView(context).apply {
            style(Expressive.Type.LABEL_SMALL, palette.onSurfaceVariant)
            setPadding(dp(10), dp(4), dp(10), dp(4))
            // A long state ("Muted by Android", large text) gives way before it pushes the
            // level off the item's edge: the name shrinks first, then this.
            isSingleLine = true
            ellipsize = TextUtils.TruncateAt.END
            maxWidth = (context.resources.displayMetrics.widthPixels * STATE_MAX_SCREEN_FRACTION).toInt()
            gravity = Gravity.CENTER
        }

        val bottom = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        // Mute and the level look like what they are, buttons: filled like - and +.
        val muteBackground = Expressive.shape(palette.secondaryContainer, dp(20).toFloat())
        val mute = ImageButton(context).apply {
            background = roundButtonArea(Expressive.ripple(muteBackground, Palette.alpha(palette.onSecondaryContainer, 0.12f)))
            morphOnPress(this, muteBackground)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener {
                config.toggleMute(pkg)
                Haptics.play(it, if (config.level(pkg) == 0) Haptics.Feel.OFF else Haptics.Feel.ON)
                levelChanged(pkg)
            }
        }
        // Music balance for this app: on, it is a background app, held under whatever else plays.
        val balanceBackground = Expressive.shape(palette.secondaryContainer, dp(20).toFloat())
        val balance = ImageButton(context).apply {
            setImageResource(R.drawable.ic_balance)
            background = roundButtonArea(Expressive.ripple(balanceBackground, Palette.alpha(palette.onSecondaryContainer, 0.12f)))
            morphOnPress(this, balanceBackground)
            scaleType = ImageView.ScaleType.CENTER
            setOnClickListener { toggleBalance(pkg, it) }
        }
        // Mute, balance, the state, the level: what changes how the app is heard, side by side.
        // The two round ones a little closer than a full touch width: the line is a full one.
        top.addView(mute, LinearLayout.LayoutParams(dp(ROUND_CELL_DP), dp(TOUCH_DP)))
        top.addView(balance, LinearLayout.LayoutParams(dp(ROUND_CELL_DP), dp(TOUCH_DP)))
        top.addView(state, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            .apply { marginStart = dp(4) })
        val down = stepButton(R.drawable.ic_remove, "$name quieter", pkg, up = false)
        bottom.addView(down)
        val slider = ExpressiveSlider(context, palette).apply {
            max = config.maxPercent
            detent = if (max > 100) 100 else null
            step = config.volumeStep
            contentDescription = "$name volume"
            // TalkBack reads what the label shows: "Muted" at 0, and 100% as 100% with boost on.
            describe = { MixerNotification.percentText(it) }
            setPadding(dp(2), 0, dp(2), 0)
        }
        bottom.addView(slider, LinearLayout.LayoutParams(0, dp(TOUCH_DP), 1f))
        val up = stepButton(R.drawable.ic_add, "$name louder", pkg, up = true)
        bottom.addView(up)
        val percentBackground = Expressive.shape(palette.secondaryContainer, dp(20).toFloat())
        val percent = TextView(context).apply {
            style(Expressive.Type.LABEL, palette.onSecondaryContainer)
            gravity = Gravity.CENTER
            fontFeatureSettings = "tnum"
            background = touchArea(Expressive.ripple(percentBackground, Palette.alpha(palette.onSecondaryContainer, 0.12f)), horizontal = false)
            morphOnPress(this, percentBackground)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                val reset = AudioControlService.resetLevelByHand(context, pkg)
                Haptics.play(it, if (reset) Haptics.Feel.DONE else Haptics.Feel.TAP)
                if (reset) levelChanged(pkg)
            }
            // TalkBack reads the level shown, as a button that resets it.
            accessibilityDelegate = object : View.AccessibilityDelegate() {
                override fun onInitializeAccessibilityNodeInfo(host: View, info: AccessibilityNodeInfo) {
                    super.onInitializeAccessibilityNodeInfo(host, info)
                    info.className = Button::class.java.name
                    if (host.isEnabled) {
                        // A background app's own level goes back to 100% too, but what shows
                        // after may be where it is held.
                        val what = if (pkg in config.balancing) "reset $name" else "reset $name to 100%"
                        info.addAction(AccessibilityNodeInfo.AccessibilityAction(AccessibilityNodeInfo.ACTION_CLICK, what))
                    }
                }
            }
        }
        // A fixed width, so the state and mute beside it stay put as the digits change.
        top.addView(percent, LinearLayout.LayoutParams(dp(if (roomy) 60 else 54), dp(TOUCH_DP)).apply { marginStart = dp(if (roomy) 8 else 6) })
        item.addView(top)
        item.addView(bottom)

        val row = Row(name, item, itemBackground, state, bottom, slider, percent, mute, muteBackground, balance, balanceBackground, down, up)
        showBalance(row, pkg)
        // Playing: pauses the app. Paused or stopped: has it play. Only a button while the app
        // has a media session to do that through (see showState).
        state.setOnClickListener {
            val play = !row.playing
            Haptics.play(it, if (play) Haptics.Feel.ON else Haptics.Feel.OFF)
            AudioControlService.instance?.setPlaying(pkg, play)
            row.expected = if (play) ActiveApps.State.PLAYING else ActiveApps.State.PAUSED
            row.expectedUntil = SystemClock.uptimeMillis() + EXPECTED_STATE_MS
            render()
        }
        state.isClickable = false
        showState(row, app)
        showLevel(row, level(pkg))
        showEnabled(row, !app.muted)
        slider.listener = object : ExpressiveSlider.Listener {
            override fun onValueChanged(value: Int, fromUser: Boolean) {
                if (fromUser) setLevel(pkg, value)
            }

            override fun onStartTracking() {
                dragging++
            }

            override fun onStopTracking() {
                dragging--
            }
        }
        rows[pkg] = row
        return row
    }

    /** Grouped list: the first and last items get the big corners, the ones between small ones. */
    private fun shapeRows() {
        val n = rowList.childCount
        val big = dp(ITEM_RADIUS_DP).toFloat()
        val small = dp(ITEM_INNER_RADIUS_DP).toFloat()
        for (i in 0 until n) {
            val row = rows.values.firstOrNull { it.item === rowList.getChildAt(i) } ?: continue
            val t = if (i == 0) big else small
            val b = if (i == n - 1) big else small
            row.itemBackground.cornerRadii = Expressive.corners(t, t, b, b)
            (row.item.layoutParams as? LinearLayout.LayoutParams)?.bottomMargin = if (i == n - 1) 0 else dp(3)
        }
    }

    /** Frosted where the phone blurs, solid where it doesn't. */
    private fun applySurfaces() {
        sheetBackground.setColor(
            if (frosted) Palette.alpha(palette.surfaceContainer, if (palette.dark) SHEET_ALPHA_DARK else SHEET_ALPHA_LIGHT)
            else palette.surfaceContainer
        )
        scrim.setBackgroundColor(if (frosted) SCRIM_FROSTED else SCRIM_SOLID)
        val item = if (frosted) Palette.alpha(palette.surfaceContainerHighest, ITEM_ALPHA) else palette.surfaceContainerHighest
        rows.values.forEach { it.itemBackground.setColor(item) }
    }

    // ------------------------------------------------------------------------------ state

    private fun render() {
        val service = AudioControlService.instance
        val apps = service?.mixerApps
        val listed = apps.orEmpty()
        val muted = listed.filter { it.muted }
        val known = config.knownMuted
        val background = listed.filter { it.pkg in config.balancing && Config.canMeasure(context) }
        // The ones Music balance has turned down right now. Not one that is muted (nothing of
        // it is heard, wherever it is held), nor one that is quiet enough at its own level.
        val turnedDown = service?.balanceLevels.orEmpty().let { held ->
            background.filter { app -> held[app.pkg].let { it != null && it < config.level(app.pkg) } }.map { labels.label(it.pkg) }.sorted()
        }
        val status = MixerStatus.text(
            grantDump = if (AudioDump.hasPermission(context)) null else Adb.grantDump(context),
            running = service != null,
            // Why the helper's own scans can't read them: only those set lastFailure.
            unreadable = if (service?.canReadPlayers == false) AudioDump.lastFailure ?: "unknown reason" else null,
            output = output(listed),
            silentOutput = service?.silentOutput == true,
            blocked = Blocked.advice(listed.filter { it.blocked }.map { labels.label(it.pkg) to it.blockReason }),
            muted = MixerStatus.muted(muted.map { labels.label(it.pkg) }, chosen = muted.all { it.pkg in known }),
            notifications = notificationsHint,
            balance = MixerStatus.balance(background.map { labels.label(it.pkg) }.sorted(), turnedDown),
            balanceTrouble = service?.balanceTrouble,
            holding = turnedDown.isNotEmpty(),
        )
        if (statusText.text.toString() != status) statusText.text = status
        if (apps == null) return
        val keys = apps.map { it.pkg }
        if (keys != shown && dragging == 0) {
            shown = keys
            rows.clear()
            rowList.removeAllViews()
            apps.forEach { rowList.addView(buildRow(it).item) }
            shapeRows()
            applySurfaces()
        } else {
            for (app in apps) {
                val row = rows[app.pkg] ?: continue
                showState(row, app)
                showBalance(row, app.pkg)
                if (dragging == 0) {
                    // Levels can change outside the panel too (the notification's - / +, and
                    // Music balance by itself); not right after a control here set one.
                    if (SystemClock.uptimeMillis() - row.setAt >= FOLLOW_MS) showLevel(row, level(app.pkg))
                    // Not while a control is held: one turned off under the finger never hears
                    // it let go, and would keep the rows from updating.
                    showEnabled(row, !app.muted)
                }
            }
        }
        emptyText.visibility = if (apps.isEmpty()) View.VISIBLE else View.GONE
    }

    /**
     * Where media plays now ("Playing on Galaxy Buds"), so earbuds taking over in the car show.
     * Android only tells apps from Android 13, and it's only worth saying while an app plays.
     */
    private fun output(apps: List<ActiveApps.App>): String? {
        if (Build.VERSION.SDK_INT < 33) return null
        if (apps.none { it.state == ActiveApps.State.PLAYING }) return null
        val outputs = runCatching { audio.getAudioDevicesForAttributes(media) }.getOrNull()
            ?.map { MixerStatus.Output(it.type, it.productName.toString()) } ?: return null
        val captured = outputs.any { it.type == AudioDeviceInfo.TYPE_REMOTE_SUBMIX }
        val inCar = captured && MainStatus.connected(AudioControlService.instance?.snapshot()?.car)
        return MixerStatus.output(outputs, Build.MODEL, androidAuto = inCar)
    }

    /** The level [pkg] plays at: where Music balance holds it, or its own. */
    private fun level(pkg: String): Int = AudioControlService.shownLevel(config, pkg)

    /**
     * A control asks for [percent] for [pkg]. Returns whether that is a change. A background
     * app's level goes through the helper (see AudioControlService.setLevelByHand), so what
     * shows meanwhile is what was asked for.
     */
    private fun setLevel(pkg: String, percent: Int): Boolean {
        val row = rows[pkg]
        if (pkg !in config.balancing) {
            if (!config.setLevel(pkg, percent)) return false
            levelChanged(pkg)
            return true
        }
        val shown = row?.shownLevel?.takeIf { it >= 0 }
        if (!AudioControlService.setLevelByHand(context, pkg, percent, shown)) return false
        if (row != null) {
            row.setAt = SystemClock.uptimeMillis()
            showLevel(row, percent.coerceIn(0, config.maxPercent))
        }
        lookSoon()
        return true
    }

    /** After a control changed [pkg]'s level: apply it, and show what's in effect now. */
    private fun levelChanged(pkg: String) {
        AudioControlService.volumesChanged(context)
        val row = rows[pkg] ?: return
        if (pkg in config.balancing) {
            // Where it is held now is the helper's to say, in a moment.
            lookSoon()
            if (level(pkg) == 0 || row.shownLevel == 0) showLevel(row, level(pkg))
        } else {
            showLevel(row, config.level(pkg))
        }
    }

    private fun lookSoon() {
        main.removeCallbacks(lookAgain)
        main.postDelayed(lookAgain, FOLLOW_MS)
    }

    /**
     * The - / + beside each slider: one step (Settings, 1% by default), like the notification's.
     * [button] gives the feel of it: a step, or a refusal when the level is at that end already.
     */
    private fun nudge(pkg: String, up: Boolean, button: View) {
        val from = rows[pkg]?.shownLevel?.takeIf { it >= 0 } ?: level(pkg)
        val moved = setLevel(pkg, AppVolumes.stepPercent(from, up, config.maxPercent, config.volumeStep))
        Haptics.play(button, if (moved) Haptics.Feel.STEP else Haptics.Feel.REFUSED)
    }

    private fun showLevel(row: Row, percent: Int) {
        row.slider.setValue(percent)
        if (percent == row.shownLevel) return
        row.shownLevel = percent
        row.percent.text = MixerNotification.percentText(percent)
        val muted = percent == 0
        row.mute.setImageResource(if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up)
        row.mute.imageTintList = ColorStateList.valueOf(if (muted) palette.onPrimaryContainer else palette.onSecondaryContainer)
        row.muteBackground.setColor(if (muted) palette.primaryContainer else palette.secondaryContainer)
        row.mute.contentDescription = if (muted) "Unmute ${row.name}" else "Mute ${row.name}"
    }

    /** Android mutes the app, so its level can't be heard: its controls are greyed out and off. */
    private fun showEnabled(row: Row, enabled: Boolean) {
        if (row.enabled == enabled) return
        row.enabled = enabled
        for (control in listOf(row.mute, row.balance, row.down, row.slider, row.up, row.percent)) control.isEnabled = enabled
        val alpha = if (enabled) 1f else DISABLED_ALPHA
        row.controls.alpha = alpha
        row.percent.alpha = alpha
        // Muted by Android: this app's own mute and balance have nothing to say, and the name needs the room.
        row.mute.visibility = if (enabled) View.VISIBLE else View.GONE
        row.balance.visibility = if (enabled) View.VISIBLE else View.GONE
    }

    /**
     * The balance button. Lit, the app is a background app: Music balance holds it under
     * whatever else plays, and its slider then shows where.
     */
    private fun showBalance(row: Row, pkg: String) {
        val on = pkg in config.balancing && Config.canMeasure(context)
        // Muted, nothing of it is heard, wherever it is held; held at its own level, it isn't
        // turned down.
        val under = on && AudioControlService.instance?.balanceLevels?.get(pkg).let { it != null && it < config.level(pkg) }
        val said = when {
            !on -> "Music balance for ${row.name}, off"
            under -> "Music balance for ${row.name}, on, holding it under what else plays"
            else -> "Music balance for ${row.name}, on"
        }
        if (said != row.balanceSaid) {
            row.balanceSaid = said
            row.balance.contentDescription = said
        }
        if (on == row.balanced) return
        row.balanced = on
        // The icon is the same on and off, so the colour has to say it: the full accent, which
        // nothing else on the line has.
        row.balance.imageTintList = ColorStateList.valueOf(if (on) palette.onPrimary else palette.onSecondaryContainer)
        row.balanceBackground.setColor(if (on) palette.primary else palette.secondaryContainer)
    }

    /**
     * The balance button: makes [pkg] a background app, or an ordinary one again. The first time
     * Android has to be asked for the permission to measure sound, which only the app's own
     * screen can do: it opens for that, with this app in mind.
     */
    private fun toggleBalance(pkg: String, button: View) {
        val on = !(pkg in config.balancing && Config.canMeasure(context))
        if (on && !Config.canMeasure(context)) {
            Haptics.play(button, Haptics.Feel.TAP)
            config.requestBalance(pkg, System.currentTimeMillis())
            host.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            close()
            return
        }
        config.setBalanced(pkg, on)
        Haptics.play(button, if (on) Haptics.Feel.ON else Haptics.Feel.OFF)
        AudioControlService.volumesChanged(context)
        rows[pkg]?.let { showBalance(it, pkg) }
        render()
        lookSoon()
    }

    /**
     * The app's state, which is also the button that pauses it and plays it again where the app
     * has a media session for that (media control granted): then it looks like a button, filled
     * and as tall as the others. Without one, and for "Muted by Android" and "Can't adjust",
     * which say something else, it stays the small label it was.
     */
    private fun showState(row: Row, app: ActiveApps.App) {
        // What a tap just asked for stands until the app has followed, or has had its time.
        if (row.expected == app.state || SystemClock.uptimeMillis() >= row.expectedUntil) row.expected = null
        val state = row.expected ?: app.state
        val button = app.controllable && !app.muted && !app.blocked
        val quiet = if (button) palette.onSecondaryContainer to palette.secondaryContainer else palette.onSurfaceVariant to Color.TRANSPARENT
        val (label, fg, bg) = when {
            // Not just "Muted": the percentage says that at 0%, which is the app's own level.
            app.muted -> Triple("Muted by Android", palette.onTertiaryContainer, palette.tertiaryContainer)
            app.blocked -> Triple("Can't adjust", palette.onErrorContainer, palette.errorContainer)
            state == ActiveApps.State.PLAYING -> Triple("Playing", palette.onPrimaryContainer, palette.primaryContainer)
            state == ActiveApps.State.PAUSED -> Triple("Paused", quiet.first, quiet.second)
            else -> Triple("Stopped", quiet.first, quiet.second)
        }
        row.playing = state == ActiveApps.State.PLAYING
        val shown = "$label/$button"
        if (shown == row.shownState) return
        row.shownState = shown
        row.state.text = label
        row.state.setTextColor(fg)
        row.state.isClickable = button
        row.state.isFocusable = button
        if (button) {
            val shape = Expressive.shape(bg, dp(16).toFloat())
            val inset = dp((TOUCH_DP - STATE_BUTTON_DP) / 2)
            row.state.background = InsetDrawable(Expressive.ripple(shape, Palette.alpha(fg, 0.12f)), 0, inset, 0, inset)
            row.state.style(if (roomy) Expressive.Type.LABEL else Expressive.Type.LABEL_SMALL, fg)
            row.state.minHeight = dp(TOUCH_DP)
            val side = dp(if (roomy) 13 else 10)
            row.state.setPadding(side, 0, side, 0) // after the background, which brings padding of its own
            row.state.contentDescription = if (row.playing) "Playing. Pause ${row.name}" else "$label. Play ${row.name}"
        } else {
            row.state.background = Expressive.shape(bg, dp(12).toFloat())
            row.state.style(Expressive.Type.LABEL_SMALL, fg)
            row.state.minHeight = 0
            row.state.setPadding(dp(10), dp(4), dp(10), dp(4))
            row.state.contentDescription = null
        }
    }

    /** The expressive press of - and +, for the other round buttons: [shape]'s corners tighten while [view] is held. */
    @SuppressLint("ClickableViewAccessibility")
    private fun morphOnPress(view: View, shape: GradientDrawable) {
        val morph = Expressive.PressMorph(shape, dp(20).toFloat(), dp(10).toFloat())
        view.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> morph.press()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> morph.release()
            }
            false
        }
    }

    // ------------------------------------------------------------------------------ actions

    private fun openSettings() {
        host.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        close()
    }

    /** Where the sheet sits off screen: above it (top panel) or below it (bottom panel). */
    private fun offscreen(): Float = if (atTop) -sheet.height.toFloat() else sheet.height.toFloat()

    private fun animateIn() {
        sheet.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                sheet.viewTreeObserver.removeOnPreDrawListener(this)
                sheet.translationY = offscreen()
                sheet.animate().translationY(0f).setDuration(ANIM_IN_MS)
                    .setInterpolator(Expressive.Spring(dampingRatio = 0.82f, stiffness = 420f, durationMs = ANIM_IN_MS))
                    .start()
                scrim.animate().alpha(1f).setDuration(SCRIM_MS).start()
                return true
            }
        })
    }

    /** Slides the sheet away, then asks the host to take the panel down. Back, the scrim and a swipe end here. */
    fun close() {
        if (closing) return
        closing = true
        scrim.animate().alpha(0f).setDuration(ANIM_OUT_MS).start()
        animateBlur(0, ANIM_OUT_MS)
        sheet.animate().translationY(offscreen()).setDuration(ANIM_OUT_MS)
            .setInterpolator(EMPHASIZED_ACCELERATE).withEndAction { host.dismiss() }.start()
    }

    /** Ramps the blur behind the window to [target] px. */
    private fun animateBlur(target: Int, duration: Long) {
        blurAnimator?.cancel()
        if (Build.VERSION.SDK_INT < 31) return
        blurAnimator = ValueAnimator.ofInt(blurRadius, target).apply {
            this.duration = duration
            addUpdateListener {
                val radius = it.animatedValue as Int
                if (radius != blurRadius) {
                    blurRadius = radius
                    Expressive.Blur.behind(window, radius)
                }
            }
            start()
        }
    }

    /**
     * Drag the sheet's handle or heading towards its edge to close it, or let go to settle back.
     * The finger feels the point past which letting go closes it, both ways.
     */
    private inner class SheetDrag : View.OnTouchListener {
        private val slop = ViewConfiguration.get(context).scaledTouchSlop
        private var startY = 0f
        private var tracking = false
        private var past = false
        private var velocity: VelocityTracker? = null

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            if (closing) return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    startY = e.rawY
                    tracking = false
                    past = false
                    velocity?.recycle()
                    velocity = VelocityTracker.obtain().also { it.addMovement(e) }
                }
                MotionEvent.ACTION_MOVE -> {
                    velocity?.addMovement(e)
                    val toward = towardEdge(e.rawY - startY)
                    if (!tracking && toward > slop) tracking = true
                    if (tracking) {
                        // Towards the edge it follows the finger; the other way it resists.
                        val offset = if (toward >= 0) toward else toward * 0.15f
                        sheet.translationY = if (atTop) -offset else offset
                        scrim.alpha = (1f - toward.coerceAtLeast(0f) / sheet.height * 0.8f).coerceIn(0f, 1f)
                        val nowPast = toward > sheet.height * DISMISS_FRACTION
                        if (nowPast != past) {
                            past = nowPast
                            Haptics.play(sheet, if (nowPast) Haptics.Feel.PAST else Haptics.Feel.BACK)
                        }
                    }
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    velocity?.addMovement(e)
                    velocity?.computeCurrentVelocity(1000)
                    val fling = towardEdge(velocity?.yVelocity ?: 0f)
                    velocity?.recycle()
                    velocity = null
                    val toward = towardEdge(e.rawY - startY)
                    if (tracking && (toward > sheet.height * DISMISS_FRACTION || fling > dp(FLING_DP_PER_S))) {
                        // Past the point, the finger has felt it already.
                        if (!past) Haptics.play(sheet, Haptics.Feel.FLUNG)
                        close()
                    } else if (tracking) {
                        sheet.animate().translationY(0f).setDuration(SETTLE_MS)
                            .setInterpolator(Expressive.Spring(dampingRatio = 0.7f, stiffness = 600f, durationMs = SETTLE_MS)).start()
                        scrim.animate().alpha(1f).setDuration(SETTLE_MS).start()
                    } else if (e.actionMasked == MotionEvent.ACTION_UP) {
                        v.performClick()
                    }
                    tracking = false
                }
            }
            return true
        }

        /** Distance or speed towards the sheet's own edge (up for the top panel). */
        private fun towardEdge(dy: Float) = if (atTop) -dy else dy
    }

    // ------------------------------------------------------------------------------ helpers

    /**
     * Round tonal - / + button whose corners tighten while held. A tap moves one step; held for
     * [HOLD_DELAY_MS] it keeps going by [HOLD_PERCENT] every [HOLD_REPEAT_MS] until let go: a
     * heavier press as it starts to run, a notch for every step, a stop at the end, then nothing.
     */
    private fun stepButton(icon: Int, description: String, pkg: String, up: Boolean) = ImageButton(context).apply {
        setImageResource(icon)
        imageTintList = ColorStateList.valueOf(palette.onSecondaryContainer)
        val shape = Expressive.shape(palette.secondaryContainer, dp(20).toFloat())
        val morph = Expressive.PressMorph(shape, dp(20).toFloat(), dp(10).toFloat())
        background = touchArea(Expressive.ripple(shape, Palette.alpha(palette.onSecondaryContainer, 0.12f)))
        scaleType = ImageView.ScaleType.CENTER
        contentDescription = description
        var held = false
        val repeat = object : Runnable {
            override fun run() {
                val starting = !held
                held = true
                // Nothing is saved at either end, so holding + at 100% keeps a saved boost.
                val from = rows[pkg]?.shownLevel?.takeIf { it >= 0 } ?: level(pkg)
                val moved = setLevel(pkg, from + if (up) HOLD_PERCENT else -HOLD_PERCENT)
                val reached = rows[pkg]?.shownLevel ?: level(pkg)
                val feel = when {
                    starting -> if (moved) Haptics.Feel.HELD else Haptics.Feel.REFUSED
                    !moved -> null
                    reached == 0 || reached == config.maxPercent -> Haptics.Feel.STOP
                    else -> Haptics.Feel.NOTCH
                }
                if (feel != null) Haptics.play(this@apply, feel)
                main.postDelayed(this, HOLD_REPEAT_MS)
            }
        }
        setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    held = false
                    dragging++ // keep the rows (and this button) in place while it's down
                    morph.press()
                    main.postDelayed(repeat, HOLD_DELAY_MS)
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(repeat)
                    morph.release()
                    dragging--
                }
            }
            false // the button still draws its ripple and gets the tap
        }
        setOnClickListener { if (!held) nudge(pkg, up, it) }
        layoutParams = LinearLayout.LayoutParams(dp(TOUCH_DP), dp(TOUCH_DP))
    }

    private fun textButton(label: String, onClick: () -> Unit) = TextView(context).apply {
        text = label
        style(Expressive.Type.LABEL, palette.primary)
        gravity = Gravity.CENTER
        minHeight = dp(TOUCH_DP)
        background = touchArea(Expressive.ripple(null, Palette.alpha(palette.primary, 0.12f),
            Expressive.shape(Color.WHITE, dp(20).toFloat())), horizontal = false)
        setPadding(dp(16), 0, dp(16), 0) // after the background, which brings padding of its own
        isClickable = true
        isFocusable = true
        setOnClickListener {
            Haptics.play(it, Haptics.Feel.TAP)
            onClick()
        }
    }

    /**
     * [drawable] drawn 40dp tall (and wide, if [horizontal]) inside a 48dp touch area: buttons
     * keep their look while meeting Android's minimum touch target.
     */
    private fun touchArea(drawable: Drawable, horizontal: Boolean = true): Drawable {
        val inset = dp((TOUCH_DP - VISUAL_DP) / 2)
        return InsetDrawable(drawable, if (horizontal) inset else 0, inset, if (horizontal) inset else 0, inset)
    }

    /** The same for the round buttons of a row's top line, which stand [ROUND_CELL_DP] apart. */
    private fun roundButtonArea(drawable: Drawable): Drawable {
        val side = dp((ROUND_CELL_DP - VISUAL_DP) / 2)
        val inset = dp((TOUCH_DP - VISUAL_DP) / 2)
        return InsetDrawable(drawable, side, inset, side, inset)
    }

    /**
     * Whether the screen is wide enough for the row's top line at full size (most phones held
     * upright are). On a narrower one the state and the level are set a little smaller, so that
     * the app's name keeps some room.
     */
    private val roomy by lazy { context.resources.configuration.screenWidthDp >= ROOMY_SCREEN_DP }

    private fun dp(v: Int) = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), context.resources.displayMetrics).toInt()

    /** Wraps its content up to [maxHeight], then scrolls. */
    private class MaxHeightScrollView(context: Context, private val maxHeight: Int) : ScrollView(context) {
        override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
            super.onMeasure(widthMeasureSpec, MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST))
        }
    }

    companion object {
        private const val POLL_MS = 1_000L

        /** While Music balance holds an app, whose level then moves by itself. */
        private const val POLL_HELD_MS = 300L

        /** How long the helper is given to follow a control before the panel shows what it says. */
        private const val FOLLOW_MS = 400L
        private const val ANIM_IN_MS = 520L
        private const val ANIM_OUT_MS = 200L
        private const val SCRIM_MS = 240L
        private const val SETTLE_MS = 380L
        private const val BLUR_IN_MS = 260L
        private const val BLUR_DP = 28
        private const val HOLD_DELAY_MS = 2_000L
        private const val HOLD_REPEAT_MS = 500L
        private const val HOLD_PERCENT = 1
        private const val SCRIM_FROSTED = 0x33000000
        private const val SCRIM_SOLID = 0x66000000
        private const val SHEET_ALPHA_LIGHT = 0.78f
        private const val SHEET_ALPHA_DARK = 0.82f
        private const val ITEM_ALPHA = 0.62f
        private const val SHEET_RADIUS_DP = 32
        private const val ITEM_RADIUS_DP = 24
        private const val ITEM_INNER_RADIUS_DP = 6
        private const val WIDE_SCREEN_DP = 600
        private const val SHEET_MAX_WIDTH_DP = 560
        private const val SHEET_PADDING_DP = 12
        private const val LIST_MAX_SCREEN_FRACTION = 0.6f
        private const val DISMISS_FRACTION = 0.25f

        /** How tall the state is drawn while it's a button (in the usual touch height), and how long a tap's wish stands. */
        /** How wide the round buttons on a row's top line stand: their 40dp and a little air. */
        private const val ROUND_CELL_DP = 44
        private const val ROOMY_SCREEN_DP = 400
        private const val STATE_BUTTON_DP = 32
        private const val EXPECTED_STATE_MS = 2_500L

        /** The most of the screen's width an app's state takes on its item's top line. */
        private const val STATE_MAX_SCREEN_FRACTION = 0.34f
        private const val FLING_DP_PER_S = 900

        /** Android's minimum touch target, and how big the round buttons are drawn inside it. */
        private const val TOUCH_DP = 48
        private const val VISUAL_DP = 40

        /** Material's opacity for disabled content. */
        private const val DISABLED_ALPHA = 0.38f
        private val EMPHASIZED_ACCELERATE = PathInterpolator(0.3f, 0f, 0.8f, 0.15f)
    }
}
