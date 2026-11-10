package android.content.res

import android.os.LocaleList
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import javax.xml.parsers.DocumentBuilderFactory

/**
 * Desktop stand-in for Android's Resources: the Android app's strings.xml files (bundled at build
 * time, see engine/build.gradle.kts) looked up by the generated R IDs. A string a language lacks
 * comes from English, as on Android.
 */
class Resources private constructor(val configuration: Configuration) {
    private val locale: Locale get() = configuration.locales[0]

    fun getString(id: Int): String = text(id)

    fun getString(id: Int, vararg formatArgs: Any?): String = String.format(locale, text(id), *formatArgs)

    fun getText(id: Int): CharSequence = text(id)

    fun getQuantityString(id: Int, quantity: Int): String = plural(id, quantity)

    fun getQuantityString(id: Int, quantity: Int, vararg formatArgs: Any?): String =
        String.format(locale, plural(id, quantity), *formatArgs)

    private fun text(id: Int): String {
        val name = ResourceNames.string.getOrNull(id - ResourceNames.STRING_BASE)
            ?: throw NotFoundException("String resource ID #0x${id.toString(16)}")
        return Table.of(locale.language).strings[name] ?: Table.DEFAULT.strings[name] ?: throw NotFoundException(name)
    }

    private fun plural(id: Int, quantity: Int): String {
        val name = ResourceNames.plurals.getOrNull(id - ResourceNames.PLURALS_BASE)
            ?: throw NotFoundException("Plurals resource ID #0x${id.toString(16)}")
        val translated = Table.of(locale.language).plurals[name]
        val forms = translated ?: Table.DEFAULT.plurals[name] ?: throw NotFoundException(name)
        val category = pluralCategory(if (translated != null) locale.language else "en", quantity)
        return forms[category] ?: forms.getValue("other")
    }

    class NotFoundException(name: String) : RuntimeException(name)

    /** One language's strings.xml, decoded the way aapt does. */
    private class Table(val strings: Map<String, String>, val plurals: Map<String, Map<String, String>>) {
        companion object {
            private val cache = ConcurrentHashMap<String, Table>()
            val DEFAULT: Table get() = of("")

            /**
             * [language]'s strings, the Android app's and the desktop-only ones together; empty when
             * there are none in it ("en" is the default file).
             */
            fun of(language: String): Table = cache.getOrPut(if (language == "en") "" else language) {
                val dir = if (language.isEmpty() || language == "en") "values" else "values-$language"
                val tables = listOf("android-res", "desktop-res").mapNotNull { root ->
                    Resources::class.java.getResourceAsStream("/$root/$dir/strings.xml")?.use { load(it) }
                }
                Table(tables.fold(emptyMap()) { all, t -> all + t.strings }, tables.fold(emptyMap()) { all, t -> all + t.plurals })
            }

            private fun load(input: java.io.InputStream): Table {
                val root = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(input).documentElement
                val strings = HashMap<String, String>()
                val plurals = HashMap<String, Map<String, String>>()
                val nodes = root.childNodes
                for (i in 0 until nodes.length) {
                    val node = nodes.item(i) as? org.w3c.dom.Element ?: continue
                    val name = node.getAttribute("name")
                    when (node.tagName) {
                        "string" -> strings[name] = decode(node.textContent)
                        "plurals" -> {
                            val items = node.getElementsByTagName("item")
                            plurals[name] = (0 until items.length).map { items.item(it) as org.w3c.dom.Element }
                                .associate { it.getAttribute("quantity") to decode(it.textContent) }
                        }
                    }
                }
                return Table(strings, plurals)
            }
        }
    }

    companion object {
        // The JVM's start-up default: Locale.setDefault (the app's own language) doesn't change these.
        private val system = Resources(Configuration(LocaleList(
            Locale.of(System.getProperty("user.language") ?: "en", System.getProperty("user.country") ?: "")
        )))
        private val byLocale = ConcurrentHashMap<Locale, Resources>()

        /** The computer's language, whatever language the app picked for itself. */
        @JvmStatic
        fun getSystem(): Resources = system

        /** Strings in [locale]. Android's Context.resources is this for the app's language. */
        fun of(locale: Locale): Resources = byLocale.getOrPut(locale) { Resources(Configuration(LocaleList(locale))) }

        /**
         * The text of a strings.xml value: \' \" \\ \n \t \uXXXX escapes, unescaped double quotes
         * removed (they only keep whitespace), and whitespace runs outside quotes made one space.
         */
        internal fun decode(raw: String): String {
            val out = StringBuilder(raw.length)
            var quoted = false
            var i = 0
            while (i < raw.length) {
                val c = raw[i]
                when {
                    c == '\\' && i + 1 < raw.length -> {
                        val next = raw[++i]
                        when (next) {
                            'n' -> out.append('\n')
                            't' -> out.append('\t')
                            'u' -> if (i + 4 < raw.length) {
                                out.append(raw.substring(i + 1, i + 5).toInt(16).toChar())
                                i += 4
                            }
                            else -> out.append(next)
                        }
                    }
                    c == '"' -> quoted = !quoted
                    c.isWhitespace() && !quoted -> {
                        if (out.isNotEmpty() && out.last() != ' ') out.append(' ')
                        while (i + 1 < raw.length && raw[i + 1].isWhitespace()) i++
                    }
                    else -> out.append(c)
                }
                i++
            }
            return out.trimEnd(' ').toString()
        }

        /**
         * CLDR's plural category for a whole number in the app's languages (each has only "one" and
         * "other"). Hindi, Bengali, Gujarati, Kannada and Punjabi count 0 as "one" too.
         */
        internal fun pluralCategory(language: String, count: Int): String = when (language) {
            "hi", "bn", "gu", "kn", "pa" -> if (count == 0 || count == 1) "one" else "other"
            else -> if (count == 1) "one" else "other"
        }
    }
}

/** Desktop stand-in: only the locales, which is what the shared code reads. */
class Configuration(locales: LocaleList) {
    var locales: LocaleList = locales
        private set

    constructor(other: Configuration) : this(other.locales)

    fun setLocales(locales: LocaleList) {
        this.locales = locales
    }
}
