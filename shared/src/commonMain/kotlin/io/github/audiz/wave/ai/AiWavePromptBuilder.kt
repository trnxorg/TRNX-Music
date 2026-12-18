package io.github.audiz.wave.ai

import io.github.audiz.likes.LikedTrackEntry
import io.github.audiz.models.FullTrackInfo
import io.github.audiz.player.TrackPlayStatEntry
import io.ktor.util.date.GMTDate

object AiWavePromptBuilder {

    fun formatLocalDateTime(nowMs: Long, tzOffsetMs: Long): String {
        val local = GMTDate(nowMs + tzOffsetMs)
        val y = local.year.toString().padStart(4, '0')
        val m = (local.month.ordinal + 1).toString().padStart(2, '0')
        val d = local.dayOfMonth.toString().padStart(2, '0')
        val h = local.hours.toString().padStart(2, '0')
        val min = local.minutes.toString().padStart(2, '0')
        val dow = local.dayOfWeek.value
        return "$y-$m-$d ($dow), $h:$min"
    }

    fun formatTrackLabel(artist: String, title: String): String {
        val cleanArtist = artist
            .split(",")
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .joinToString(" & ")
        val cleanTitle = title.trim()
        return if (cleanArtist.isNotEmpty()) "$cleanArtist — $cleanTitle" else cleanTitle
    }

    fun buildTasteDigest(
        likes: List<LikedTrackEntry>,
        stats: List<TrackPlayStatEntry>,
    ): String {
        val genreCounts = LinkedHashMap<String, Int>()
        val artistCounts = LinkedHashMap<String, Int>()
        val decadeCounts = LinkedHashMap<Int, Int>()

        for (like in likes) {
            val g = like.genre?.trim()?.lowercase().orEmpty()
            if (g.isNotEmpty()) genreCounts[g] = (genreCounts[g] ?: 0) + 1
            val primaryArtist = like.artist.substringBefore(",").trim()
            if (primaryArtist.isNotEmpty()) artistCounts[primaryArtist] = (artistCounts[primaryArtist] ?: 0) + 1
            val year = like.year ?: 0
            if (year in 1950..2035) {
                val decade = (year / 10) * 10
                decadeCounts[decade] = (decadeCounts[decade] ?: 0) + 1
            }
        }

        val topGenres = genreCounts.entries.sortedByDescending { it.value }.take(10)
            .joinToString(", ") { "${it.key}(${it.value})" }
        val topArtists = artistCounts.entries.sortedByDescending { it.value }.take(15)
            .joinToString(", ") { "${it.key}(${it.value})" }
        val decades = decadeCounts.entries.sortedBy { it.key }
            .joinToString(", ") { "${it.key}s(${it.value})" }

        val recentLikes = likes.sortedByDescending { it.likedAt }.take(6)
            .joinToString("; ") { formatTrackLabel(it.artist, it.title) }
        val heavyRotation = stats
            .filter { it.completedCount >= 2 }
            .sortedWith(compareByDescending<TrackPlayStatEntry> { it.completedCount }.thenByDescending { it.lastCompletedAt })
            .take(6)
            .joinToString("; ") { "${formatTrackLabel(it.artist, it.title)} (x${it.completedCount})" }
        val oftenSkipped = stats
            .filter { it.skipCount >= 2 && it.completedCount == 0 }
            .sortedWith(compareByDescending<TrackPlayStatEntry> { it.skipCount }.thenByDescending { it.lastSkippedAt })
            .take(5)
            .joinToString("; ") { formatTrackLabel(it.artist, it.title) }

        return buildString {
            appendLine("USER TASTE DIGEST (${likes.size} likes, ${stats.size} tracked):")
            if (topGenres.isNotEmpty()) appendLine("Genres: $topGenres")
            if (decades.isNotEmpty()) appendLine("Decades: $decades")
            if (topArtists.isNotEmpty()) appendLine("Top artists: $topArtists")
            if (recentLikes.isNotEmpty()) appendLine("Recent likes: $recentLikes")
            if (heavyRotation.isNotEmpty()) appendLine("Heavy rotation: $heavyRotation")
            if (oftenSkipped.isNotEmpty()) append("Often skipped: $oftenSkipped")
        }.trimEnd()
    }

