package io.github.channelramble.multiappaudio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.text.SpannableString
import android.text.Spanned
import android.text.style.RelativeSizeSpan

/**
 * Multi-choice list of launchable apps; the ones chosen already are listed first.
 *
 * Loading the list takes a moment, and a fold, rotation or dark mode switch in that time
 * recreates the activity. So the caller loads ([load], off the main thread), then builds the
 * dialog ([dialog]) on whichever activity is on screen by then: one on the old, destroyed
 * activity would crash the app, and the helper that runs in the same process with it.
 */
object AppPicker {

    data class App(val pkg: String, val label: String)

    /** The launchable apps, arranged by [arrange]. Blocking; call off the main thread. */
    fun load(context: Context, current: Set<String>): List<App> {
        val pm = context.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val found = pm.queryIntentActivities(launcher, 0).map { App(it.activityInfo.packageName, it.loadLabel(pm).toString()) }
        return arrange(found, current, context.packageName)
    }

    /**
     * [found] without this app ([own]) and repeats, plus the [current] apps it doesn't have (an
     * app without a launcher icon can still be chosen), current ones first, then by name.
     */
    fun arrange(found: List<App>, current: Set<String>, own: String): List<App> {
        val apps = found.filter { it.pkg != own }.distinctBy { it.pkg }.toMutableList()
        for (pkg in current.sorted()) if (apps.none { it.pkg == pkg }) apps += App(pkg, pkg)
        return apps.sortedWith(compareByDescending<App> { it.pkg in current }.thenBy { it.label.lowercase() })
    }

    /**
     * The picker over [apps] with [ticked] checked, ready to show on [activity], which must not be
     * finishing or destroyed. [onChange] hears every tick (so they can be kept if the activity is
     * recreated), [onDone] gets the chosen apps on OK.
     */
    fun dialog(
        activity: Activity, title: String, apps: List<App>, ticked: Set<String>,
        onChange: (Set<String>) -> Unit, onDone: (Set<String>) -> Unit,
    ): AlertDialog {
        val checked = BooleanArray(apps.size) { apps[it].pkg in ticked }
        fun chosen() = apps.filterIndexed { i, _ -> checked[i] }.mapTo(LinkedHashSet()) { it.pkg }
        return AlertDialog.Builder(activity)
            .setTitle(title)
            .setMultiChoiceItems(apps.map { row(it) }.toTypedArray(), checked) { _, which, on ->
                checked[which] = on
                onChange(chosen())
            }
            .setPositiveButton("OK") { _, _ -> onDone(chosen()) }
            .setNegativeButton("Cancel", null)
            .create()
    }

    /**
     * An app's name with its package under it, smaller: at the name's size a long package wrapped
     * and left a letter or two on a line of their own.
     */
    private fun row(app: App): CharSequence = SpannableString("${app.label}\n${app.pkg}").apply {
        setSpan(RelativeSizeSpan(0.78f), app.label.length + 1, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
    }
}
