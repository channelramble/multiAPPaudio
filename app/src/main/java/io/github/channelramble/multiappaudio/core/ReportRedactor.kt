package io.github.channelramble.multiappaudio.core

/**
 * Takes personal details out of a problem report before it leaves the app, since reports end up
 * in public issues:
 *
 * * Bluetooth addresses keep only their last two bytes, the way Android's own logs print them
 *   ("XX:XX:XX:XX:31:6B"), which is still enough to tell devices apart across a report.
 * * Bluetooth device names (a person's earbuds, their car) become [HIDDEN] wherever they appear.
 *   [names] are the ones Android lists right now; [namesIn] finds the rest in the system dumps.
 * * The car's id and Wi-Fi network name in Android Auto's dump, the titles of what was playing
 *   in the media session and Bluetooth dumps, and what was dialed from the car.
 *
 * [keep]: never hidden, such as the phone's model, which Android also uses as the name of the
 * built-in speaker. Generic names like "Car" or "Speaker" aren't hidden either: they say nothing
 * about anyone, and hiding them would cut words like "CAR.AUDIO" out of Android Auto's log.
 */
class ReportRedactor(names: Collection<String>, keep: Collection<String> = emptyList()) {

    private val hidden: List<Regex> = names.map(::clean)
        .filter { it.length >= MIN_NAME && it !in keep && !isGeneric(it) }
        .distinct()
        .sortedByDescending { it.length } // a full name before a shortened one that starts the same
        .map { Regex("(?<![\\p{L}\\p{N}_])" + Regex.escape(it) + "(?![\\p{L}\\p{N}_])") }

    fun redact(text: String): String {
        var out = ADDRESS.replace(text) { m ->
            val (type, address) = m.destructured
            if (address.uppercase() in KEEP_ADDRESSES) m.value else type + "XX:XX:XX:XX:" + address.takeLast(5)
        }
        for (name in hidden) out = name.replace(out, HIDDEN)
        for ((field, replacement) in FIELDS) out = field.replace(out, replacement)
        return out
    }

