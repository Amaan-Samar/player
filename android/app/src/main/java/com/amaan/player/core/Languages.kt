package com.amaan.player.core

import java.text.Normalizer
import java.util.Locale

/**
 * Language normalization + display names. Mirrors §2 of shared/rule-engine-spec.md exactly.
 * Pure Kotlin — no Android dependencies.
 */
object Languages {
    const val UNKNOWN_LANGUAGE = "__unknown__"

    /** canonical code -> English display name */
    val DISPLAY_NAMES: Map<String, String> = linkedMapOf(
        "en" to "English",
        "zh" to "Chinese",
        "ja" to "Japanese",
        "ko" to "Korean",
        "es" to "Spanish",
        "fr" to "French",
        "de" to "German",
        "hi" to "Hindi",
        "ar" to "Arabic",
        "pt" to "Portuguese",
        "ru" to "Russian",
        "it" to "Italian",
        "nl" to "Dutch",
        "tr" to "Turkish",
        "vi" to "Vietnamese",
        "th" to "Thai",
        "id" to "Indonesian",
        "ms" to "Malay",
        "sv" to "Swedish",
        "pl" to "Polish",
        "uk" to "Ukrainian",
        "he" to "Hebrew",
        "fa" to "Persian",
        "ur" to "Urdu",
        "bn" to "Bengali",
        "ta" to "Tamil",
        "te" to "Telugu",
        "mr" to "Marathi",
        "gu" to "Gujarati",
        "pa" to "Punjabi",
        "kn" to "Kannada",
        "ml" to "Malayalam",
    )

    /** canonical code -> aliases (beyond the code itself) */
    private val RAW_ALIASES: Map<String, List<String>> = linkedMapOf(
        "en" to listOf("eng", "english"),
        "zh" to listOf("zho", "chi", "cmn", "chinese", "mandarin", "中文", "汉语", "普通话"),
        "ja" to listOf("jpn", "japanese", "日本語", "日语"),
        "ko" to listOf("kor", "korean", "한국어", "韩语"),
        "es" to listOf("spa", "spanish", "español", "castellano"),
        "fr" to listOf("fra", "fre", "french", "français", "francais"),
        "de" to listOf("deu", "ger", "german", "deutsch"),
        "hi" to listOf("hin", "hindi", "हिन्दी", "हिंदी"),
        "ar" to listOf("ara", "arabic", "العربية", "阿拉伯语"),
        "pt" to listOf("por", "portuguese", "português", "portugues"),
        "ru" to listOf("rus", "russian", "русский"),
        "it" to listOf("ita", "italian", "italiano"),
        "nl" to listOf("nld", "dut", "dutch", "nederlands"),
        "tr" to listOf("tur", "turkish", "türkçe", "turkce"),
        "vi" to listOf("vie", "vietnamese", "tiếng việt", "tieng viet"),
        "th" to listOf("tha", "thai", "ไทย"),
        "id" to listOf("ind", "in", "indonesian", "bahasa indonesia"),
        "ms" to listOf("msa", "may", "malay", "bahasa melayu"),
        "sv" to listOf("swe", "swedish", "svenska"),
        "pl" to listOf("pol", "polish", "polski"),
        "uk" to listOf("ukr", "ukrainian", "українська"),
        "he" to listOf("heb", "iw", "hebrew", "עברית"),
        "fa" to listOf("fas", "per", "persian", "farsi", "فارسی"),
        "ur" to listOf("urd", "urdu", "اردو"),
        "bn" to listOf("ben", "bengali", "bangla", "বাংলা"),
        "ta" to listOf("tam", "tamil", "தமிழ்"),
        "te" to listOf("tel", "telugu", "తెలుగు"),
        "mr" to listOf("mar", "marathi", "मराठी"),
        "gu" to listOf("guj", "gujarati", "ગુજરાતી"),
        "pa" to listOf("pan", "punjabi", "ਪੰਜਾਬੀ"),
        "kn" to listOf("kan", "kannada", "ಕನ್ನಡ"),
        "ml" to listOf("mal", "malayalam", "മലയാളം"),
    )

    private val UNKNOWN_MARKERS: Set<String> = setOf(
        "und", "unk", "unknown", "unknown language", "zxx", "mul", "mis", "none", "null", "n/a",
    )

    private val PRIMARY_CODE_REGEX = Regex("^[a-z]{2,3}$")

    private val ALIASES: Map<String, String> = buildMap {
        for ((code, display) in DISPLAY_NAMES) {
            put(normalizeKey(code), code)
            put(normalizeKey(display), code)
        }
        for ((code, aliases) in RAW_ALIASES) {
            put(normalizeKey(code), code)
            for (alias in aliases) put(normalizeKey(alias), code)
        }
    }

    private val NORMALIZED_UNKNOWN: Set<String> = UNKNOWN_MARKERS.map { normalizeKey(it) }.toSet()

    private fun normalizeKey(raw: String): String =
        Normalizer.normalize(raw.trim().lowercase(Locale.ROOT).replace('_', '-'), Normalizer.Form.NFC)

    /**
     * Normalize a raw language string to a canonical code, or null for unknown/empty/invalid input.
     */
    fun normalize(raw: String?): String? {
        if (raw == null) return null
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return null
        val key = normalizeKey(trimmed)
        if (key.isEmpty()) return null

        // 3. whole-string alias / unknown marker match
        ALIASES[key]?.let { return it }
        if (key in NORMALIZED_UNKNOWN) return null

        // 4. primary subtag
        val primary = key.substringBefore('-')
        if (primary.isEmpty()) return null
        ALIASES[primary]?.let { return it }
        if (primary in NORMALIZED_UNKNOWN) return null
        if (PRIMARY_CODE_REGEX.matches(primary)) return primary
        return null
    }

    /** English display name for a canonical code, or the code itself when not in the table. */
    fun displayName(code: String): String = DISPLAY_NAMES[code] ?: code
}

/** Spec-named top-level helper: normalize a raw language string. */
fun normalizeLanguage(raw: String?): String? = Languages.normalize(raw)

/** Spec-named top-level helper: English display name for a language code. */
fun languageDisplayName(code: String): String = Languages.displayName(code)
