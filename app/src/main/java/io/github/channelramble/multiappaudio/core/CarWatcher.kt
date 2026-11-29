package io.github.channelramble.multiappaudio.core

import android.app.UiModeManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.net.Uri
import android.os.Handler
import android.os.SystemClock
import kotlin.concurrent.thread

/**
 * Tracks whether Android Auto is connected, without any special permission.
 *
 * Signal: Android Auto's public car-connection provider, the same one androidx.car.app's
 * `CarConnection` reads (`content://androidx.car.app.connection`, column `CarConnectionState`,
 * 2 = projection). Android Auto 18.1 sends `CAR_CONNECTION_UPDATED` each time projection starts or
 * ends and when the provider's process dies under it, so the provider is read once at [start] and
 * again after each broadcast, never on a timer while nothing is connected. A read can have to start
 * that provider's process, which takes a while, so reads run on their own thread, one at a time,
 * at most one per [MIN_GAP_MS]. Rules, each from a failure it prevents:
 *
 * * A read that fails keeps the last known state: a hiccup in Android Auto mustn't drop the car.
 * * Each broadcast is followed by a second read [SECOND_LOOK_MS] later. Android Auto sends it right
 *   after a one-way call that tells its provider, which may not have landed when the first read
 *   arrives.
 * * "Not connected" while connected needs two reads in a row: right after its process restarts,
 *   the provider says "not connected" until Android Auto has told it again.
 * * While connected it reads every [POLL_MS], so a disconnect without a broadcast (Android Auto
 *   crashing with the cable out) is noticed.
 *
 * Car mode counts as connected too ([isConnected]), and [isProjecting] tells the two apart for
 * what must only happen with Android Auto itself. Android Auto doesn't turn car mode on any more
 * (18.1 only does below Android 12, which this app doesn't run on), so it is on only when the user
 * or a car dock or launcher app asks for it. That makes it the way to try the focus helper without
 * a car (`adb shell cmd uimode car yes`), and keeping it is safe for the helper: it only asks for
 * focus while no other app plays or holds it, so it interrupts nobody, and Android Auto starting
 * meanwhile is a new connection for it all the same ([onChange] reports it).
 */
