package io.github.channelramble.multiappaudio.core

import io.github.channelramble.multiappaudio.core.AudioDump.FocusEvent
import io.github.channelramble.multiappaudio.core.AudioDump.FocusEvent.Kind.ABANDON
import io.github.channelramble.multiappaudio.core.AudioDump.FocusEvent.Kind.LOSS
import io.github.channelramble.multiappaudio.core.AudioDump.FocusEvent.Kind.REQUEST
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** MediaFocusControl's event log, and what it says about the car taking its audio. */
class FocusEventsTest {

    private val gearhead = ProblemReport.ANDROID_AUTO

    /** The razr's log around the Android Auto session of 11-28 at 22:41:49, as dumped then. */
    private val drive = listOf(
        "11-28 22:39:24:476 requestAudioFocus() from uid/pid 10449/4930 AA=USAGE_NOTIFICATION/CONTENT_TYPE_SONIFICATION clientId=android.media.AudioManager@d4e6150 callingPack=com.android.systemui req=3 flags=0x0 sdk=36",
        "11-28 22:39:26:351 abandonAudioFocus() from uid/pid 10449/4930 clientId=android.media.AudioManager@d4e6150 callingPack=com.android.systemui",
        "11-28 22:41:34:798 requestAudioFocus() from uid/pid 10449/4930 AA=USAGE_NOTIFICATION/CONTENT_TYPE_SONIFICATION clientId=android.media.AudioManager@6368eae callingPack=com.android.systemui req=3 flags=0x0 sdk=36",
        "11-28 22:41:38:299 abandonAudioFocus() from uid/pid 10449/4930 clientId=android.media.AudioManager@6368eae callingPack=com.android.systemui",
        "11-28 22:41:49:007 requestAudioFocus() from uid/pid 10221/13760 AA=USAGE_UNKNOWN/CONTENT_TYPE_UNKNOWN clientId=android.media.AudioManager@e1795cajio@3ea833b callingPack=com.google.android.projection.gearhead req=1 flags=0x1 sdk=37",
        "11-28 22:41:49:051 requestAudioFocus() from uid/pid 10221/13760 AA=USAGE_UNKNOWN/CONTENT_TYPE_UNKNOWN clientId=android.media.AudioManager@e1795cajio@3ea833b callingPack=com.google.android.projection.gearhead req=1 flags=0x1 sdk=37",
        "11-28 22:41:49:220 requestAudioFocus() from uid/pid 10449/4930 AA=USAGE_NOTIFICATION/CONTENT_TYPE_SONIFICATION clientId=android.media.AudioManager@7d0c6d4 callingPack=com.android.systemui req=3 flags=0x0 sdk=36",
        "11-28 22:41:51:009 focus owner: android.media.AudioManager@8c1c547aaxg@86d174 in uid: 10387 pack: com.google.android.apps.youtube.music event: dispatch: loss after fade",
        "11-28 22:41:53:587 abandonAudioFocus() from uid/pid 10449/4930 clientId=android.media.AudioManager@7d0c6d4 callingPack=com.android.systemui",
        "11-28 22:43:08:532 requestAudioFocus() from uid/pid 10221/13760 AA=USAGE_MEDIA/CONTENT_TYPE_SPEECH clientId=android.media.AudioManager@e1795cajio@3ea833b callingPack=com.google.android.projection.gearhead req=1 flags=0x1 sdk=37",
        "11-28 22:43:08:793 requestAudioFocus() from uid/pid 10367/16616 AA=USAGE_NOTIFICATION_EVENT/CONTENT_TYPE_SPEECH clientId=android.media.AudioManager@5f6afcbnge@54e8b5a callingPack=com.google.android.apps.maps req=3 flags=0x0 sdk=37",
        "11-28 22:43:11:168 abandonAudioFocus() from uid/pid 10367/16616 clientId=android.media.AudioManager@5f6afcbnge@54e8b5a callingPack=com.google.android.apps.maps",
    )

    private fun dumpOf(log: List<String>) = AudioDump.parse(
        "Audio Focus stack entries (last is top of stack):\n\nNo external focus policy\n\n" +
            "Events log: focus commands as seen by MediaFocusControl\n" + log.joinToString("\n") + "\n\nother section\n",
        AudioDump.AUDIO_SERVICE,
    )

    private fun event(line: String) = AudioDump.focusEventsOf(line).singleOrNull()

