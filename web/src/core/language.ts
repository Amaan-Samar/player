/**
 * Language normalization and display names.
 * MUST match shared/rule-engine-spec.md §2 and the Kotlin Language.kt tables.
 */

interface LanguageDef {
  code: string;
  name: string;
  aliases: string[];
}

export const LANGUAGES: LanguageDef[] = [
  { code: "en", name: "English", aliases: ["eng", "english"] },
  { code: "zh", name: "Chinese", aliases: ["zho", "chi", "cmn", "chinese", "mandarin", "中文", "汉语", "普通话"] },
  { code: "ja", name: "Japanese", aliases: ["jpn", "japanese", "日本語", "日语"] },
  { code: "ko", name: "Korean", aliases: ["kor", "korean", "한국어", "韩语"] },
  { code: "es", name: "Spanish", aliases: ["spa", "spanish", "español", "castellano"] },
  { code: "fr", name: "French", aliases: ["fra", "fre", "french", "français", "francais"] },
  { code: "de", name: "German", aliases: ["deu", "ger", "german", "deutsch"] },
  { code: "hi", name: "Hindi", aliases: ["hin", "hindi", "हिन्दी", "हिंदी"] },
  { code: "ar", name: "Arabic", aliases: ["ara", "arabic", "العربية", "阿拉伯语"] },
  { code: "pt", name: "Portuguese", aliases: ["por", "portuguese", "português", "portugues"] },
  { code: "ru", name: "Russian", aliases: ["rus", "russian", "русский"] },
  { code: "it", name: "Italian", aliases: ["ita", "italian", "italiano"] },
  { code: "nl", name: "Dutch", aliases: ["nld", "dut", "dutch", "nederlands"] },
  { code: "tr", name: "Turkish", aliases: ["tur", "turkish", "türkçe", "turkce"] },
  { code: "vi", name: "Vietnamese", aliases: ["vie", "vietnamese", "tiếng việt", "tieng viet"] },
  { code: "th", name: "Thai", aliases: ["tha", "thai", "ไทย"] },
  { code: "id", name: "Indonesian", aliases: ["ind", "in", "indonesian", "bahasa indonesia"] },
  { code: "ms", name: "Malay", aliases: ["msa", "may", "malay", "bahasa melayu"] },
  { code: "sv", name: "Swedish", aliases: ["swe", "swedish", "svenska"] },
  { code: "pl", name: "Polish", aliases: ["pol", "polish", "polski"] },
  { code: "uk", name: "Ukrainian", aliases: ["ukr", "ukrainian", "українська"] },
  { code: "he", name: "Hebrew", aliases: ["heb", "iw", "hebrew", "עברית"] },
  { code: "fa", name: "Persian", aliases: ["fas", "per", "persian", "farsi", "فارسی"] },
  { code: "ur", name: "Urdu", aliases: ["urd", "urdu", "اردو"] },
  { code: "bn", name: "Bengali", aliases: ["ben", "bengali", "bangla", "বাংলা"] },
  { code: "ta", name: "Tamil", aliases: ["tam", "tamil", "தமிழ்"] },
  { code: "te", name: "Telugu", aliases: ["tel", "telugu", "తెలుగు"] },
  { code: "mr", name: "Marathi", aliases: ["mar", "marathi", "मराठी"] },
  { code: "gu", name: "Gujarati", aliases: ["guj", "gujarati", "ગુજરાતી"] },
  { code: "pa", name: "Punjabi", aliases: ["pan", "punjabi", "ਪੰਜਾਬੀ"] },
  { code: "kn", name: "Kannada", aliases: ["kan", "kannada", "ಕನ್ನಡ"] },
  { code: "ml", name: "Malayalam", aliases: ["mal", "malayalam", "മലയാളം"] },
];

export const UNKNOWN_MARKERS = new Set([
  "und",
  "unk",
  "unknown",
  "unknown language",
  "zxx",
  "mul",
  "mis",
  "none",
  "null",
  "n/a",
]);

const CODE_TO_NAME = new Map<string, string>();
const ALIAS_TO_CODE = new Map<string, string>();

for (const lang of LANGUAGES) {
  CODE_TO_NAME.set(lang.code, lang.name);
  ALIAS_TO_CODE.set(lang.code, lang.code);
  for (const alias of lang.aliases) {
    ALIAS_TO_CODE.set(alias.normalize("NFC").toLowerCase(), lang.code);
  }
}

function preprocess(raw: string): string {
  return raw.trim().normalize("NFC").toLowerCase().replace(/_/g, "-");
}

/** Normalize a raw language tag / name to a canonical lowercase code, or null when unknown. */
export function normalizeLanguage(raw: unknown): string | null {
  if (typeof raw !== "string") return null;
  const s = preprocess(raw);
  if (s.length === 0) return null;
  if (UNKNOWN_MARKERS.has(s)) return null;
  const direct = ALIAS_TO_CODE.get(s);
  if (direct !== undefined) return direct;

  const primary = s.split("-")[0];
  if (UNKNOWN_MARKERS.has(primary)) return null;
  const mapped = ALIAS_TO_CODE.get(primary);
  if (mapped !== undefined) return mapped;
  if (/^[a-z]{2,3}$/.test(primary)) return primary;
  return null;
}

/** English display name for a canonical code; falls back to the code itself. */
export function languageDisplayName(code: string): string {
  return CODE_TO_NAME.get(code) ?? code;
}

/** Display label for a track language (null → "Unknown"). */
export function languageLabel(code: string | null): string {
  return code ? languageDisplayName(code) : "Unknown";
}

/** Suggestions for the language editor (code + common aliases). */
export function languageSuggestions(): Array<{ code: string; name: string }> {
  return LANGUAGES.map((l) => ({ code: l.code, name: l.name }));
}