class CarWatcher(
    private val platform: Platform,
    private val log: EventLog,
    /** Called with [isConnected] whenever it or [isProjecting] changes, on the platform's thread. */
    private val onChange: (connected: Boolean) -> Unit,
) {
    /** For the service: reads through [context]; everything else runs on [handler]'s thread. */
    constructor(context: Context, handler: Handler, log: EventLog, onChange: (connected: Boolean) -> Unit) :
        this(AndroidPlatform(context, handler, log), log, onChange)

    /** The Android side, apart so the decisions can be tested. Everything is called on one thread. */
    interface Platform {
        /** elapsedRealtime. */
        fun now(): Long

        fun schedule(task: Runnable, delayMs: Long)

        fun cancel(task: Runnable)

        /** Passes the action of each car broadcast to [onBroadcast], on the same thread. */
        fun listen(onBroadcast: (action: String) -> Unit)

        fun stopListening()

        fun carMode(): Boolean

        /** Reads Android Auto's provider on another thread, then hands the reading to [done] on this one. */
        fun read(done: (Reading) -> Unit)
    }

    /** What Android Auto's provider said: its `CarConnectionState`, or null and why it couldn't be read. */
    class Reading(val state: Int?, val failure: String? = null)

    private var started = false
    private var projection = false
    private var carMode = false

    /** Android Auto, or car mode, is on (see the class comment). */
    val isConnected: Boolean get() = projection || carMode

    /** Android Auto itself says it is connected, car mode aside. */
    val isProjecting: Boolean get() = projection

    /** Whether it is watching at all (see [start]). */
    val isRunning: Boolean get() = started

    /**
     * Android Auto has said once that it isn't connected, and the next read decides (see the class
     * comment): most likely the phone is leaving the car, though it still counts as connected.
     */
    val isDoubting: Boolean get() = doubting

    val description: String
        get() = when {
            projection -> "Android Auto connected"
            carMode -> "car mode"
            else -> "not connected"
        }

    private var reading = false
    private var readId = 0
    private var readStartedAt = 0L
    private var lastReadAt = Long.MIN_VALUE / 2

    /** Why to read again once the read on its way has answered. */
    private var readAgain: String? = null

    /** A read put off by [MIN_GAP_MS] or a retry, and when it is due. */
    private var laterReason: String? = null
    private var laterAt = 0L

    /** One "not connected" has been read while connected; the next one counts. */
    private var doubting = false
    private var failures = 0
    private var lastFailure: String? = null

    private val later = Runnable {
        log.guard("car") {
            val reason = laterReason ?: return@guard
            laterReason = null
            refresh(reason)
        }
    }

    private val secondLook = Runnable { log.guard("car") { refresh("second look") } }

    private val poll = object : Runnable {
        override fun run() {
            log.guard("car poll") { refresh("check") }
            if (projection) platform.schedule(this, POLL_MS)
        }
    }

    fun start() {
        if (started) return
        started = true
        platform.listen { action -> onBroadcast(action) }
        update(newProjection = false, newCarMode = platform.carMode(), reason = "start")
        refresh("start")
    }

    fun stop() {
        if (!started) return
        started = false
        platform.stopListening()
        platform.cancel(later)
        platform.cancel(secondLook)
        platform.cancel(poll)
        readId++ // an answer still on its way is dropped
        reading = false
        readAgain = null
        laterReason = null
        doubting = false
        failures = 0
        lastFailure = null
        projection = false
        carMode = false
    }

    private fun onBroadcast(action: String) {
        if (!started) return
        if (action == ACTION_CAR_CONNECTION_UPDATED) {
            refresh(action)
            platform.cancel(secondLook)
            platform.schedule(secondLook, SECOND_LOOK_MS)
        } else {
            // Car mode on or off; Android Auto's state is read too, in case it came with it.
            update(projection, platform.carMode(), action)
            refresh(action)
        }
    }

    /** Reads Android Auto's state, now or as soon as allowed. */
    private fun refresh(reason: String) {
        if (!started) return
        val now = platform.now()
        if (reading) {
            if (now - readStartedAt < READ_TIMEOUT_MS) {
                readAgain = reason
                return
            }
            // Its answer, if it ever comes, is dropped (see readId).
            log.add("car", "Android Auto hasn't answered in ${(now - readStartedAt) / 1000} s; asking again")
            reading = false
        }
        val earliest = lastReadAt + MIN_GAP_MS
        if (now < earliest) {
            readLater(reason, earliest - now)
            return
        }
        platform.cancel(later)
        laterReason = null
        reading = true
        readStartedAt = now
        lastReadAt = now
        val id = ++readId
        platform.read { r -> if (id == readId) answered(r, reason) }
    }

    private fun readLater(reason: String, delayMs: Long) {
        val at = platform.now() + delayMs
        if (laterReason != null && laterAt <= at) return // an earlier read covers it
        laterReason = reason
        laterAt = at
        platform.cancel(later)
        platform.schedule(later, delayMs)
    }

    private fun answered(r: Reading, reason: String) {
        reading = false
        val state = r.state
        if (state == null) {
            if (r.failure != lastFailure) {
                log.add("car", "can't read Android Auto's connection state (${r.failure}); still \"$description\"")
            }
            lastFailure = r.failure
            if (failures < MAX_RETRIES) readLater("retry", RETRY_MS)
            failures++
        } else {
            failures = 0
            lastFailure = null
            when {
                state == CONNECTION_TYPE_PROJECTION -> {
                    doubting = false
                    update(true, carMode, reason)
                }
                projection && !doubting -> {
                    doubting = true
                    log.add("car", "Android Auto says it isn't connected ($reason); looking again to be sure")
                    platform.cancel(secondLook)
                    platform.schedule(secondLook, SECOND_LOOK_MS)
                }
                else -> {
                    doubting = false
                    update(false, carMode, reason)
                }
            }
        }
        readAgain?.let {
            readAgain = null
            refresh(it)
        }
    }

    private fun update(newProjection: Boolean, newCarMode: Boolean, reason: String) {
        if (newProjection == projection && newCarMode == carMode) return
        val wasConnected = isConnected
        val wasProjecting = projection
        projection = newProjection
        carMode = newCarMode
        log.add("car", "$description ($reason)")
        if (projection != wasProjecting) {
            platform.cancel(poll)
            if (projection) platform.schedule(poll, POLL_MS)
        }
        // Android Auto connecting while in car mode changes nothing for isConnected, but it is news.
        if (isConnected != wasConnected || projection != wasProjecting) onChange(isConnected)
    }

    companion object {
        const val ACTION_CAR_CONNECTION_UPDATED = "androidx.car.app.connection.action.CAR_CONNECTION_UPDATED"
        const val CONNECTION_TYPE_PROJECTION = 2

        const val MIN_GAP_MS = 1_000L
        const val SECOND_LOOK_MS = 3_000L
        const val RETRY_MS = 5_000L
        const val MAX_RETRIES = 2
        const val POLL_MS = 120_000L

        /** A read that hasn't answered by then is given up on (a hung provider must not stop the watching). */
        const val READ_TIMEOUT_MS = 30_000L
    }
}

