package com.music.bitchord.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The matching rules are what keep a wrong album off the sheet, so they are
 * pinned here against rows shaped exactly like the catalogue's own answers.
 */
class NetEaseSongInfoTest {
    private fun candidate(json: String): NetEaseSongInfo.Candidate =
        NetEaseSongInfo.parseCandidate(Json.parseToJsonElement(json) as JsonObject)
            ?: error("fixture must parse into a candidate")

    @Test fun readsARowFromTheSearchAnswer() {
        val row = candidate(
            """{"id":186016,"name":"晴天","artists":[{"name":"周杰伦","id":6452},{"name":"feat.","id":0}],""" +
                """"album":{"name":"叶惠美","publishTime":1044499200000},"duration":269293,"fee":0}""",
        )
        assertEquals(186016L, row.songId)
        assertEquals(listOf("周杰伦", "feat."), row.artistNames)
        assertEquals("叶惠美", row.albumName)
        assertEquals(1044499200000L, row.publishTimeMs)
        assertEquals(269293L, row.durationMs)
    }

    @Test fun aRowWithoutANameOrIdIsNotACandidate() {
        assertNull(NetEaseSongInfo.parseCandidate(Json.parseToJsonElement("""{"id":1}""") as JsonObject))
        assertNull(NetEaseSongInfo.parseCandidate(Json.parseToJsonElement("""{"name":"晴天"}""") as JsonObject))
    }

    @Test fun picksTheCatalogueRowThatNamesTheSameSongAndArtist() {
        // Three real rows the search for "晴天 周杰伦" can return: a cover that
        // keeps the title and credits itself, an unrelated "Jay", the catalogue.
        val rows = listOf(
            candidate("""{"id":2668397359,"name":"晴天 (原唱 周杰伦)","artists":[{"name":"RyaVocal"}],"album":{"name":"晴天","publishTime":1738684800000},"duration":270738}"""),
            candidate("""{"id":3440441479,"name":"晴天","artists":[{"name":"Jay"}],"album":{"name":"晴天","publishTime":1790179200000},"duration":112373}"""),
            candidate("""{"id":186016,"name":"晴天","artists":[{"name":"周杰伦"}],"album":{"name":"叶惠美","publishTime":1044499200000},"duration":269293}"""),
        )
        val best = NetEaseSongInfo.pickBest(rows, "晴天", "周杰伦", 269)
        assertEquals(186016L, best?.songId)
        assertEquals("叶惠美", best?.albumName)
        assertEquals("2003-02-06", best?.publishTimeMs?.let(NetEaseSongInfo::releaseDateOf))
    }

    @Test fun durationBreaksTiesWhenSeveralRowsClearTheGates() {
        val rows = listOf(
            candidate("""{"id":1,"name":"晴天","artists":[{"name":"周杰伦"}],"duration":240000}"""),
            candidate("""{"id":2,"name":"晴天","artists":[{"name":"周杰伦"}],"duration":269500}"""),
        )
        assertEquals(2L, NetEaseSongInfo.pickBest(rows, "晴天", "周杰伦", 269)?.songId)
    }

    @Test fun prefersTheExactSpellingOverACloserDuration() {
        val rows = listOf(
            candidate("""{"id":1,"name":"晴天","artists":[{"name":"周杰伦"}],"duration":999000}"""),
            candidate("""{"id":2,"name":"晴天 (Live)","artists":[{"name":"周杰伦"}],"duration":269000}"""),
        )
        assertEquals(1L, NetEaseSongInfo.pickBest(rows, "晴天", "周杰伦", 269)?.songId)
    }

    @Test fun aBylineNobodySharesRejectsTheRow() {
        val row = candidate("""{"id":1,"name":"晴天","artists":[{"name":"舟子"}],"duration":269000}""")
        assertNull(NetEaseSongInfo.pickBest(listOf(row), "晴天", "周杰伦", 269))
    }

    @Test fun anUnnamedBylineLetsTitleAndDurationDecide() {
        val row = candidate("""{"id":1,"name":"晴天","artists":[{"name":"翻唱歌手"}],"duration":269000}""")
        assertEquals(1L, NetEaseSongInfo.pickBest(listOf(row), "晴天", "", 269)?.songId)
    }

    @Test fun anEmptyTitleMatchesNothing() {
        val row = candidate("""{"id":1,"name":"晴天","artists":[{"name":"周杰伦"}],"duration":269000}""")
        assertNull(NetEaseSongInfo.pickBest(listOf(row), "  ", "周杰伦", 269))
    }

    @Test fun titleMatchingToleratesQualifiersButNotAccidents() {
        assertEquals("晴天", NetEaseSongInfo.coreTitle("晴天 (Live)"))
        assertEquals("晴天", NetEaseSongInfo.coreTitle("晴天（Live）"))
        assertEquals("shadowofthesun", NetEaseSongInfo.coreTitle("Shadow of the Sun [Explicit]"))
        assertTrue(NetEaseSongInfo.titlesMatch("晴天", NetEaseSongInfo.coreTitle("晴天 (Live)")))
        // Two characters inside a longer title is an accident, not the song.
        assertFalse(NetEaseSongInfo.titlesMatch("晴天", NetEaseSongInfo.coreTitle("晴天恋曲2003混音精选")))
        // A real part of a longer name is still the song.
        assertTrue(NetEaseSongInfo.titlesMatch("晴天", "晴天了"))
    }

    @Test fun artistNamesMatchAcrossSpellingsButNotByAccident() {
        assertTrue(NetEaseSongInfo.artistMatches(listOf("周杰伦"), "周杰伦"))
        assertTrue(NetEaseSongInfo.artistMatches(listOf("周杰伦 Jay Chou"), "周杰伦, 费玉清"))
        // Normalising is lowercase-and-punctuation only: 繁体 and 简体 are different characters here.
        assertFalse(NetEaseSongInfo.artistMatches(listOf("周杰倫"), "周杰伦"))
        assertFalse(NetEaseSongInfo.artistMatches(listOf("Jay"), "周杰伦"))
        assertFalse(NetEaseSongInfo.artistMatches(listOf("周杰伦"), "周"))
        // One shared character is not a shared artist.
        assertFalse(NetEaseSongInfo.artistMatches(listOf("周"), "周杰伦"))
        // An empty byline never gates.
        assertTrue(NetEaseSongInfo.artistMatches(listOf("任何人"), ""))
    }

    @Test fun durationsParseFromTheRowTextAndNothingElse() {
        assertEquals(270L, NetEaseSongInfo.parseDurationSec("4:30"))
        assertEquals(3723L, NetEaseSongInfo.parseDurationSec("1:02:03"))
        assertNull(NetEaseSongInfo.parseDurationSec("--"))
        assertNull(NetEaseSongInfo.parseDurationSec("0:00"))
    }

    @Test fun publishTimesShapeIntoBeijingDates() {
        assertEquals("2025-02-05", NetEaseSongInfo.releaseDateOf(1738684800000))
        assertEquals("2003-02-06", NetEaseSongInfo.releaseDateOf(1044499200000))
        assertNull(NetEaseSongInfo.releaseDateOf(0))
        assertNull(NetEaseSongInfo.releaseDateOf(-1))
    }

    @Test fun commentTotalsTakeYouTubeShortForm() {
        assertEquals("1.9M", NetEaseSongInfo.formatComments(1969780))
        assertEquals("42", NetEaseSongInfo.formatComments(42))
    }
}
