package com.amaan.player.core

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * Pure-Kotlin auto-playlist rule engine. Mirrors shared/rule-engine-spec.md §1.3, §3, §4, §5.
 * No Android dependencies, never throws on malformed conditions.
 */
object RuleEngine {

    // ---------------------------------------------------------------------------------------------
    // Condition evaluation (§1.3)
    // ---------------------------------------------------------------------------------------------

    fun evaluateCondition(condition: RuleCondition?, track: Track): Boolean {
        return try {
            when (condition) {
                null -> false
                RuleCondition.Invalid -> false
                is RuleCondition.All -> condition.conditions.isNotEmpty() && condition.conditions.all { evaluateCondition(it, track) }
                is RuleCondition.Leaf -> evaluateLeaf(condition, track)
            }
        } catch (_: Throwable) {
            false
        }
    }

    private fun evaluateLeaf(leaf: RuleCondition.Leaf, track: Track): Boolean {
        val value = leaf.value ?: return false
        if (value is JsonNull || value !is JsonPrimitive) return false
        return when (leaf.field) {
            "duration" -> evaluateDurationLeaf(leaf.op, value, track)
            "language" -> evaluateLanguageLeaf(leaf.op, value, track)
            else -> false
        }
    }

    private fun evaluateDurationLeaf(op: String, value: JsonPrimitive, track: Track): Boolean {
        if (op != "gte" && op != "lt" && op != "eq") return false
        // Value must be a JSON number, not a string / boolean.
        if (value.isString) return false
        val target = value.content.toDoubleOrNull() ?: return false
        if (!target.isFinite()) return false
        // Invalid / unknown duration or live stream => every duration leaf is false.
        val duration = track.durationSeconds ?: return false
        if (!duration.isFinite() || duration <= 0.0 || track.isLive) return false
        return when (op) {
            "gte" -> duration >= target
            "lt" -> duration < target
            "eq" -> duration == target
            else -> false
        }
    }

    private fun evaluateLanguageLeaf(op: String, value: JsonPrimitive, track: Track): Boolean {
        if (op != "eq" && op != "neq") return false
        if (!value.isString) return false
        val rawTarget = value.content
        val target = if (rawTarget == UNKNOWN_LANGUAGE) UNKNOWN_LANGUAGE else normalizeLanguage(rawTarget)
        val language = normalizeLanguage(track.language)
        return when (op) {
            "eq" -> when {
                target == UNKNOWN_LANGUAGE -> language == null
                language == null || target == null -> false
                else -> language == target
            }
            "neq" -> when {
                // Unknown language never satisfies a specific-language comparison, negated or not.
                language == null || target == null -> false
                target == UNKNOWN_LANGUAGE -> true
                else -> language != target
            }
            else -> false
        }
    }

    // ---------------------------------------------------------------------------------------------
    // Condition builders
    // ---------------------------------------------------------------------------------------------

    fun durationLeaf(op: String, seconds: Long): RuleCondition.Leaf =
        RuleCondition.Leaf("duration", op, JsonPrimitive(seconds))

    fun languageLeaf(op: String, code: String): RuleCondition.Leaf =
        RuleCondition.Leaf("language", op, JsonPrimitive(code))

    fun allOf(vararg conditions: RuleCondition): RuleCondition.All = RuleCondition.All(conditions.toList())

    fun durationBucketLeaves(bucketId: String): List<RuleCondition.Leaf>? = when (bucketId) {
        "short" -> listOf(durationLeaf("gte", 0), durationLeaf("lt", 600))
        "medium" -> listOf(durationLeaf("gte", 600), durationLeaf("lt", 1800))
        "long" -> listOf(durationLeaf("gte", 1800), durationLeaf("lt", 3600))
        "extended" -> listOf(durationLeaf("gte", 3600), durationLeaf("lt", 7200))
        "marathon" -> listOf(durationLeaf("gte", 7200))
        else -> null
    }

    // ---------------------------------------------------------------------------------------------
    // Default rules (§3)
    // ---------------------------------------------------------------------------------------------

    fun createDefaultRules(now: Long): List<AutoPlaylistRule> {
        val durationRules = listOf(
            Triple("duration-short", "Short", "short"),
            Triple("duration-medium", "Medium", "medium"),
            Triple("duration-long", "Long", "long"),
            Triple("duration-extended", "Extended", "extended"),
        ).map { (id, name, bucket) ->
            AutoPlaylistRule(
                id = id,
                name = name,
                dimension = "duration",
                condition = RuleCondition.All(durationBucketLeaves(bucket)!!),
                enabled = true,
                builtin = true,
                autoGenerated = false,
                language = null,
                durationBucketId = null,
                createdAt = now,
                lastComputed = null,
            )
        }
        val marathon = AutoPlaylistRule(
            id = "duration-marathon",
            name = "Marathon",
            dimension = "duration",
            condition = durationLeaf("gte", 7200),
            enabled = true,
            builtin = true,
            autoGenerated = false,
            language = null,
            durationBucketId = null,
            createdAt = now,
            lastComputed = null,
        )
        val unknownLanguage = AutoPlaylistRule(
            id = "language-unknown",
            name = "Unknown Language",
            dimension = "language",
            condition = languageLeaf("eq", UNKNOWN_LANGUAGE),
            enabled = true,
            builtin = true,
            autoGenerated = false,
            language = UNKNOWN_LANGUAGE,
            durationBucketId = null,
            createdAt = now,
            lastComputed = null,
        )
        return durationRules + marathon + unknownLanguage
    }

    // ---------------------------------------------------------------------------------------------
    // Materialization (§4)
    // ---------------------------------------------------------------------------------------------