    fun buildWavePlanPrompts(
        tasteDigest: String,
        userRequest: String,
        nowMs: Long,
        tzOffsetMs: Long,
    ): Pair<String, String> {
        val localNow = formatLocalDateTime(nowMs, tzOffsetMs)
        val system = """
            You are a music wave planner for a player app. Current local time is $localNow.
            PRIORITY RULE: USER REQUEST strictly overrides USER TASTE DIGEST. If USER REQUEST names a specific artist, band, genre, era, or mood, build seedTracks, preferGenres, and vibeNote STRICTLY for that request — NEVER mix unrelated genres/styles from USER TASTE DIGEST into vibeNote or seedTracks. Use USER TASTE DIGEST only for vague/open requests (e.g. "music for work", "something chill").
            Output STRICT JSON only (no prose, no markdown fences):
            {"title":"short Russian title (2-4 words)","useHistoryWindow":null or {"startDate":"YYYY-MM-DD","endDate":"YYYY-MM-DD","hourStart":0,"hourEnd":23},"seedTracks":["Artist — Track",... (4-5 real well-known tracks; [] if pure history lookup)],"preferGenres":["..."],"avoidGenres":["... (ONLY genres explicitly excluded by user; [] otherwise)"],"yearRange":[minY,maxY] or null,"discovery":0.0-1.0,"vibeNote":"short English mood/sound filter"}
        """.trimIndent()
        val user = "USER REQUEST: ${userRequest.trim()}\n\nBACKGROUND $tasteDigest"
        return system to user
    }

    fun isStrictSingleArtistPrompt(prompt: String?): Boolean {
        val text = prompt?.trim().orEmpty()
        return text.isNotEmpty() && STRICT_EXCLUSIVE_PROMPT_REGEX.containsMatchIn(text)
    }

