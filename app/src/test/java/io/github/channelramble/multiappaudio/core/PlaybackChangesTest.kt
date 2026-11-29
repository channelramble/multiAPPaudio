package io.github.channelramble.multiappaudio.core

import android.media.AudioAttributes
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Change.HIDDEN
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Change.MEDIA
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Change.NONE
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Change.OTHER
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Change.QUIET
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Companion.QUIET_MS
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Companion.keyOf
import io.github.channelramble.multiappaudio.core.PlaybackChanges.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackChangesTest {

    private val changes = PlaybackChanges()

    /** elapsedRealtime. */
    private var now = 1_000_000L

    private fun after(ms: Long) {
        now += ms
    }

    private fun update(vararg players: Player) = changes.update(players.toList(), now)

    private fun media(id: String) = Player(id, AudioAttributes.USAGE_MEDIA)
    private fun notification(id: String) = Player(id, AudioAttributes.USAGE_NOTIFICATION)
    private fun navigation(id: String) = Player(id, AudioAttributes.USAGE_ASSISTANCE_NAVIGATION_GUIDANCE)

    @Test
    fun aNotificationSoundOverMusicIsWorthOneLookAtMost() {
        assertEquals(MEDIA, update(media("999")))
        after(10_000)
        // The seven callbacks of one notification sound, as `dumpsys audio` logged them on the razr.
        assertEquals("new attributes, before it starts", HIDDEN, update(media("999")))
        after(541)
        assertEquals("started", QUIET, update(media("999"), notification("1039")))
        after(141)
        assertEquals("muted", NONE, update(media("999"), notification("1039")))
        after(1)
        assertEquals("format", NONE, update(media("999"), notification("1039")))
        after(7)
        assertEquals("device", NONE, update(media("999"), notification("1039")))
        after(2_560)
        assertEquals("stopped", QUIET, update(media("999")))
        after(2)
        assertEquals("released", NONE, update(media("999")))
    }

    @Test
    fun aMediaPlayerStartingOrStoppingIsWorthTheBurst() {
        assertEquals(MEDIA, update(media("1")))
        after(180_000)
        // A track change: the old player stops, the next one starts.
        assertEquals(MEDIA, update())
        after(20)
        assertEquals(MEDIA, update(media("2")))
        // Its own reports after that (mute, format, route) show nothing new.
        after(150)
        assertEquals(NONE, update(media("2")))
    }

    @Test
    fun gamesAndPlayersThatDontSayCountAsMedia() {
        assertEquals(MEDIA, update(Player("5", AudioAttributes.USAGE_GAME)))
        after(100)
        assertEquals(MEDIA, update(Player("5", AudioAttributes.USAGE_GAME), Player("6", AudioAttributes.USAGE_UNKNOWN)))
    }

    @Test
    fun aNavigationPromptIsWorthALook() {
        assertEquals(OTHER, update(navigation("7")))
        after(3_000)
        assertEquals(OTHER, update())
    }

    @Test
    fun alarmsRingtonesAndUiSoundsAreQuiet() {
        for (usage in listOf(
            AudioAttributes.USAGE_ALARM, AudioAttributes.USAGE_NOTIFICATION_RINGTONE,
            AudioAttributes.USAGE_NOTIFICATION_EVENT, AudioAttributes.USAGE_ASSISTANCE_SONIFICATION,
        )) {
            after(5_000)
            assertEquals("usage $usage", QUIET, update(Player("8", usage)))
            after(5_000)
            assertEquals("usage $usage", QUIET, update())
        }
    }

    @Test
    fun saysWhenAQuietSoundStartsButNotWhenItStops() {
        update(media("1"))
        assertFalse(changes.quietStarted)
        after(5_000)
        // An alarm on the same app's session: worth a look while that session has a level.
        assertEquals(QUIET, update(media("1"), Player("2", AudioAttributes.USAGE_ALARM)))
        assertTrue(changes.quietStarted)
        after(100)
        assertEquals(NONE, update(media("1"), Player("2", AudioAttributes.USAGE_ALARM)))
        assertFalse("its own follow-ups", changes.quietStarted)
        after(30_000)
        assertEquals(QUIET, update(media("1")))
        assertFalse("it stopping", changes.quietStarted)
    }

    @Test
    fun aMediaChangeCountsEvenWithAQuietOne() {
        assertEquals(MEDIA, update(media("1"), notification("2")))
    }

    @Test
    fun aPlayerSwitchingToANotificationUsageLeavesTheMedia() {
        assertEquals(MEDIA, update(media("3")))
        after(100)
        assertEquals(MEDIA, update(notification("3")))
    }

    @Test
    fun onlyAQuietSpellMakesAnInvisibleChangeWorthALook() {
        assertEquals(MEDIA, update(media("1")))
        after(QUIET_MS - 1)
        assertEquals(NONE, update(media("1")))
        after(QUIET_MS - 1)
        assertEquals("each call starts the spell again", NONE, update(media("1")))
        after(QUIET_MS)
        assertEquals(HIDDEN, update(media("1")))
    }

    @Test
    fun playingLeavesNotificationSoundsOut() {
        update(notification("1"))
        assertFalse(changes.playing)
        update(notification("1"), navigation("2"))
        assertTrue(changes.playing)
        update(media("3"))
        assertTrue(changes.playing)
        update()
        assertFalse(changes.playing)
    }

    @Test
    fun afterAResetTheFirstCallIsComparedWithWhatPlayedThen() {
        update(media("1"))
        changes.reset(listOf(media("2")))
        assertTrue(changes.playing)
        assertEquals(HIDDEN, update(media("2")))
        after(10)
        assertEquals(MEDIA, update(media("2"), media("4")))
    }

    @Test
    fun theKeyIsThePlayerIdAlone() {
        // How Android 16 prints a player handed to an app (owner, type and session stripped).
        val line = "AudioPlaybackConfiguration piid:999 deviceIds:[3] type:unknown u/pid:-1/-1 state:started " +
            "attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_UNKNOWN flags=0xA00 tags= bundle=null " +
            "sessionId:0 mutedState:none  FormatInfo{isSpatialized=false, channelMask=0x3, sampleRate=44100}"
        assertEquals("999", keyOf(line))
        // Rerouted and muted, it's still the same player.
        assertEquals("999", keyOf(line.replace("deviceIds:[3]", "deviceIds:[5]").replace("mutedState:none", "mutedState:streamVolume ")))
        // Android 15 and older print "deviceId:3".
        assertEquals("71", keyOf("AudioPlaybackConfiguration piid:71 deviceId:3 type:unknown u/pid:-1/-1 state:started"))
        assertEquals("no id: the whole text", "something else", keyOf("something else"))
    }
}
