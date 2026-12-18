package com.hftv.tv.data

import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Search by name. Emby compares letters exactly, so "ابطال" misses "أبطال" and "الحاره" misses "الحارة".
 * Here every usual way to write the term is asked for, and the answers are put together.
 */
object Search {

    private val alefs = listOf('ا', 'أ', 'إ')
    /** Letters people swap at the end of a word. */
    private val loose = setOf('ة', 'ه', 'ى', 'ي')

    /** One spelling for letters that are often swapped, to compare words. */
    fun plain(s: String): String = buildString {
        for (c in s.lowercase()) when (c) {
            'أ', 'إ', 'آ', 'ٱ' -> append('ا')
            'ة' -> append('ه')
            'ى' -> append('ي')
            'ؤ' -> append('و')
            'ئ' -> append('ي')
            'ـ', in '\u064B'..'\u0652' -> Unit
            else -> append(c)
        }
    }

    /** The term as typed first, then its other spellings. */
    fun spellings(term: String): List<String> {
        var out = listOf("")
        for (w in term.trim().split(Regex("\\s+"))) {
            // Emby matches the beginning of a word, so a doubtful last letter can simply be left out.
            val stem = if (w.length >= 4 && w.last() in loose) w.dropLast(1) else w
            val at = if (stem.length > 3 && stem.startsWith("ال")) 2 else 0
            val c = stem.getOrNull(at)
            val ways = if (c == 'آ' || c in alefs) {
                listOf(stem) + alefs.filter { it != c }.map { stem.replaceRange(at, at + 1, it.toString()) }
            } else listOf(stem)
            out = out.flatMap { head -> ways.map { if (head.isEmpty()) it else "$head $it" } }
        }
        return (listOf(term.trim()) + out).distinct().take(10)
    }

    suspend fun run(emby: EmbyClient, term: String): List<BaseItem> = coroutineScope {
        val asked = spellings(term)
        val answers = asked.map { s -> async { runCatching { emby.search(s) } } }.awaitAll()
        // Nothing got through: an error, not "no results".
        if (answers.all { it.isFailure }) throw answers.first().exceptionOrNull()!!
        val words = plain(term).split(Regex("\\s+")).filter { it.isNotEmpty() }
        val typed = answers.first().getOrDefault(emptyList())
        // A shortened word can bring in strangers: keep the ones that really hold what was typed.
        val others = answers.drop(1).flatMap { it.getOrDefault(emptyList()) }
            .filter { i -> plain("${i.Name} ${i.OriginalTitle.orEmpty()}").let { t -> words.all { it in t } } }
        Library.dedupe(typed + others)
    }
}