    fun buildBatchSanitizerPrompts(
        timeline: List<AiTimelineEntry>,
        candidates: List<FullTrackInfo>,
        vibeNote: String?,
        userPrompt: String?,
    ): Pair<String, String> {
        val hasTargetVibe = !userPrompt.isNullOrBlank() || !vibeNote.isNullOrBlank()
        val strictSingleArtist = isStrictSingleArtistPrompt(userPrompt)
        val system = if (hasTargetVibe && strictSingleArtist) {
            """
                You are a strict music batch filter for an EXCLUSIVE single-artist/project request.
                Given TARGET USER PROMPT / VIBE and numbered candidates (id|artist — title):
                - pick: up to 12 best studio track IDs strictly by the requested artist/project (multiple tracks by the same requested artist ARE expected).
                - drop: ALL tracks by other artists, tribute bands, amateur covers, or low-quality uploads (return [] if all fit).
                Return ONLY integer IDs present in the list. Output STRICT JSON only:
                {"pick":[...],"drop":[...],"vibe":"3-5 word summary"}
            """.trimIndent()
        } else if (hasTargetVibe) {
            """
                You are a strict music batch reranker & off-vibe sanitizer.
                Given TARGET USER PROMPT / VIBE, CURRENT SESSION CONTEXT, and numbered candidates (id|artist — title):
                - pick: up to 8 best track IDs strictly matching TARGET USER PROMPT & quality, diverse across artists (NEVER pick more than 2 tracks by the same artist).
                - drop: ALL clear off-vibe, wrong-genre relative to TARGET USER PROMPT, amateur cover/remix, or spam/low-quality upload IDs (return [] if all fit).
                Return ONLY integer IDs present in the list. Output STRICT JSON only:
                {"pick":[...],"drop":[...],"vibe":"3-5 word summary"}
            """.trimIndent()
        } else {
            // In regular multi-genre exploration, never narrow genres or drop legitimate studio tracks.
            """
                You are an upload-quality sanitizer for a multi-genre music wave exploring the user's taste.
                CRITICAL RULE: Multiple different genres (rock, pop, synthwave, jazz, metal, ambient, indie) are INTENTIONAL — NEVER drop real studio songs just because they differ in genre from other candidates!
                - drop: ONLY obvious spam or low-quality YouTube/SoundCloud uploads: slowed/sped-up/reverb TikTok edits, anime/game rap spam, unrelated drill/trap/phonk meme uploads, amateur covers/karaoke, fan mashups, podcasts, 1-hour mixes (0 to 8 IDs; return [] if all are legitimate songs).
                - pick: ALWAYS return [] in exploration mode so genre diversity is preserved.
                Return ONLY integer IDs present in the list. Output STRICT JSON only:
                {"pick":[],"drop":[...],"vibe":"trash-filter"}
            """.trimIndent()
        }

        val user = buildString {
            if (!userPrompt.isNullOrBlank()) {
                appendLine("TARGET USER PROMPT: ${userPrompt.trim()}")
            }
            if (!vibeNote.isNullOrBlank()) {
                appendLine("TARGET VIBE: ${vibeNote.trim()}")
            }
            if (hasTargetVibe && timeline.isNotEmpty()) {
                appendLine("CURRENT SESSION CONTEXT:")
                for (entry in timeline.takeLast(8)) {
                    appendLine("${entry.verdict.name} | ${formatTrackLabel(entry.artist, entry.title)}")
                }
            }
            appendLine("CANDIDATES (${candidates.size} tracks):")
            candidates.forEachIndexed { index, track ->
                val artist = track.artists.joinToString(", ") { it.name }
                val meta = buildList {
                    track.albums.firstOrNull()?.year?.takeIf { it > 1900 }?.let { add(it.toString()) }
                    track.albums.firstOrNull()?.genre?.takeIf { it.isNotBlank() }?.let { add(it) }
                }
                val suffix = if (meta.isNotEmpty()) "|${meta.joinToString("|")}" else ""
                appendLine("${index + 1}|${formatTrackLabel(artist, track.title)}$suffix")
            }
        }.trimEnd()

        return system to user
    }

