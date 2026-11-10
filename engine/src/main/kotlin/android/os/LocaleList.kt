package android.os

import java.util.Locale

/** Desktop stand-in for Android's LocaleList. */
class LocaleList(vararg locales: Locale) {
    private val list = locales.toList()

    val size: Int get() = list.size

    operator fun get(index: Int): Locale = list[index]

    fun isEmpty(): Boolean = list.isEmpty()

    fun toLanguageTags(): String = list.joinToString(",") { it.toLanguageTag() }

    companion object {
        @JvmStatic
        fun forLanguageTags(tags: String): LocaleList =
            LocaleList(*tags.split(',').filter { it.isNotBlank() }.map { Locale.forLanguageTag(it) }.toTypedArray())

        @JvmStatic
        fun getEmptyLocaleList(): LocaleList = LocaleList()
    }
}
