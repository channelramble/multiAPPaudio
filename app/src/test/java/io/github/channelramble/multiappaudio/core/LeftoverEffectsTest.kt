package io.github.channelramble.multiappaudio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LeftoverEffectsTest {

    /** One effect as EffectBase::dump prints it (Android 16 layout, from a razr fold). */
    private fun effect(id: Int, session: Int, type: String, name: String, clients: Int) = """
        |	Effect ID $id:
        |		Session State Registered Internal Enabled Suspended:
        |		${"%05d".format(session)}   003   y          n        y       n
        |		Descriptor:
        |		- UUID: e0e6539b-1781-7261-676f-6d7573696340
        |		- TYPE: $type
        |		- apiVersion: 00020000
        |		- flags: 00000050 (conn. mode: insert, insert pref: last, volume mgmt: implements control, input mode: not set, output mode: not set)
        |		- name: $name
        |		- implementor: The Android Open Source Project
        |		$clients Clients:
        |			  Pid Priority Ctrl Locked client server
        |""".trimMargin() + (1..clients).joinToString("") { "\n\t\t\t 16829    2147483647  yes    yes      0      0" } + """
        |
        |		Status Engine:
        |		000    0xb4000075c881c320
        |	Effect ID $id HAL dump:""".trimMargin()

    private fun chain(session: Int, vararg effects: String) =
        "    ${effects.size} effects for session $session\n" +
            "\tIn buffer         Out buffer                                 Active tracks:\n" +
            "\t0xb4000075a88330a0   0xb4000075a88430e0 -> 0xb4000075a8813020   1\n" +
            effects.joinToString("\n")

    private val dump = listOf(
        "Output thread 0xb400007698e1d750, name AudioOut_D, tid 3721, type 0 (MIXER):",
        "  2 Tracks of which 1 are active",
        "    Type     Id Active Client(pid/uid) Session Port Id S  Flags   Format Chn mask  SRate ST Usg CT  G db",
        "            292    yes   19517/  10512     417     453 A  0x000 00000001 00000003  44100  3   1  0   -30",
        "  3 Effect Chains",
        chain(
            417,
            effect(1611, 417, QTI_LISTENER, "Qti-MusicVolumeListener", clients = 1),
            effect(1603, 417, DYNAMICS, "DynamicsProcessing", clients = 0), // left by a stopped helper
        ),
        chain(673, effect(1700, 673, DYNAMICS, "DynamicsProcessing", clients = 1)), // a running equalizer app's
        chain(0, effect(11, 0, DAP, "DAP", clients = 0)),
        "  Local log:",
        "   11-28 18:29:01.042 AT::add       (0xb400007558813530) F1 S    263     no    4930/  10449    1369     414 A",
        "  Orphan Effect Chains",
        chain(900, effect(1800, 900, DYNAMICS, "DynamicsProcessing", clients = 0)),
        chain(901, effect(1801, 901, QTI_LISTENER, "Qti-MusicVolumeListener", clients = 0)),
    ).joinToString("\n")

    @Test
    fun findsGainEffectsNobodyHolds() {
        assertEquals(setOf(417, 900), LeftoverEffects.parse(dump))
    }

    @Test
    fun findsMetersNobodyHolds() {
        val withMeters = listOf(
            "  3 Effect Chains",
            chain(
                417,
                effect(1620, 417, VISUALIZER, "Visualizer", clients = 0), // left by a stopped helper
                effect(1603, 417, DYNAMICS, "DynamicsProcessing", clients = 0),
            ),
            chain(673, effect(1701, 673, VISUALIZER, "Visualizer", clients = 1)), // a running app's own
            chain(0, effect(12, 0, VISUALIZER, "Visualizer", clients = 0)), // the output mix is nobody's session
        ).joinToString("\n")
        assertEquals(setOf(417), LeftoverEffects.parseMeters(withMeters))
        assertEquals("each kind by itself", setOf(417), LeftoverEffects.parse(withMeters))
        assertTrue(LeftoverEffects.parseMeters(dump).isEmpty())
    }

    @Test
    fun findsNothingInADumpWithoutEffects() {
        assertTrue(LeftoverEffects.parse("Output thread 0x1, name AudioOut_D, tid 1, type 0 (MIXER):\n  0 Effect Chains\n").isEmpty())
        assertTrue(LeftoverEffects.parse("").isEmpty())
    }

    private companion object {
        const val DYNAMICS = "7261676f-6d75-7369-6364-28e2fd3ac39e"
        const val VISUALIZER = "e46b26a0-dddd-11db-8afd-0002a5d5c51b"
        const val QTI_LISTENER = "08b8b058-0590-11e5-ac71-0025b32654a0"
        const val DAP = "fa81dbde-588b-11ed-9b6a-0242ac120002"
    }
}
