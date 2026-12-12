package io.github.channelramble.multiappaudio.core

import org.junit.Test
import java.util.Random
import kotlin.math.abs

class ScratchInvariantsTest {
    private var now = 10_000L

    private fun MusicBalance.play(ms: Long, music: Float?, video: Float? = null, own: Float = 0f, step: Long = 200, measured: Boolean = true): Float? {
        var gain: Float? = null
        repeat((ms / step).toInt()) {
            now += step
            gain = step(now, mapOf("music" to MusicBalance.Sound(music, own, measured)), video)["music"]
        }
        return gain
    }

    @Test
    fun d3_floorAgainstPin() {
        for (d in longArrayOf(0, 400, 1_000, 3_000)) for (pin in floatArrayOf(-30f, -20f)) {
            now = 10_000L
            val b = MusicBalance(offsets = mapOf("music" to 8f))
            b.play(2_000, music = -14f)
            b.play(40_000, music = -14f, video = -10f)   // held at -4
            b.play(60_000, music = -14f)                 // let go
            now += 600_000
            b.play(2_000, music = -14f)
            if (d > 0) b.play(d, music = -14f, video = -10f)   // the same video again
            b.setByHand("music", pin)
            val trace = ArrayList<String>()
            repeat(50) { val g = b.play(200, music = -14f, video = -10f); if (it % 3 == 0) trace += "%.1f".format(g) }
            println("d3: the same video again, set to $pin after $d ms: $trace offset ${b.offsets()}")
        }
    }

    @Test
    fun k_stepSizeWithHand() {
        var worst = 0f
        var worstWhat = ""
        for (seed in 0L until 400) {
            val r = Random(seed)
            val was = -40f + r.nextInt(35)
            val to = -40f + r.nextInt(35)
            val music = -30f + r.nextInt(25)
            val pin = -30f + r.nextInt(30)
            val delay = 200L * r.nextInt(20)
            val fresh = r.nextBoolean()
            val offsets = ArrayList<Float>()
            val ends = ArrayList<Float?>()
            for (every in longArrayOf(200, 50)) {
                now = 10_000L
                val b = MusicBalance(offsets = mapOf("music" to 8f))
                b.play(2_000, music = music, step = 200)
                b.play(60_000, music = music, video = was, step = 200)
                if (fresh) b.primaryStarted()
                b.play(delay, music = music, video = to, step = every)
                b.setByHand("music", pin)
                b.play(120_000, music = music, video = to, step = every)
                offsets += b.offsets().getValue("music")
                ends += b.held("music")
            }
            val apart = abs(offsets[0] - offsets[1])
            if (apart > worst) { worst = apart; worstWhat = "seed $seed video $was -> $to (new player: $fresh), music $music, set to $pin after $delay ms: offsets $offsets, ends $ends" }
        }
        println("k: worst difference between offsets found every 200 ms and every 50 ms: $worst dB. $worstWhat")
    }

    @Test
    fun s_steadyHand() {
        var worst = 0f
        var clamped = 0
        var n = 0
        for (seed in 0L until 600) {
            val r = Random(seed)
            val video = -44f + r.nextInt(40) + r.nextFloat()
            val music = -45f + r.nextInt(45) + r.nextFloat()
            val own = floatArrayOf(0f, 0f, 6f, -6f, -20f)[r.nextInt(5)]
            val pin = (-40f + r.nextFloat() * (own + 40f))
            now = 10_000L
            val b = MusicBalance()
            b.play(2_000, music = music, own = own)
            b.play(900_000, music = music, video = video, own = own)
            b.setByHand("music", pin)
            var lo = 99f; var hi = -99f
            repeat(300) { val g = b.play(200, music = music, video = video, own = own) ?: own; lo = minOf(lo, g); hi = maxOf(hi, g) }
            val offset = b.offsets().getValue("music")
            n++
            if (offset <= -12f || offset >= 40f) { clamped++; continue }
            val off = maxOf(abs(lo - pin), abs(hi - pin))
            if (off > worst) { worst = off; println("s: seed $seed video $video music $music own $own set to $pin: $lo..$hi offset $offset") }
        }
        println("s: steady, $n hands, $clamped at an offset limit, worst distance from where it was put: $worst dB")
    }
}
