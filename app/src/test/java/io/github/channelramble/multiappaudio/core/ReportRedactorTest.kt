package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportRedactorTest {

    // Lines from a razr fold 2026's dumps (Android 16), as a full report carries them; the
    // addresses' first four bytes, people's names and the car's id are made up.
    private val bluetoothManager = """
        |Bluetooth Status
        |  enabled: true
        |  state: ON
        |  address: XX:XX:XX:XX:AE:45
        |  name: Sam's razr
        |AdapterProperties
        |  Name: Sam's razr
        |  Address: XX:XX:XX:XX:AE:45
        |  Bonded devices:
        |    XX:XX:XX:XX:23:7C [ DUAL ][ 0x240418 ] jPods 4 ANC
        |    XX:XX:XX:XX:44:3B [ DUAL ][ 0x240418 ] ROBIN’s AirPods Pro
        |    XX:XX:XX:XX:31:6B [BR/EDR][ 0x360408 ] Uconnect
        |    Device Volume Memory Map:
        |      Device Address    : Device Name    : Vol : AbsVol
        |      4E:5F:60:71:44:3B : ROBIN’s Air... :   6 : NotConnected
        |      8C:9D:AE:BF:23:7C : jPods 4 ANC    :   8 : NotConnected
        |      0A:1B:2C:3D:31:6B : Uconnect       :   0 : NotConnected
        |shim::record 001 xx:xx:xx:xx:23:7c BR_EDR cod:2400-4-18 name:"jPods 4 ANC" sec_prop:bredr_linkkey_known:T
    """.trimMargin()

    private val audio = """
        |Audio routes:
        |  mMainType=0x0
        |  mBluetoothName=Uconnect
        |    [DeviceInfo: type:0x80 (bt_a2dp) name:Uconnect addr:XX:XX:XX:XX:31:6B identity addr:XX:XX:XX:XX:31:6B codec: 4000000]
        |  Active communication device: AudioDeviceAttributes: role:output type:earpiece addr: name:motorola razr fold 2026 profiles:[]
        |11-29 00:52:02:147 onRoutingUpdated: device:AudioDeviceAttributes: role:output type:bt_a2dp addr:XX:XX:XX:XX:31:6B name: profiles:[] descriptors:[]
        |11-28 22:44:31:895 SCO source device addr=4E:5F:60:71:44:3B now available
    """.trimMargin()

    private val androidAuto = """
        |    last car info:CarInfoInternal[dbId=1,manufacturer=Uconnect,model=Example,modelYear=2020,vehicleId=0123456789abcdef,bluetoothaddress=0A:1B:2C:3D:31:6B,wifiSsid=null,wifiBssid=null,hashedVehicleId=[REDACTED]]
        |    11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus
        |    11-28 22:43:09.687 W CAR.SERVICE : Critical error 3 detail: 52 msg: io error
    """.trimMargin()

    private val mediaSession = """
        |      metadata: size=9, description=Goes Around, Desired State, Goes Around / Here and Now
        |      queueTitle=Up next, size=20
        |      metadata: null
        |      queueTitle=null, size=0
    """.trimMargin()

    // The part of bluetooth_manager the Bluetooth app writes: AVRCP's players, LE Audio's media
    // control and the hands-free records. The dial and key records are made up in their format.
    private val bluetoothApp = """
        |  <Active>   Media Player 3: com.google.android.youtube
        |    MediaController (com.google.android.youtube@f204e93) BLACK FRIDAY 2024, PlainrockVlogs, PlainrockVlogs
        |    Current Data:
        |      Song: { mediaId="currsong" title="BLACK FRIDAY 2024" artist="PlainrockVlogs" album="PlainrockVlogs" genre="" duration=2785000 trackPosition=1/1 image=<Image source=2> }
        |      Queue: size=20
        |        { mediaId="NowPlayingId859" title="Goes Around" artist="Desired State" album="Goes Around / Here and Now" genre="" duration=412107 trackPosition=1/20 image=<Image source=2> }
        |    MediaController (com.example.player@1a2b3c4) null
        |  11-28 22:20:10.323 updateTrackTitleChar: title= ''
        |  11-28 22:41:50.704 updatePlayerNameChar: name= 'YouTube Music'
        |  11-28 22:41:50.729 updateTrackTitleChar: title= 'BLACK FRIDAY 2024'
        |  11-28 22:41:50.704 onCurrentPlayerStateUpdated metadata: title= 'Goes Around', duration= 412107
        |       rec[1]: time=11-29 00:51:42.473 processed=Connected org=Connected dest=<null> what=101(0x65) STACK_EVENT: arg1=0, arg2=0, obj=EVENT_TYPE_UNKNOWN_AT[15], valInt=0, valInt2=0, valString=+CSCS="8859-1", valObject=null, device=XX:XX:XX:XX:31:6B
        |       rec[4]: time=11-29 00:51:42.500 processed=Connected org=Connected dest=<null> what=101(0x65) STACK_EVENT: arg1=0, arg2=0, obj=EVENT_TYPE_UNKNOWN_AT[15], valInt=0, valInt2=0, valString=+XAPL=7108-0003-0103,8, valObject=null, device=XX:XX:XX:XX:31:6B
        |       rec[6]: time=11-29 00:51:45.120 processed=Connected org=Connected dest=<null> what=101(0x65) STACK_EVENT: arg1=0, arg2=0, obj=EVENT_TYPE_DIAL_CALL[7], valInt=0, valInt2=0, valString=5550100,,1234#, valObject=null, device=XX:XX:XX:XX:31:6B
        |       rec[7]: time=11-29 00:51:45.130 processed=Connected org=Connected dest=<null> what=101(0x65) STACK_EVENT: arg1=0, arg2=0, obj=EVENT_TYPE_DIAL_CALL[7], valInt=0, valInt2=0, valString=null, valObject=null, device=XX:XX:XX:XX:31:6B
        |       rec[8]: time=11-29 00:52:10.220 processed=Connected org=Connected dest=<null> what=101(0x65) STACK_EVENT: arg1=0, arg2=0, obj=EVENT_TYPE_SEND_DTMF[8], valInt=52, valInt2=0, valString=null, valObject=null, device=XX:XX:XX:XX:31:6B
    """.trimMargin()

    private val names = ReportRedactor.namesIn(bluetoothManager) + ReportRedactor.namesIn(audio)
    private val redactor = ReportRedactor(names, keep = listOf("motorola razr fold 2026", "motorola"))

    @Test
    fun findsTheDeviceNamesAndroidPrints() {
        assertEquals(
            setOf("Uconnect", "jPods 4 ANC", "ROBIN’s AirPods Pro", "ROBIN’s Air", "Sam's razr"),
            names,
        )
    }

    @Test
    fun keepsOnlyTheLastTwoBytesOfAnAddress() {
        val out = redactor.redact(audio + "\n" + bluetoothManager)
        assertFalse(out, out.contains("4E:5F:60:71"))
        assertFalse(out, out.contains("8C:9D:AE:BF"))
        assertFalse(out, out.contains("0A:1B:2C:3D"))
        assertTrue(out, out.contains("addr=XX:XX:XX:XX:44:3B now available"))
        assertTrue(out, out.contains("XX:XX:XX:XX:31:6B : (name hidden)       :   0 : NotConnected"))
        // Already masked, or not anyone's: left as they are.
        assertTrue(out, out.contains("xx:xx:xx:xx:23:7c BR_EDR"))
        assertEquals("00:00:00:00:00:00 ff:ff:ff:ff:ff:ff", redactor.redact("00:00:00:00:00:00 ff:ff:ff:ff:ff:ff"))
    }

    @Test
    fun anAddressAfterItsDeviceTypeKeepsOnlyItsLastTwoBytes() {
        // dumpsys audio's "APM Connected device (A2DP sink only):" names a device by its type
        // and address (AudioDeviceInventory's device key); the type's "80" once passed for the
        // first byte, which left three. The addresses are made up.
        val r = ReportRedactor(emptyList())
        assertEquals("type:0x80 (bt_a2dp) addr:0x80:XX:XX:XX:XX:5E:6F", r.redact("type:0x80 (bt_a2dp) addr:0x80:1A:2B:3C:4D:5E:6F"))
        assertEquals("addr:0x20:XX:XX:XX:XX:5E:6F", r.redact("addr:0x20:1A:2B:3C:4D:5E:6F")) // SCO headset
        assertEquals("addr:0x26000000:XX:XX:XX:XX:5E:6F", r.redact("addr:0x26000000:1A:2B:3C:4D:5E:6F")) // LE Audio
        assertEquals("addr:0xXX:XX:XX:XX:5E:6F", r.redact("addr:0x1A:2B:3C:4D:5E:6F")) // no type
        assertEquals("addr:0x80:00:00:00:00:00:00", r.redact("addr:0x80:00:00:00:00:00:00"))
    }

    @Test
    fun hidesDeviceNamesEverywhere() {
        val out = redactor.redact(listOf(bluetoothManager, audio, androidAuto).joinToString("\n"))
        for (name in listOf("Uconnect", "jPods", "ROBIN", "Sam")) assertFalse(name, out.contains(name))
        assertTrue(out, out.contains("[ DUAL ][ 0x240418 ] (name hidden)"))
        assertTrue(out, out.contains("XX:XX:XX:XX:44:3B : (name hidden)... :   6"))
        assertTrue(out, out.contains("mBluetoothName=(name hidden)"))
        assertTrue(out, out.contains("manufacturer=(name hidden),model=Example"))
        assertTrue(out, out.contains("""name:"(name hidden)" sec_prop"""))
    }

    @Test
    fun leavesThePhonesModelAndAndroidAutosLogAlone() {
        val out = redactor.redact(audio + "\n" + androidAuto)
        assertTrue(out, out.contains("type:earpiece addr: name:motorola razr fold 2026 profiles:[]"))
        assertTrue(out, out.contains("I CAR.AUDIO.AFM : Requesting initial Android audio focus"))
        assertTrue(out, out.contains("W CAR.SERVICE : Critical error 3"))
    }

    @Test
    fun genericNamesAreNotHidden() {
        // A head unit called "CAR" or "Android" says nothing about anyone; hiding it would cut up
        // Android Auto's log.
        val generic = ReportRedactor(listOf("CAR", "Car Audio", "TV", "Android", "Car Radio", "Head-Unit"))
        val line = "11-28 22:41:49.007 I CAR.AUDIO.AFM : Requesting initial Android audio focus; Car Audio, Car Radio and TV"
        assertEquals(line, generic.redact(line))
    }

    @Test
    fun aNameInsideAnotherWordIsLeftAlone() {
        val r = ReportRedactor(listOf("Pixel Buds"))
        assertEquals("(name hidden) connected; MyPixel Budsy stays", r.redact("Pixel Buds connected; MyPixel Budsy stays"))
    }

    @Test
    fun hidesTheCarsIdAndWhatWasPlaying() {
        val out = redactor.redact(androidAuto + "\n" + mediaSession)
        assertTrue(out, out.contains("vehicleId=(hidden),"))
        assertTrue(out, out.contains("wifiSsid=null,"))
        assertTrue(out, out.contains("hashedVehicleId=[REDACTED]"))
        assertTrue(out, out.contains("metadata: size=9, description=(hidden)"))
        assertFalse(out, out.contains("Goes Around"))
        assertTrue(out, out.contains("queueTitle=(hidden), size=20"))
        assertTrue(out, out.contains("queueTitle=null, size=0"))
        assertTrue(out, out.contains("metadata: null"))
    }

    @Test
    fun hidesWhatWasPlayingInTheBluetoothDump() {
        val out = redactor.redact(bluetoothApp)
        for (title in listOf("BLACK FRIDAY", "PlainrockVlogs", "Goes Around", "Desired State", "Here and Now")) {
            assertFalse(title, out.contains(title))
        }
        assertTrue(out, out.contains("MediaController (com.google.android.youtube@f204e93) (hidden)\n"))
        assertTrue(
            out,
            out.contains(
                """Song: { mediaId="currsong" title="(hidden)" artist="(hidden)" album="(hidden)" genre="" duration=2785000 trackPosition=1/1 image=<Image source=2> }"""
            ),
        )
        assertTrue(out, out.contains("""{ mediaId="NowPlayingId859" title="(hidden)" artist="(hidden)" album="(hidden)" genre="" duration=412107"""))
        assertTrue(out, out.contains("Queue: size=20"))
        // What says which app had the media buttons stays, and so does a player without a title.
        assertTrue(out, out.contains("Media Player 3: com.google.android.youtube"))
        assertTrue(out, out.contains("MediaController (com.example.player@1a2b3c4) null"))
        assertTrue(out, out.contains("updatePlayerNameChar: name= 'YouTube Music'"))
        assertTrue(out, out.contains("updateTrackTitleChar: title= ''\n"))
        assertTrue(out, out.contains("updateTrackTitleChar: title= '(hidden)'\n"))
        assertTrue(out, out.contains("onCurrentPlayerStateUpdated metadata: title= '(hidden)', duration= 412107"))
    }

    @Test
    fun quotesAndApostrophesInATitleDontLetItsEndThrough() {
        val r = ReportRedactor(emptyList())
        assertEquals(
            """{ mediaId="NowPlayingId7" title="(hidden)" artist="(hidden)" album="(hidden)" genre="" duration=0 trackPosition=8/20 image=null }""",
            r.redact("""{ mediaId="NowPlayingId7" title="Say "Hi" Twice" artist=""Odd" Band" album="Live at "The Venue"" genre="" duration=0 trackPosition=8/20 image=null }"""),
        )
        assertEquals("updateTrackTitleChar: title= '(hidden)'", r.redact("updateTrackTitleChar: title= 'Don't Look Back'"))
        assertEquals(
            "onCurrentPlayerStateUpdated metadata: title= '(hidden)', duration= 145681",
            r.redact("onCurrentPlayerStateUpdated metadata: title= 'Rock 'n' Roll', duration= 145681"),
        )
    }

    @Test
    fun anEmptyTitleArtistOrAlbumStaysEmpty() {
        // What the phone sent the car with nothing in it: a report must tell that from a hidden one.
        val r = ReportRedactor(emptyList())
        assertEquals(
            """{ mediaId="NowPlayingId860" title="(hidden)" artist="(hidden)" album="" genre="" duration=0 trackPosition=2/20 image=null }""",
            r.redact("""{ mediaId="NowPlayingId860" title="A Song" artist="A Band" album="" genre="" duration=0 trackPosition=2/20 image=null }"""),
        )
        assertEquals(
            """Song: { mediaId="currsong" title="" artist="" album="" genre="" duration=0 }""",
            r.redact("""Song: { mediaId="currsong" title="" artist="" album="" genre="" duration=0 }"""),
        )
        // A title that is just a quote isn't empty.
        assertEquals(
            "{ title=\"(hidden)\" artist=\"\" album=\"(hidden)\" genre=\"\" }",
            r.redact("{ title=\"\"\" artist=\"\" album=\"A\" genre=\"\" }"),
        )
    }

    @Test
    fun hidesWhatWasDialedFromTheCar() {
        val out = redactor.redact(bluetoothApp)
        fun record(n: Int) = out.lines().single { it.contains("rec[$n]:") }
        assertTrue(record(6), record(6).endsWith("EVENT_TYPE_DIAL_CALL[7], valInt=0, valInt2=0, valString=(hidden), valObject=null, device=XX:XX:XX:XX:31:6B"))
        assertFalse(out, out.contains("5550100") || out.contains("1234#"))
        // A record without a number stays as it is; the keys pressed during a call are hidden.
        assertTrue(record(7), record(7).contains("EVENT_TYPE_DIAL_CALL[7], valInt=0, valInt2=0, valString=null, valObject=null"))
        assertTrue(record(8), record(8).contains("EVENT_TYPE_SEND_DTMF[8], valInt=(hidden), valInt2=0, valString=null"))
        // What the car asks for otherwise stays: it says what kind of hands-free it is.
        assertTrue(record(1), record(1).contains("""valString=+CSCS="8859-1", valObject=null"""))
        assertTrue(record(4), record(4).contains("valString=+XAPL=7108-0003-0103,8, valObject=null"))
    }

    @Test
    fun aWirelessCarsNetworkNameIsHidden() {
        assertEquals("wifiSsid=(hidden),wifiBssid=XX:XX:XX:XX:9A:BC", ReportRedactor(emptyList()).redact("wifiSsid=Car-4821,wifiBssid=12:34:56:78:9A:BC"))
    }

    @Test
    fun anEmptyNameDoesNotSwallowTheNextField() {
        // "name: profiles:" has no name; the next device on the line has one.
        val line = "type:bt_a2dp addr:XX:XX:XX:XX:31:6B name: profiles:[], type:bt_a2dp addr:XX:XX:XX:XX:44:3B name:Car Kit 9 profiles:[]"
        assertEquals(setOf("Car Kit 9"), ReportRedactor.namesIn(line))
    }
}