    companion object {
        const val HIDDEN = "(name hidden)"
        private const val MIN_NAME = 3

        /**
         * An address, and the device type AudioService's device keys put before it
         * ("addr:0x80:<address>"): without it, the type's "80" counts as the first byte, and three
         * of the address's bytes are left.
         */
        private val ADDRESS = Regex("(?<![0-9A-Fa-f])(0[xX][0-9A-Fa-f]+:)?((?:[0-9A-Fa-f]{2}:){5}[0-9A-Fa-f]{2})(?![0-9A-Fa-f])")

        /** No device and everyone: not anybody's address. */
        private val KEEP_ADDRESSES = setOf("00:00:00:00:00:00", "FF:FF:FF:FF:FF:FF")

        /** An address as Android prints it, whole or already masked. */
        private const val ANY_ADDRESS = "(?:[0-9A-Fa-fXx]{2}:){5}[0-9A-Fa-fXx]{2}"

        /** A value that ends where the next field starts, so an empty one can't take the next device's. */
        private const val VALUE = """((?:(?!name:|addr:|type:|profiles:)[^\n])+?)"""

        /** What follows a song's title, artist or album in AVRCP's records: the next field. */
        private const val NEXT_SONG_FIELD = """(?= (?:artist|album|genre|duration)=)"""

        // Each from a razr fold 2026's dumps (Android 16).
        private val NAMES = listOf(
            // audio: "[DeviceInfo: type:0x80 (bt_a2dp) name:Uconnect addr:XX:XX:XX:XX:31:6B ..."
            Regex("""\((?:bt|ble|hearing_aid)[a-z0-9_]*\) name:$VALUE addr:"""),
            // audio: "AudioDeviceAttributes: role:output type:bt_a2dp addr:XX:XX:XX:XX:31:6B name:Uconnect profiles:"
            Regex("""type:(?:bt|ble|hearing_aid)[a-z0-9_]* addr:\S* name:$VALUE profiles:"""),
            // audio: "mBluetoothName=Uconnect"
            Regex("""mBluetoothName=([^\n]+)"""),
            // bluetooth_manager, bonded devices: "    XX:XX:XX:XX:23:7C [ DUAL ][ 0x240418 ] jPods 4 ANC"
            Regex("""(?m)^\s*$ANY_ADDRESS \[[^\]\n]*\]\[[^\]\n]*\] ([^\n]+)$"""),
            // bluetooth_manager, volume memory: "      4E:5F:60:71:44:3B : ROBIN’s Air... :   6 : NotConnected"
            Regex("""(?m)^\s*$ANY_ADDRESS : ([^\n]+?)\s*:\s*-?\d+\s*:"""),
            // bluetooth_manager, stack records: `name:"jPods 4 ANC"`
            Regex("""\bname:"([^"\n]+)""""),
            // bluetooth_manager, the phone's own name, which may be a person's:
            // "  address: XX:XX:XX:XX:AE:45\n  name: ..." and "  Name: ...\n  Address: ..."
            Regex("""(?m)^\s*address: $ANY_ADDRESS\s*\n\s*name: ([^\n]+)$"""),
            Regex("""(?m)^\s*Name: ([^\n]+)\n\s*Address: $ANY_ADDRESS"""),
        )

        /** A match that ran past an empty name into the next field isn't a name. */
        private val NOT_A_NAME = listOf("addr:", "name:", "profiles:", "type:", "role:")
        private const val MAX_NAME = 100

        /** Fields that say who or what, with what replaces their value. */
        private val FIELDS = listOf(
            // Android Auto's car record: "vehicleId=0123456789abcdef", "wifiSsid=null"
            Regex("""\b(vehicleId=)[0-9A-Za-z]+""") to "$1(hidden)",
            Regex("""\b(wifiSsid=)(?!null\b)[^,\]\n]+""") to "$1(hidden)",
            // media_session: "metadata: size=9, description=<title>, <artist>, <album>"
            Regex("""(metadata: size=\d+, description=)[^\n]*""") to "$1(hidden)",
            // media_session: "queueTitle=<playlist>, size=20"
            Regex("""\b(queueTitle=)(?!null,)[^\n]*?(, size=\d+)""") to "$1(hidden)$2",
            // bluetooth_manager, AVRCP's players: "MediaController (com.google.android.youtube@f204e93) <title>, <artist>, <album>"
            Regex("""(?m)(MediaController \([^)\n]*\) )(?!null$)[^\n]+""") to "$1(hidden)",
            // and their songs and queues: `{ mediaId="currsong" title="..." artist="..." album="..." genre="" duration=412107 ...`.
            // A value ends where the next field starts: titles can have quotes in them. An empty
            // one stays: it says the app sent none (YouTube Music's queue items have album="").
            Regex("""\b(title|artist|album)="(?!"$NEXT_SONG_FIELD)[^\n]*?"$NEXT_SONG_FIELD""") to "$1=\"(hidden)\"",
            // bluetooth_manager, LE Audio's media control: "updateTrackTitleChar: title= '<title>'",
            // "metadata: title= '<title>', duration= 412107". Again apostrophes can be part of a title.
            Regex("""(?m)\b(title= ')[^\n]+?('(?:, duration= -?\d+)?)$""") to "$1(hidden)$2",
            // bluetooth_manager, hands-free records: the number dialed from the car, and the keys
            // pressed during a call (a PIN, say): "EVENT_TYPE_DIAL_CALL[7], valInt=0, valInt2=0,
            // valString=<number>, valObject=null", "EVENT_TYPE_SEND_DTMF[8], valInt=<key>"
            Regex("""(?m)(EVENT_TYPE_DIAL_CALL\[\d+\][^\n]*?\bvalString=)(?!null,)[^\n]*?(?=, valObject=|$)""") to "$1(hidden)",
            Regex("""(EVENT_TYPE_SEND_DTMF\[\d+\], valInt=)-?\d+""") to "$1(hidden)",
        )

        /**
         * Words a device name made of only these says nothing about anyone. Some head units are
         * just called "Android" or "Car Radio"; hiding those words would cut up the report.
         */
        private val GENERIC = setOf(
            "android", "audio", "auto", "bluetooth", "bt", "buds", "car", "carkit", "earbuds", "free",
            "hands", "handsfree", "head", "headphones", "headset", "headunit", "kit", "media",
            "multimedia", "music", "phone", "radio", "speaker", "speakers", "stereo", "sync", "system",
            "tv", "unit",
        )

        /** The Bluetooth device names in a system dump (audio, bluetooth_manager, Android Auto). */
        fun namesIn(dump: String): Set<String> {
            val out = LinkedHashSet<String>()
            for (pattern in NAMES) pattern.findAll(dump).forEach { out += clean(it.groupValues[1]) }
            out.removeAll { name ->
                name.length !in MIN_NAME..MAX_NAME || name.equals("null", ignoreCase = true) ||
                    NOT_A_NAME.any { name.contains(it) }
            }
            return out
        }

        /** Without the "..." a list cut it short with, quotes and padding. */
        private fun clean(name: String): String =
            name.trim().removeSuffix("...").removeSuffix("…").trim().removeSurrounding("\"").trim()

        private fun isGeneric(name: String): Boolean =
            name.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.isNotEmpty() }.all { it in GENERIC }
    }
}
