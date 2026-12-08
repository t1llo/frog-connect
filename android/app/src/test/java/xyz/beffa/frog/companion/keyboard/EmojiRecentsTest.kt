package xyz.beffa.frog.companion.keyboard

import android.content.SharedPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The panel's and the search's pick recording ([EmojiRecents]) against real [KeyboardPrefs] storage. */
class EmojiRecentsTest {

    private val thumbs = EmojiCatalog.Cell("👍", listOf("👍", "👍🏻", "👍🏼", "👍🏽", "👍🏾", "👍🏿"))

    private fun seeded(): KeyboardPrefs {
        val prefs = KeyboardPrefs(MemoryPrefs())
        prefs.recordEmoji("🐸")
        prefs.recentEmoticons = listOf(":-)")
        return prefs
    }

    @Test fun incognitoPicksLeaveRecentsAsTheyWere() {
        val prefs = seeded()
        val usage = prefs.emojiUsageRaw
        val recents = EmojiRecents(prefs).apply { keep = EmojiUsage.keepsRecents(password = false, noPersonalizedLearning = true) }
        assertFalse(recents.keep)
        // A grid tap, a search pick and an emoticon.
        assertFalse(recents.gridEmoji("🔥", null, fromPopup = false, choices = EmojiVariantChoices()))
        assertNull(recents.emoji("😺"))
        recents.emoticon("¯\\_(ツ)_/¯")
        assertEquals(usage, prefs.emojiUsageRaw)
        assertEquals(listOf("🐸"), prefs.loadEmojiUsage().recent(5))
        assertEquals(listOf(":-)"), prefs.recentEmoticons)
    }

    @Test fun passwordFieldPicksLeaveRecentsAsTheyWere() {
        val prefs = seeded()
        val recents = EmojiRecents(prefs).apply { keep = EmojiUsage.keepsRecents(password = true, noPersonalizedLearning = false) }
        assertNull(recents.emoji("🔥"))
        recents.emoticon(":-P")
        assertEquals(listOf("🐸"), prefs.loadEmojiUsage().recent(5))
        assertEquals(listOf(":-)"), prefs.recentEmoticons)
    }

    @Test fun aToneChosenInIncognitoIsStillSaved() {
        // The popup's skin tone is a setting, not history: it sticks, but the pick is not a recent.
        val prefs = seeded()
        val recents = EmojiRecents(prefs).apply { keep = false }
        val choices = prefs.loadEmojiChoices()
        assertTrue(recents.gridEmoji("👍🏽", thumbs, fromPopup = true, choices = choices))
        assertEquals("👍🏽", prefs.loadEmojiChoices().display(thumbs, SkinTone.NONE))
        assertEquals(listOf("🐸"), prefs.loadEmojiUsage().recent(5))
        // A plain tap does not pin the tone it shows.
        assertFalse(recents.gridEmoji("👍", thumbs, fromPopup = false, choices = choices))
    }

    @Test fun ordinaryFieldsRecordEveryPick() {
        val prefs = seeded()
        val recents = EmojiRecents(prefs)
        assertTrue(recents.keep)
        assertFalse(recents.gridEmoji("🔥", null, fromPopup = false, choices = EmojiVariantChoices()))
        val usage = recents.emoji("😺")
        assertNotNull(usage)
        assertEquals(listOf("😺", "🔥", "🐸"), usage!!.recent(5))
        assertEquals(listOf("😺", "🔥", "🐸"), prefs.loadEmojiUsage().recent(5))
        recents.emoticon(":-P")
        recents.emoticon(":-)")
        assertEquals(listOf(":-)", ":-P"), prefs.recentEmoticons)
        repeat(20) { recents.emoticon("($it)") }
        assertEquals(EmojiRecents.EMOTICONS, prefs.recentEmoticons.size)
    }

    /** In-memory SharedPreferences, enough for KeyboardPrefs. */
    private class MemoryPrefs : SharedPreferences {
        val values = mutableMapOf<String, Any?>()

        override fun getAll(): MutableMap<String, *> = values
        override fun getString(key: String, defValue: String?): String? = values[key] as? String ?: defValue
        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(key: String, defValues: MutableSet<String>?): MutableSet<String>? =
            values[key] as? MutableSet<String> ?: defValues
        override fun getInt(key: String, defValue: Int): Int = values[key] as? Int ?: defValue
        override fun getLong(key: String, defValue: Long): Long = values[key] as? Long ?: defValue
        override fun getFloat(key: String, defValue: Float): Float = values[key] as? Float ?: defValue
        override fun getBoolean(key: String, defValue: Boolean): Boolean = values[key] as? Boolean ?: defValue
        override fun contains(key: String): Boolean = key in values
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun edit(): SharedPreferences.Editor = object : SharedPreferences.Editor {
            private val pending = mutableMapOf<String, Any?>()
            private var clear = false
            override fun putString(key: String, value: String?) = apply { pending[key] = value }
            override fun putStringSet(key: String, values: MutableSet<String>?) = apply { pending[key] = values }
            override fun putInt(key: String, value: Int) = apply { pending[key] = value }
            override fun putLong(key: String, value: Long) = apply { pending[key] = value }
            override fun putFloat(key: String, value: Float) = apply { pending[key] = value }
            override fun putBoolean(key: String, value: Boolean) = apply { pending[key] = value }
            override fun remove(key: String) = apply { pending[key] = null }
            override fun clear() = apply { clear = true }
            override fun commit(): Boolean {
                apply()
                return true
            }
            override fun apply() {
                if (clear) values.clear()
                for ((k, v) in pending) if (v == null) values.remove(k) else values[k] = v
            }
        }
    }
}
