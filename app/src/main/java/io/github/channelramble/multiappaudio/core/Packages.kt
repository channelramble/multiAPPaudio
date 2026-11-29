package io.github.channelramble.multiappaudio.core

import android.content.pm.PackageManager
import android.os.Process

private const val PER_USER_RANGE = 100_000

/**
 * Packages behind an audio player's uid. A player in another profile (work profile, private space)
 * may not resolve from here, so it falls back to the same app in this profile: a volume set for an
 * app then covers its copies in every profile.
 */
fun PackageManager.packagesForUid(uid: Int): List<String> {
    runCatching { getPackagesForUid(uid) }.getOrNull()?.takeIf { it.isNotEmpty() }?.let { return it.toList() }
    val sameAppHere = Process.myUid() / PER_USER_RANGE * PER_USER_RANGE + uid % PER_USER_RANGE
    if (sameAppHere == uid) return emptyList()
    return runCatching { getPackagesForUid(sameAppHere) }.getOrNull()?.toList().orEmpty()
}

/**
 * [lookup] (normally [packagesForUid]) with a short memory, to share between everything that maps
 * players to apps. Every scan, and every step of a slider drag, asks again about the same few uids,
 * and each answer is one or two calls into PackageManager. An answer is kept for [ttlMs] (a uid that
 * resolves to nothing only briefly); call [clear] when a package is added, removed or replaced.
 * [clock] is elapsedRealtime. Safe from any thread.
 */
class UidPackages(
    private val lookup: (Int) -> List<String>,
    private val clock: () -> Long,
    private val ttlMs: Long = TTL_MS,
) {
    private class Answer(val packages: List<String>, val at: Long)

    private val answers = HashMap<Int, Answer>()

    @Synchronized
    fun get(uid: Int): List<String> {
        val now = clock()
        val known = answers[uid]
        if (known != null && now - known.at < (if (known.packages.isEmpty()) EMPTY_TTL_MS else ttlMs)) return known.packages
        if (answers.size >= MAX_ENTRIES) answers.clear()
        return lookup(uid).also { answers[uid] = Answer(it, now) }
    }

    @Synchronized
    fun clear() = answers.clear()

    companion object {
        const val TTL_MS = 5 * 60_000L
        const val EMPTY_TTL_MS = 10_000L
        private const val MAX_ENTRIES = 512
    }
}

/**
 * App names, cached: the quick controls refresh often and PackageManager lookups aren't free.
 * [lookup] gives an app's name and may throw (an app that isn't installed): the package name then
 * stands in. The helper runs for days, so call [clear] when a package is added, removed or
 * replaced, or an updated app keeps its old name (and its old place in the list). Safe from any
 * thread.
 */
class AppLabels(private val lookup: (String) -> String) {
    constructor(packageManager: PackageManager) : this({ pkg ->
        packageManager.getApplicationLabel(packageManager.getApplicationInfo(pkg, 0)).toString()
    })

    private val cache = HashMap<String, String>()

    @Synchronized
    fun label(pkg: String): String = cache.getOrPut(pkg) { runCatching { lookup(pkg) }.getOrDefault(pkg) }

    @Synchronized
    fun clear() = cache.clear()
}
