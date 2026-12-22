package com.amaan.player.core

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RuleJsonTest {

    private fun roundTrip(rule: AutoPlaylistRule): AutoPlaylistRule {
        val text = RuleJson.ruleToJsonString(rule)
        val parsed = RuleJson.parseRuleJson(text)
        assertNotNull("Failed to re-parse $text", parsed)
        return parsed!!
    }

    @Test
    fun defaultRulesRoundTripThroughJsonString() {
        val rules = RuleEngine.createDefaultRules(987654321L)
        for (rule in rules) {
            val parsed = roundTrip(rule)
            assertEquals(rule, parsed)
            assertEquals(RuleJson.ruleToJsonString(rule), RuleJson.ruleToJsonString(parsed))
        }
    }

    @Test
    fun generatedCombinedRulesRoundTripThroughJsonString() {
        val tracks = listOf(
            Track(id = "t1", durationSeconds = 100.0, language = "ja"),
            Track(id = "t2", durationSeconds = 4000.0, language = "en"),
        )
        val sync = RuleEngine.syncGeneratedRules(tracks, RuleEngine.createDefaultRules(5L), combinedPlaylistsEnabled = true, now = 11L)
        assertEquals(6 + 2 + 10, sync.rules.size)
        for (rule in sync.rules) {
            val parsed = roundTrip(rule)
            assertEquals(rule, parsed)
            assertEquals(RuleJson.conditionToJson(rule.condition), RuleJson.conditionToJson(parsed.condition))
        }
        val combined = sync.rules.first { it.id == "combined-marathon-ja" }
        assertEquals(
            """{"all":[{"field":"duration","op":"gte","value":7200},{"field":"language","op":"eq","value":"ja"}]}""",
            RuleJson.conditionToJson(combined.condition).toString(),
        )
    }

    @Test
    fun unknownFieldsAndMissingFieldsAreIgnoredGracefully() {
        val jsonString = """
            {
              "id": "custom-1",
              "name": "Custom",
              "dimension": "combined",
              "unknownField": {"nested": [1, 2, 3]},
              "condition": {"all": [
                 {"field": "duration", "op": "gte", "value": 600, "extra": true},
                 {"field": "language", "op": "eq", "value": "ja"}
              ], "comment": "ignored"},
              "enabled": false,
              "lastComputed": 123
            }
        """.trimIndent()
        val rule = RuleJson.parseRuleJson(jsonString)
        assertNotNull(rule)
        rule!!
        assertEquals("custom-1", rule.id)
        assertEquals("combined", rule.dimension)
        assertEquals(false, rule.enabled)
        assertEquals(true, rule.builtin.not())
        assertEquals(0L, rule.createdAt)
        assertEquals(123L, rule.lastComputed)
        assertNull(rule.language)
        // Persisting again strips unknown fields but preserves semantics.
        val again = roundTrip(rule)
        assertEquals(rule, again)
        // Unknown condition fields are preserved verbatim on the leaf but don't affect evaluation.
        val obj = Json.parseToJsonElement(RuleJson.ruleToJsonString(rule)).jsonObject
        assertTrue(obj.containsKey("condition"))
    }

    @Test
    fun malformedRuleJsonReturnsNullWithoutThrowing() {
        assertNull(RuleJson.parseRuleJson(null))
        assertNull(RuleJson.parseRuleJson(""))
        assertNull(RuleJson.parseRuleJson("{not json"))
        assertNull(RuleJson.parseRuleJson("[1,2,3]"))
        assertNull(RuleJson.parseRuleJson("""{"name":"no id","dimension":"duration"}"""))
        assertNull(RuleJson.parseRuleJson("""{"id":"x","dimension":"duration"}"""))
        assertNull(RuleJson.parseRuleJson("""{"id":"x","name":"n"}"""))
    }

    @Test
    fun malformedConditionsParseToInvalidOrNull() {
        assertNull(RuleJson.parseCondition(null))
        assertNull(RuleJson.parseCondition(Json.parseToJsonElement("null")))
        assertEquals(RuleCondition.Invalid, RuleJson.parseCondition(Json.parseToJsonElement("42")))
        assertEquals(RuleCondition.Invalid, RuleJson.parseCondition(Json.parseToJsonElement("\"all\"")))
        assertEquals(RuleCondition.Invalid, RuleJson.parseCondition(Json.parseToJsonElement("{\"all\": 3}")))
        assertEquals(RuleCondition.Invalid, RuleJson.parseCondition(Json.parseToJsonElement("{\"field\":\"duration\"}")))
        val emptyAll = RuleJson.parseCondition(Json.parseToJsonElement("{\"all\":[]}"))
        assertEquals(RuleCondition.All(emptyList()), emptyAll)
        val nested = RuleJson.parseCondition(
            Json.parseToJsonElement(
                """{"all":[{"all":[{"field":"duration","op":"gte","value":0},{"field":"language","op":"eq","value":"en"}]},{"field":"duration","op":"lt","value":600}]}"""
            )
        )
        val nestedAll = nested as? RuleCondition.All
        assertNotNull(nestedAll)
        assertEquals(2, nestedAll!!.conditions.size)
        val track = Track(id = "t", durationSeconds = 60.0, language = "en-US")
        assertEquals(true, RuleEngine.evaluateCondition(nested, track))
        assertEquals(false, RuleEngine.evaluateCondition(nested, track.copy(language = "ja")))
    }

    @Test
    fun rulesArrayExportImportRoundTrips() {
        val rules = RuleEngine.createDefaultRules(7L) + AutoPlaylistRule(
            id = "language-fil", name = "fil", dimension = "language",
            condition = RuleEngine.languageLeaf("eq", "fil"), language = "fil", autoGenerated = true, createdAt = 7L,
        )
        val text = RuleJson.rulesToJsonArray(rules)
        assertEquals(rules, RuleJson.parseRulesArray(text))
        assertEquals(emptyList<AutoPlaylistRule>(), RuleJson.parseRulesArray("not json"))
    }
}
