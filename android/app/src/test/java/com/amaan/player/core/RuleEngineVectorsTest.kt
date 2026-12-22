package com.amaan.player.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.JsonElement
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Cross-platform conformance tests driven by shared/testdata/rule-cases.json.
 * Fails loudly on any mismatch against the shared spec vectors.
 */
class RuleEngineVectorsTest {

    private val root: JsonObject by lazy {
        val candidates = listOf(
            File("../../shared/testdata/rule-cases.json"),
            File("../shared/testdata/rule-cases.json"),
            File("shared/testdata/rule-cases.json"),
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("rule-cases.json not found in ${candidates.map { it.absolutePath }}", file)
        Json.parseToJsonElement(file!!.readText()).jsonObject
    }

    // ---- harness parsing -----------------------------------------------------------------------

    private fun JsonElement.asStringOrNull(): String? {
        if (this is JsonNull) return null
        return (this as? JsonPrimitive)?.takeIf { it.isString }?.content
    }

    private fun parseTrack(obj: JsonObject): Track {
        val durationEl = obj["durationSeconds"]
        val duration: Double? = when {
            durationEl == null || durationEl is JsonNull -> null
            else -> {
                val p = durationEl.jsonPrimitive
                when {
                    p.content == "NaN" -> Double.NaN
                    p.content == "Infinity" -> Double.POSITIVE_INFINITY
                    else -> p.doubleOrNull
                }
            }
        }
        return Track(
            id = obj["id"]!!.jsonPrimitive.content,
            title = obj["title"]?.asStringOrNull() ?: "",
            durationSeconds = duration,
            isLive = obj["isLive"]?.let { if (it is JsonNull) false else it.jsonPrimitive.booleanOrNull } ?: false,
            language = obj["language"]?.asStringOrNull(),
            dedupeKey = obj["dedupeKey"]?.asStringOrNull(),
        )
    }

    private fun parseRules(arr: JsonArray): List<AutoPlaylistRule> = arr.map { element ->
        val rule = RuleJson.parseRule(element.jsonObject)
        assertNotNull("Failed to parse rule: $element", rule)
        rule!!
    }

    // ---- languageNormalization -----------------------------------------------------------------

    @Test
    fun languageNormalizationMatchesVectors() {
        val cases = root["languageNormalization"]!!.jsonArray
        assertTrue(cases.isNotEmpty())
        for (case in cases) {
            val input = case.jsonObject["input"]?.asStringOrNull()
            val expected = case.jsonObject["expected"]?.asStringOrNull()
            val actual = normalizeLanguage(input)
            assertEquals("normalizeLanguage(${case.jsonObject["input"]})", expected, actual)
        }
    }

    // ---- languageDisplayNames ------------------------------------------------------------------

    @Test
    fun languageDisplayNamesMatchVectors() {
        val cases = root["languageDisplayNames"]!!.jsonArray
        assertEquals(33, cases.size) // 32 table languages + "fil" pass-through
        for (case in cases) {
            val code = case.jsonObject["code"]!!.jsonPrimitive.content
            val expected = case.jsonObject["expected"]!!.jsonPrimitive.content
            assertEquals("languageDisplayName($code)", expected, languageDisplayName(code))
        }
    }

    // ---- computeCases --------------------------------------------------------------------------

    @Test
    fun computeCasesMatchVectors() {
        val cases = root["computeCases"]!!.jsonArray
        assertTrue(cases.isNotEmpty())
        for (caseEl in cases) {
            val case = caseEl.jsonObject
            val name = case["name"]!!.jsonPrimitive.content
            val tracks = case["tracks"]!!.jsonArray.map { parseTrack(it.jsonObject) }
            val rules = parseRules(case["rules"]!!.jsonArray)
            val overrides = case["overrides"]!!.jsonArray.map { o ->
                val obj = o.jsonObject
                Override(
                    playlistId = obj["playlistId"]!!.jsonPrimitive.content,
                    trackId = obj["trackId"]!!.jsonPrimitive.content,
                    mode = obj["mode"]!!.jsonPrimitive.content,
                )
            }
            val options = case["options"]!!.jsonObject
            val now = options["now"]!!.jsonPrimitive.longOrNull!!
            val maxAutoPlaylists = options["maxAutoPlaylists"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull ?: 50

            val result = RuleEngine.computeMemberships(tracks, rules, overrides, now, maxAutoPlaylists)

            val expected = case["expected"]!!.jsonObject
            val expectedMemberships = expected["memberships"]!!.jsonObject
            val expectedSkipped = expected["skippedRuleIds"]!!.jsonArray.map { it.jsonPrimitive.content }

            // Membership keys (and their order) must match exactly.
            assertEquals("[$name] membership rule ids", expectedMemberships.keys.toList(), result.memberships.keys.toList())
            for ((ruleId, expectedIdsEl) in expectedMemberships) {
                val expectedIds = expectedIdsEl.jsonArray.map { it.jsonPrimitive.content }
                val membership = result.memberships[ruleId]
                assertNotNull("[$name] missing membership for $ruleId", membership)
                assertEquals("[$name] members of $ruleId", expectedIds, membership!!.trackIds)
                assertEquals("[$name] lastComputed of $ruleId", now, membership.lastComputed)
            }
            assertEquals("[$name] skippedRuleIds", expectedSkipped, result.skippedRuleIds)
            if (expectedSkipped.isEmpty()) {
                assertTrue("[$name] expected no warnings", result.warnings.isEmpty())
            } else {
                assertEquals("[$name] warning count", 1, result.warnings.size)
                assertEquals(
                    "Auto playlist limit ($maxAutoPlaylists) reached; ${expectedSkipped.size} rule(s) skipped",
                    result.warnings.first(),
                )
            }
        }
    }

    // ---- syncCases -----------------------------------------------------------------------------

    @Test
    fun syncCasesMatchVectors() {
        val cases = root["syncCases"]!!.jsonArray
        assertTrue(cases.isNotEmpty())
        for (caseEl in cases) {
            val case = caseEl.jsonObject
            val name = case["name"]!!.jsonPrimitive.content
            val existingEl = case["existingRules"]!!
            val existingRules: List<AutoPlaylistRule> = when {
                existingEl is JsonPrimitive && existingEl.content == "defaults" -> RuleEngine.createDefaultRules(0)
                existingEl is JsonArray -> parseRules(existingEl)
                else -> error("[$name] invalid existingRules")
            }
            val tracks = case["tracks"]!!.jsonArray.map { parseTrack(it.jsonObject) }
            val options = case["options"]!!.jsonObject
            val now = options["now"]!!.jsonPrimitive.longOrNull!!
            val combined = options["combinedPlaylistsEnabled"]?.let { if (it is JsonNull) false else it.jsonPrimitive.booleanOrNull } ?: false
            val maxAutoPlaylists = options["maxAutoPlaylists"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.intOrNull ?: 50

            val result = RuleEngine.syncGeneratedRules(tracks, existingRules, combined, now, maxAutoPlaylists)

            val expected = case["expected"]!!.jsonObject
            val expectedRuleIds = expected["ruleIds"]!!.jsonArray.map { it.jsonPrimitive.content }
            val expectedAdded = expected["addedRuleIds"]!!.jsonArray.map { it.jsonPrimitive.content }
            val expectedRemoved = expected["removedRuleIds"]!!.jsonArray.map { it.jsonPrimitive.content }
            val expectedSkipped = expected["skippedGeneratedIds"]!!.jsonArray.map { it.jsonPrimitive.content }

            assertEquals("[$name] ruleIds", expectedRuleIds, result.rules.map { it.id })
            assertEquals("[$name] addedRuleIds", expectedAdded, result.addedRuleIds)
            assertEquals("[$name] removedRuleIds", expectedRemoved, result.removedRuleIds)
            assertEquals("[$name] skippedGeneratedIds", expectedSkipped, result.skippedGeneratedIds)

            if (expectedSkipped.isEmpty()) {
                assertTrue("[$name] expected no warnings", result.warnings.isEmpty())
            } else {
                assertEquals("[$name] warning count", 1, result.warnings.size)
                assertEquals(
                    "Auto playlist limit ($maxAutoPlaylists) reached; ${expectedSkipped.size} generated rule(s) were not added",
                    result.warnings.first(),
                )
            }

            // Newly generated rules carry createdAt = now and lastComputed = null.
            val addedSet = expectedAdded.toSet()
            for (rule in result.rules) {
                if (rule.id in addedSet) {
                    assertEquals("[$name] createdAt of ${rule.id}", now, rule.createdAt)
                    assertEquals("[$name] lastComputed of ${rule.id}", null, rule.lastComputed)
                }
            }

            val rulesById = expected["rulesById"]?.jsonObject
            if (rulesById != null) {
                for ((ruleId, expectedFieldsEl) in rulesById) {
                    val rule = result.rules.firstOrNull { it.id == ruleId }
                    assertNotNull("[$name] missing rule $ruleId", rule)
                    rule!!
                    val expectedFields = expectedFieldsEl.jsonObject
                    for ((field, expectedValue) in expectedFields) {
                        when (field) {
                            "name" -> assertEquals("[$name] $ruleId.name", expectedValue.jsonPrimitive.content, rule.name)
                            "dimension" -> assertEquals("[$name] $ruleId.dimension", expectedValue.jsonPrimitive.content, rule.dimension)
                            "condition" -> assertEquals("[$name] $ruleId.condition", expectedValue, RuleJson.conditionToJson(rule.condition))
                            "language" -> assertEquals("[$name] $ruleId.language", expectedValue.asStringOrNull(), rule.language)
                            "durationBucketId" -> assertEquals("[$name] $ruleId.durationBucketId", expectedValue.asStringOrNull(), rule.durationBucketId)
                            "autoGenerated" -> assertEquals("[$name] $ruleId.autoGenerated", expectedValue.jsonPrimitive.booleanOrNull, rule.autoGenerated)
                            "builtin" -> assertEquals("[$name] $ruleId.builtin", expectedValue.jsonPrimitive.booleanOrNull, rule.builtin)
                            "enabled" -> assertEquals("[$name] $ruleId.enabled", expectedValue.jsonPrimitive.booleanOrNull, rule.enabled)
                            else -> error("[$name] unexpected field $field in rulesById")
                        }
                    }
                }
            }
        }
    }

    // ---- defaults sanity -----------------------------------------------------------------------

    @Test
    fun defaultRulesMatchSpecTable() {
        val rules = RuleEngine.createDefaultRules(1234L)
        assertEquals(
            listOf("duration-short", "duration-medium", "duration-long", "duration-extended", "duration-marathon", "language-unknown"),
            rules.map { it.id },
        )
        assertEquals(listOf("Short", "Medium", "Long", "Extended", "Marathon", "Unknown Language"), rules.map { it.name })
        assertEquals(
            listOf("duration", "duration", "duration", "duration", "duration", "language"),
            rules.map { it.dimension },
        )
        assertTrue(rules.all { it.enabled && it.builtin && !it.autoGenerated && it.createdAt == 1234L && it.lastComputed == null })
        assertTrue(rules.dropLast(1).all { it.language == null })
        assertTrue(rules.all { it.durationBucketId == null })
        assertEquals("__unknown__", rules.last().language)

        // Sampled from rule-cases.json computeCases[0]
        val shortCond = RuleJson.conditionToJson(rules[0].condition).toString()
        assertEquals(
            """{"all":[{"field":"duration","op":"gte","value":0},{"field":"duration","op":"lt","value":600}]}""",
            shortCond,
        )
        assertEquals("""{"field":"duration","op":"gte","value":7200}""", RuleJson.conditionToJson(rules[4].condition).toString())
        assertEquals(
            """{"field":"language","op":"eq","value":"__unknown__"}""",
            RuleJson.conditionToJson(rules[5].condition).toString(),
        )
    }

    @Test
    fun evaluateConditionNeverThrowsOnMalformedInput() {
        val track = Track(id = "t", durationSeconds = 100.0, language = "ja")
        val malformed: List<RuleCondition?> = listOf(
            null,
            RuleCondition.Invalid,
            RuleCondition.All(emptyList()),
            RuleCondition.Leaf("duration", "gte", JsonPrimitive("600")),
            RuleCondition.Leaf("duration", "gt", JsonPrimitive(600)),
            RuleCondition.Leaf("language", "eq", JsonPrimitive(123)),
            RuleCondition.Leaf("genre", "eq", JsonPrimitive("jazz")),
            RuleCondition.Leaf("duration", "gte", JsonNull),
        )
        for (condition in malformed) {
            assertEquals(false, RuleEngine.evaluateCondition(condition, track))
        }
        // Raw parse of weird JSON payloads
        val weird = listOf("null", "[]", "\"str\"", "{\"all\": 5}", "{\"field\": 1}", "{}", "not json")
        for (text in weird) {
            val parsed = try {
                RuleJson.parseCondition(Json.parseToJsonElement(text))
            } catch (_: Throwable) {
                null
            }
            if (parsed != null) assertEquals(false, RuleEngine.evaluateCondition(parsed, track))
        }
    }

    @Test
    fun nonFiniteAndLiveDurationsAreExcludedButLanguageStillWorks() {
        val rules = RuleEngine.createDefaultRules(0)
        val tracks = listOf(
            Track(id = "nan", durationSeconds = Double.NaN, language = "en"),
            Track(id = "inf", durationSeconds = Double.POSITIVE_INFINITY, language = "en"),
            Track(id = "zero", durationSeconds = 0.0, language = "en"),
            Track(id = "neg", durationSeconds = -10.0, language = "en"),
            Track(id = "live", durationSeconds = 100.0, isLive = true, language = "en"),
            Track(id = "ok", durationSeconds = 100.0, language = "en"),
        )
        val languageEn = AutoPlaylistRule(
            id = "language-en", name = "English", dimension = "language",
            condition = RuleEngine.languageLeaf("eq", "en"), language = "en", autoGenerated = true,
        )
        val result = RuleEngine.computeMemberships(tracks, rules + languageEn, emptyList(), 42L)
        assertEquals(listOf("ok"), result.memberships["duration-short"]!!.trackIds)
        assertEquals(listOf("nan", "inf", "zero", "neg", "live", "ok"), result.memberships["language-en"]!!.trackIds)
        for (bucket in listOf("duration-medium", "duration-long", "duration-extended", "duration-marathon", "language-unknown")) {
            assertEquals(emptyList<String>(), result.memberships[bucket]!!.trackIds)
        }
    }
}