    fun computeMemberships(
        tracks: List<Track>,
        rules: List<AutoPlaylistRule>,
        overrides: List<Override>,
        now: Long,
        maxAutoPlaylists: Int = MAX_AUTO_PLAYLISTS,
    ): ComputeResult {
        // 1. Dedupe library by dedupeKey, keeping the first occurrence. Keyless tracks are never deduped.
        val seenKeys = HashSet<String>()
        val library = ArrayList<Track>(tracks.size)
        for (track in tracks) {
            val key = track.dedupeKey
            if (key.isNullOrEmpty()) {
                library.add(track)
            } else if (seenKeys.add(key)) {
                library.add(track)
            }
        }
        val keptById = LinkedHashMap<String, Track>(library.size)
        for (track in library) keptById.putIfAbsent(track.id, track)

        // 2. Normalize overrides: last entry for the same (playlistId, trackId) wins; insertion order
        //    of the first appearance is preserved (LinkedHashMap keeps original position on re-put).
        val normalizedOverrides = LinkedHashMap<Pair<String, String>, String>()
        for (override in overrides) {
            normalizedOverrides[override.playlistId to override.trackId] = override.mode
        }

        // 3. Materialize rules in order.
        val memberships = LinkedHashMap<String, Membership>()
        val skipped = ArrayList<String>()
        var processed = 0

        for (rule in rules) {
            if (!rule.enabled) continue
            if (processed >= maxAutoPlaylists) {
                skipped.add(rule.id)
                continue
            }
            processed++

            val members = LinkedHashSet<String>()
            for (track in library) {
                if (evaluateCondition(rule.condition, track)) members.add(track.id)
            }
            // Remove excluded pins.
            for ((pair, mode) in normalizedOverrides) {
                if (pair.first == rule.id && mode == Override.MODE_EXCLUDE) {
                    members.remove(pair.second)
                }
            }
            // Append included pins (not already present) in override first-appearance order.
            for ((pair, mode) in normalizedOverrides) {
                if (pair.first == rule.id && mode == Override.MODE_INCLUDE && keptById.containsKey(pair.second)) {
                    members.add(pair.second)
                }
            }
            memberships[rule.id] = Membership(members.toList(), now)
        }

        val warnings = if (skipped.isNotEmpty()) {
            listOf("Auto playlist limit ($maxAutoPlaylists) reached; ${skipped.size} rule(s) skipped")
        } else {
            emptyList()
        }
        return ComputeResult(memberships, skipped, warnings)
    }

    // ---------------------------------------------------------------------------------------------
    // Generated rules (§5)
    // ---------------------------------------------------------------------------------------------

    fun syncGeneratedRules(
        tracks: List<Track>,
        existingRules: List<AutoPlaylistRule>,
        combinedPlaylistsEnabled: Boolean,
        now: Long,
        maxAutoPlaylists: Int = MAX_AUTO_PLAYLISTS,
    ): SyncResult {
        val rules = existingRules.toMutableList()
        val removed = ArrayList<String>()
        val added = ArrayList<String>()
        val skipped = ArrayList<String>()

        // 2. When combined playlists are disabled, remove auto-generated combined rules only.
        if (!combinedPlaylistsEnabled) {
            val iterator = rules.iterator()
            while (iterator.hasNext()) {
                val rule = iterator.next()
                if (rule.dimension == "combined" && rule.autoGenerated) {
                    removed.add(rule.id)
                    iterator.remove()
                }
            }
        }

        // 3. Distinct normalized languages across ALL tracks, sorted ascending by code.
        val languages = tracks.mapNotNull { normalizeLanguage(it.language) }.distinct().sorted()

        // 5. Language rules.
        for (code in languages) {
            if (rules.any { it.dimension == "language" && it.language == code }) continue
            val candidateId = "language-$code"
            if (rules.size >= maxAutoPlaylists) {
                skipped.add(candidateId)
                continue
            }
            rules.add(
                AutoPlaylistRule(
                    id = candidateId,
                    name = languageDisplayName(code),
                    dimension = "language",
                    condition = languageLeaf("eq", code),
                    enabled = true,
                    builtin = false,
                    autoGenerated = true,
                    language = code,
                    durationBucketId = null,
                    createdAt = now,
                    lastComputed = null,
                )
            )
            added.add(candidateId)
        }

        // 6. Combined rules (duration bucket x language) when enabled.
        if (combinedPlaylistsEnabled) {
            for (code in languages) {
                for (bucket in DURATION_BUCKETS) {
                    val candidateId = "combined-${bucket.id}-$code"
                    if (rules.any { it.id == candidateId }) continue
                    if (rules.size >= maxAutoPlaylists) {
                        skipped.add(candidateId)
                        continue
                    }
                    val bucketLeaves = durationBucketLeaves(bucket.id).orEmpty()
                    val condition = RuleCondition.All(bucketLeaves + languageLeaf("eq", code))
                    rules.add(
                        AutoPlaylistRule(
                            id = candidateId,
                            name = "${bucket.name} ${languageDisplayName(code)}",
                            dimension = "combined",
                            condition = condition,
                            enabled = true,
                            builtin = false,
                            autoGenerated = true,
                            language = code,
                            durationBucketId = bucket.id,
                            createdAt = now,
                            lastComputed = null,
                        )
                    )
                    added.add(candidateId)
                }
            }
        }

        val warnings = if (skipped.isNotEmpty()) {
            listOf("Auto playlist limit ($maxAutoPlaylists) reached; ${skipped.size} generated rule(s) were not added")
        } else {
            emptyList()
        }
        return SyncResult(
            rules = rules,
            addedRuleIds = added,
            removedRuleIds = removed,
            skippedGeneratedIds = skipped,
            warnings = warnings,
        )
    }
}