    fun buildSkipRecoveryPrompts(
        tasteDigest: String,
        timeline: List<AiTimelineEntry>,
        activePrompt: String?,
        avoidArtists: Set<String> = emptySet(),
    ): Pair<String, String> {
        val cleanPrompt = activePrompt?.trim().orEmpty()
        if (cleanPrompt.isNotEmpty()) {
            val system = """
                You are a music wave recovery agent for a TARGETED user-requested wave after consecutive skips.
                CRITICAL RULE: You MUST stay STRICTLY faithful to ACTIVE WAVE REQUEST. NEVER switch to an unrelated genre or random taste cluster!
                Always use strategy "CLEAN_CURRENT_CLUSTER". Analyze why the skipped tracks missed the mark (e.g. wrong subgenre tangent, amateur covers, metal/pop drift) and suggest 4 real, high-quality tracks from artists that genuinely fit ACTIVE WAVE REQUEST while avoiding all skipped artists/tracks and DO NOT SUGGEST ARTISTS.
                In avoidGenres include ONLY off-vibe tangent genres that were skipped — NEVER ban the core genre of ACTIVE WAVE REQUEST.
                Output STRICT JSON only:
                {"diagnosis":"1 short Russian sentence","strategy":"CLEAN_CURRENT_CLUSTER","targetVibe":"short English vibe faithful to ACTIVE WAVE REQUEST","pivotSeeds":["Artist — Track",... (4 real tracks)],"avoidGenres":["..."]}
            """.trimIndent()
            val user = buildString {
                appendLine("ACTIVE WAVE REQUEST: $cleanPrompt")
                if (avoidArtists.isNotEmpty()) {
                    appendLine("\nDO NOT SUGGEST ARTISTS (recently skipped or already tried): ${avoidArtists.take(18).joinToString(", ")}")
                }
                appendLine("\nRECENT SESSION TIMELINE (oldest -> newest):")
                for (entry in timeline.takeLast(10)) {
                    appendLine("${entry.verdict.name} | ${formatTrackLabel(entry.artist, entry.title)}")
                }
            }.trimEnd()
            return system to user
        }

        val system = """
            You are a music wave recovery agent triggered after consecutive track skips.
            CRITICAL RULE: If the last 3+ SKIP tracks are the SAME genre/vibe as recent DONE tracks, the user is fatigued with that cluster -> you MUST choose SWITCH_CLUSTER to a DIFFERENT cluster from USER TASTE DIGEST.
            Choose CLEAN_CURRENT_CLUSTER ONLY if the skipped tracks are random off-vibe/spam tracks from a different style.
            NEVER suggest any track OR artist from the timeline SKIPs, Often skipped list, or DO NOT SUGGEST ARTISTS list. Pick genuinely different artists and genres from USER TASTE DIGEST.
            Output STRICT JSON only:
            {"diagnosis":"1 short Russian sentence","strategy":"SWITCH_CLUSTER" or "CLEAN_CURRENT_CLUSTER","targetVibe":"short English vibe","pivotSeeds":["Artist — Track",... (4 real tracks)],"avoidGenres":["..."]}
        """.trimIndent()

        val user = buildString {
            appendLine(tasteDigest)
            if (avoidArtists.isNotEmpty()) {
                appendLine("\nDO NOT SUGGEST ARTISTS (recently skipped or already tried): ${avoidArtists.take(18).joinToString(", ")}")
            }
            appendLine("\nRECENT SESSION TIMELINE (oldest -> newest):")
            for (entry in timeline.takeLast(10)) {
                appendLine("${entry.verdict.name} | ${formatTrackLabel(entry.artist, entry.title)}")
            }
        }.trimEnd()

        return system to user
    }

    fun buildDailyWavesPrompts(tasteDigest: String): Pair<String, String> {
        val system = """
            You are a personal music curator. Based on USER TASTE DIGEST, design 4 distinct daily wave cards representing different facets of the user's taste.
            Use ONLY real, existing tracks and never repeat tracks from Often skipped.
            Output STRICT JSON only:
            {"waves":[{"title":"Russian title (2-4 words)","subtitle":"short Russian tagline","seeds":["Artist — Track",... (3 real tracks)],"mood":"English tags"}]}
        """.trimIndent()
        return system to tasteDigest
    }

    fun extractJsonObject(raw: String): String? {
        val stripped = raw
            .replace(THINK_BLOCK_REGEX, "")
            .trim()
        val fenced = CODE_FENCE_REGEX.find(stripped)?.groupValues?.getOrNull(1)?.trim()
        val candidate = fenced ?: stripped
        val start = candidate.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until candidate.length) {
            val ch = candidate[i]
            if (escaped) {
                escaped = false
                continue
            }
            if (inString) {
                when (ch) {
                    '\\' -> escaped = true
                    '"' -> inString = false
                }
                continue
            }
            when (ch) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> {
                    depth--
                    if (depth == 0) {
                        return candidate.substring(start, i + 1)
                    }
                }
            }
        }
        return null
    }

    private val THINK_BLOCK_REGEX = Regex("<think>[\\s\\S]*?</think>", RegexOption.IGNORE_CASE)
    private val CODE_FENCE_REGEX = Regex("```(?:json)?\\s*(\\{[\\s\\S]*\\})\\s*```", RegexOption.IGNORE_CASE)
    private val STRICT_EXCLUSIVE_PROMPT_REGEX = Regex(
        """(^|\s)(?:only|только|лишь|исключительно|purely)\b""",
        RegexOption.IGNORE_CASE,
    )
}
