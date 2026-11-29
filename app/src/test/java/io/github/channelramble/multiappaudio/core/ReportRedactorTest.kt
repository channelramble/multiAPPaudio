package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReportRedactorTest {

    // Lines from a razr fold 2026's dumps (Android 16), as a full report carries them.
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
