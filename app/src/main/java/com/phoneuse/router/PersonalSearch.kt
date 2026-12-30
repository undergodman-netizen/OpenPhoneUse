package com.phoneuse.router

/** Sources queried by [PersonalSearch]. */
enum class PersonalSource { MEMORY, FILE, NOTIFICATION, CONTACT }

/** A single ranked result from [PersonalSearch]. */
data class PersonalHit(
    val source: PersonalSource,
    val title: String,
    val snippet: String,
    val score: Int,
)

/** Outcome of a unified personal search across local memories, files, notifications, and contacts. */
data class PersonalSearchResult(
    val query: String,
    val hits: List<PersonalHit>,
    val clarifyingQuestion: String? = null,
) {
    val isEmpty: Boolean get() = hits.isEmpty()
}

/** Pluggable search adapter so JVM unit tests run with fakes and Android wires live stores. */
interface PersonalSearchSource {
    val source: PersonalSource
    suspend fun search(query: String, limit: Int): List<PersonalHit>
}

/**
 * Tier 0 unified `SearchPersonal`: searches local Memories, indexed documents/files, cached notifications,
 * and contacts in a single call, returning ranked results or a concise clarifying question if nothing matches.
 */
class PersonalSearch(private val sources: List<PersonalSearchSource>) {
    suspend fun query(rawQuery: String, limitPerSource: Int = 5): PersonalSearchResult {
        val clean = rawQuery.trim()
        if (clean.isEmpty()) {
            return PersonalSearchResult(
                query = "",
                hits = emptyList(),
                clarifyingQuestion = "What would you like me to search for in your memories, files, notifications, or contacts?",
            )
        }
        val hits = sources.flatMap { src ->
            runCatching { src.search(clean, limitPerSource) }.getOrDefault(emptyList())
        }.sortedByDescending { it.score }

        val question = if (hits.isEmpty()) {
            "I couldn't find anything for \"$clean\" in your memories, files, notifications, or contacts. Could you share a keyword, sender, or file name?"
        } else {
            null
        }
        return PersonalSearchResult(query = clean, hits = hits, clarifyingQuestion = question)
    }

    companion object {
        /** Simple case-insensitive token overlap scorer (0..100). */
        fun tokenScore(query: String, text: String): Int {
            val qTokens = query.lowercase().split(Regex("""\W+""")).filter { it.length >= 2 }
            if (qTokens.isEmpty()) return 0
            val hay = text.lowercase()
            if (hay.contains(query.lowercase())) return 100
            val matched = qTokens.count { hay.contains(it) }
            return if (matched == 0) 0 else (matched * 80) / qTokens.size
        }
    }
}
