package io.github.channelramble.multiappaudio

import android.content.SharedPreferences

/** In-memory SharedPreferences, so Config can be tested without Android. Edits land on apply or commit. */
class FakePrefs : SharedPreferences {
    private val stored = HashMap<String, Any>()

    override fun getAll(): MutableMap<String, *> = HashMap(stored)

    override fun getString(key: String, defValue: String?): String? = stored[key] as String? ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
        (stored[key] as Set<String>?)?.toMutableSet() ?: defValues

    override fun getInt(key: String, defValue: Int): Int = stored[key] as Int? ?: defValue

    override fun getLong(key: String, defValue: Long): Long = stored[key] as Long? ?: defValue

    override fun getFloat(key: String, defValue: Float): Float = stored[key] as Float? ?: defValue

    override fun getBoolean(key: String, defValue: Boolean): Boolean = stored[key] as Boolean? ?: defValue

    override fun contains(key: String): Boolean = key in stored

    override fun edit(): SharedPreferences.Editor = Editor()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener) {}

    private inner class Editor : SharedPreferences.Editor {
        private val changes = HashMap<String, Any?>() // null removes
        private var clearFirst = false

        private fun put(key: String, value: Any?): SharedPreferences.Editor {
            changes[key] = value
            return this
        }

        override fun putString(key: String, value: String?) = put(key, value)

        override fun putStringSet(key: String, values: MutableSet<String>?) = put(key, values?.toSet())

        override fun putInt(key: String, value: Int) = put(key, value)

        override fun putLong(key: String, value: Long) = put(key, value)

        override fun putFloat(key: String, value: Float) = put(key, value)

        override fun putBoolean(key: String, value: Boolean) = put(key, value)

        override fun remove(key: String) = put(key, null)

        override fun clear(): SharedPreferences.Editor {
            clearFirst = true
            return this
        }

        override fun commit(): Boolean {
            apply()
            return true
        }

        override fun apply() {
            if (clearFirst) stored.clear()
            for ((key, value) in changes) if (value == null) stored.remove(key) else stored[key] = value
        }
    }
}