/** Reads Android Auto's provider and car mode through [context], on [handler]'s thread. */
private class AndroidPlatform(
    private val context: Context,
    private val handler: Handler,
    private val log: EventLog,
) : CarWatcher.Platform {
    private var receiver: BroadcastReceiver? = null

    override fun now() = SystemClock.elapsedRealtime()

    override fun schedule(task: Runnable, delayMs: Long) {
        handler.postDelayed(task, delayMs)
    }

    override fun cancel(task: Runnable) = handler.removeCallbacks(task)

    override fun listen(onBroadcast: (action: String) -> Unit) {
        val r = object : BroadcastReceiver() {
            // Registered with the handler, so this already runs on its thread.
            override fun onReceive(c: Context, intent: Intent) {
                log.guard("car broadcast") { intent.action?.let(onBroadcast) }
            }
        }
        val filter = IntentFilter().apply {
            addAction(CarWatcher.ACTION_CAR_CONNECTION_UPDATED)
            addAction(UiModeManager.ACTION_ENTER_CAR_MODE)
            addAction(UiModeManager.ACTION_EXIT_CAR_MODE)
        }
        context.registerReceiver(r, filter, null, handler, Context.RECEIVER_EXPORTED)
        receiver = r
    }

    override fun stopListening() {
        receiver?.let { runCatching { context.unregisterReceiver(it) } }
        receiver = null
    }

    override fun carMode() =
        context.getSystemService(UiModeManager::class.java)?.currentModeType == Configuration.UI_MODE_TYPE_CAR

    override fun read(done: (CarWatcher.Reading) -> Unit) {
        // Not on the service thread: when Android Auto's provider process isn't running, Android
        // starts it first, which can take seconds.
        thread(name = "car-state", isDaemon = true) {
            val reading = query()
            handler.post { log.guard("car state") { done(reading) } }
        }
    }

    private fun query(): CarWatcher.Reading = try {
        context.contentResolver.query(PROVIDER, arrayOf(COLUMN_STATE), null, null, null)?.use { c ->
            val column = c.getColumnIndex(COLUMN_STATE)
            if (column >= 0 && c.moveToFirst()) CarWatcher.Reading(c.getInt(column)) else CarWatcher.Reading(null, "empty answer")
        } ?: CarWatcher.Reading(null, "no answer; is Android Auto installed?")
    } catch (t: Throwable) {
        CarWatcher.Reading(null, t.javaClass.simpleName)
    }

    private companion object {
        val PROVIDER: Uri = Uri.parse("content://androidx.car.app.connection")
        const val COLUMN_STATE = "CarConnectionState"
    }
}