    @Test
    fun readsTheRealLog() {
        val events = dumpOf(drive).focusEvents
        assertEquals(
            listOf(
                FocusEvent(REQUEST, "com.android.systemui", false), FocusEvent(ABANDON, "com.android.systemui", false),
                FocusEvent(REQUEST, "com.android.systemui", false), FocusEvent(ABANDON, "com.android.systemui", false),
                FocusEvent(REQUEST, gearhead, true), FocusEvent(REQUEST, gearhead, true),
                FocusEvent(REQUEST, "com.android.systemui", false),
                FocusEvent(LOSS, "com.google.android.apps.youtube.music", true),
                FocusEvent(ABANDON, "com.android.systemui", false),
                FocusEvent(REQUEST, gearhead, true),
                FocusEvent(REQUEST, "com.google.android.apps.maps", false), FocusEvent(ABANDON, "com.google.android.apps.maps", false),
            ),
            events,
        )
    }

    @Test
    fun androidAutosGrabAsItConnectedTookYouTubeMusicsFocusAfterItsFade() {
        // The loss came 2 s later, after a notification's short request: still Android Auto's doing.
        val untilThen = dumpOf(drive.take(9)).focusEvents
        assertEquals(true, FocusProxy.androidAutoTookFocus(untilThen))
    }

    @Test
    fun itsGrabAsTheDriveEndedTookNothing() {
        assertEquals(false, FocusProxy.androidAutoTookFocus(dumpOf(drive).focusEvents))
    }

    @Test
    fun shortLossesGainsAndDeathsAreNotLossesForGood() {
        assertEquals(FocusEvent(LOSS, "com.spotify.music", false),
            event("11-29 00:01:59:583 focus owner: c@1 in uid: 10300 pack: com.spotify.music code: -2 event: handleLoss"))
        assertEquals(FocusEvent(LOSS, "com.spotify.music", false),
            event("11-29 00:01:59:583 focus owner: c@1 in uid: 10300 pack: com.spotify.music code: -3 event: dispatch: duck"))
        assertNull(event("11-29 00:02:14:848 focus owner: c@1 in uid: 10300 pack: com.spotify.music code: 1 event: handleGain"))
        assertNull(event("11-29 00:02:14:848 focus owner: c@1 in uid: 10300 pack: com.spotify.music event: died"))
        assertEquals(FocusEvent(LOSS, "com.spotify.music", true),
            event("11-29 00:02:14:848 focus owner: c@1 in uid: 10300 pack: com.spotify.music event: handleLoss"))
    }

    @Test
    fun theCarPickingTheRadioTakesTheHelpersFocus() {
        val events = listOf(
            FocusEvent(REQUEST, "io.github.channelramble.multiappaudio", true),
            FocusEvent(LOSS, gearhead, true),
            FocusEvent(REQUEST, gearhead, true), // "upon loss from HU": the driver picked FM
            FocusEvent(LOSS, "io.github.channelramble.multiappaudio", true),
        )
        assertEquals(true, FocusProxy.androidAutoTookFocus(events))
    }

    @Test
    fun anAppLettingGoFirstIsNotTheCarsChoice() {
        // Spotify had the car and let go; Android Auto released the car and took focus back.
        val events = listOf(
            FocusEvent(REQUEST, "com.spotify.music", true),
            FocusEvent(ABANDON, "com.spotify.music", false),
            FocusEvent(REQUEST, gearhead, true),
        )
        assertEquals(false, FocusProxy.androidAutoTookFocus(events))
    }

    @Test
    fun aLaterRequestForGoodOwnsTheLossesAfterIt() {
        val events = listOf(
            FocusEvent(REQUEST, gearhead, true),
            FocusEvent(REQUEST, "com.spotify.music", true),
            FocusEvent(LOSS, "com.google.android.apps.youtube.music", true),
        )
        assertEquals(false, FocusProxy.androidAutoTookFocus(events))
    }

    @Test
    fun unknownWithoutARequestOfAndroidAutosOrALog() {
        assertNull(FocusProxy.androidAutoTookFocus(dumpOf(drive.take(4)).focusEvents))
        assertNull(FocusProxy.androidAutoTookFocus(emptyList()))
        assertEquals(emptyList<FocusEvent>(), AudioDump.parse("no focus here", AudioDump.AUDIO_SERVICE).focusEvents)
    }
}
