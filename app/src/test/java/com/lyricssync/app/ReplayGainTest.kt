package com.lyricssync.app

import com.lyricssync.app.media.ReplayGain
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** ReplayGain tag reading and the gain maths that comes out of it. */
class ReplayGainTest {

    private fun close(a: Double, b: Double, eps: Double = 0.001) =
        assertTrue("expected $b, got $a", Math.abs(a - b) < eps)

    // ---------------------------------------------------------------- parsing

    @Test
    fun parsesTheStandardGainSpelling() {
        close(-7.2, ReplayGain.parseGain("-7.20 dB")!!)
        close(3.0, ReplayGain.parseGain("+3.00 dB")!!)
        close(-1.5, ReplayGain.parseGain(" -1,5 dB ")!!)
        close(2.0, ReplayGain.parseGain("2.0")!!)
        close(-4.0, ReplayGain.parseGain("-4.0db")!!)
    }

    @Test
    fun corruptGainValuesAreNullNotZero() {
        // Zero means "leave this song alone". A broken tag must not be read as one.
        assertNull(ReplayGain.parseGain(null))
        assertNull(ReplayGain.parseGain(""))
        assertNull(ReplayGain.parseGain("-inf dB"))
        assertNull(ReplayGain.parseGain("nan"))
        assertNull(ReplayGain.parseGain("loud"))
        assertNull(ReplayGain.parseGain("1.0 2.0"))
    }

    @Test
    fun loudnessParsesAndRejectsPositives() {
        close(-23.4, ReplayGain.parseLoudness("-23.40 LUFS")!!)
        close(-9.0, ReplayGain.parseLoudness("-9")!!)
        assertNull(ReplayGain.parseLoudness("12 LUFS"))
    }

    @Test
    fun gainCanBeDerivedFromLoudness() {
        // ReplayGain 2.0 normalises to -18 LUFS, so a -23.4 LUFS song needs +5.4 dB.
        close(5.4, ReplayGain.gainFromLoudness(-23.4)!!)
        assertNull(ReplayGain.gainFromLoudness(null))
        assertNull(ReplayGain.gainFromLoudness(3.0))
    }

    // ------------------------------------------------------------ key spelling

    @Test
    fun keySpellingsAreNormalised() {
        assertTrue(ReplayGain.isTrackGain("REPLAYGAIN_TRACK_GAIN"))
        assertTrue(ReplayGain.isTrackGain("replaygain track gain"))
        assertTrue(ReplayGain.isTrackGain("ReplayGain-Track-Gain"))
        assertTrue(ReplayGain.isAlbumGain("REPLAYGAIN_ALBUM_GAIN"))
        assertTrue(ReplayGain.isLoudness("REPLAYGAIN_TRACK_LOUDNESS"))
        assertTrue(!ReplayGain.isAlbumGain("REPLAYGAIN_TRACK_GAIN"))
        assertTrue(!ReplayGain.isTrackGain("replaygain_track_peak"))
    }

    // ------------------------------------------------------------------ picks

    @Test
    fun trackBasisPrefersTheTrackReading() {
        val track = ReplayGain.Reading(-6.0, ReplayGain.Source.TRACK)
        val album = ReplayGain.Reading(-2.0, ReplayGain.Source.ALBUM)
        close(-6.0, ReplayGain.pick(track, album, ReplayGain.Basis.TRACK)!!)
        close(-2.0, ReplayGain.pick(track, album, ReplayGain.Basis.ALBUM)!!)
    }

    @Test
    fun theOtherBasisIsTheFallback() {
        val album = ReplayGain.Reading(-2.0, ReplayGain.Source.ALBUM)
        val track = ReplayGain.Reading(-6.0, ReplayGain.Source.TRACK)
        // Album mode on a file with no album tag still moves the song.
        close(-6.0, ReplayGain.pick(track, null, ReplayGain.Basis.ALBUM)!!)
        close(-2.0, ReplayGain.pick(null, album, ReplayGain.Basis.TRACK)!!)
        assertNull(ReplayGain.pick(null, null, ReplayGain.Basis.TRACK))
    }

    // ------------------------------------------------------------------ maths

    @Test
    fun linearConversion() {
        close(1.0, ReplayGain.linear(0.0).toDouble(), 0.0001)
        close(1.4125, ReplayGain.linear(3.0).toDouble(), 0.001)
        close(0.5012, ReplayGain.linear(-6.0).toDouble(), 0.001)
    }

    @Test
    fun gainsAreClampedSoATagCannotSilenceOrClipASong() {
        close(ReplayGain.MAX_GAIN_DB, ReplayGain.clampDb(40.0))
        close(ReplayGain.MIN_GAIN_DB, ReplayGain.clampDb(-60.0))
        close(0.0, ReplayGain.clampDb(null))
        close(0.0, ReplayGain.clampDb(Double.NaN))
        // A wild tag cannot make a song inaudible.
        assertTrue(ReplayGain.linear(ReplayGain.clampDb(-99.0)) > 0.1f)
    }

    @Test
    fun labelHasAnExplicitSign() {
        assertEquals("+1.5 dB", ReplayGain.label(1.5))
        assertEquals("-7.2 dB", ReplayGain.label(-7.2))
        assertEquals("0.0 dB", ReplayGain.label(0.0))
        assertEquals("-18.0 LUFS", ReplayGain.loudnessLabel(-18.0))
    }

    // ------------------------------------------------------------- scanning

    @Test
    fun scansAPlainTextTagBlock() {
        val window = "fLaC\u0000\u0000\u0000\u0022\u0000\u0000\u0000\u0000" +
            "TITLE=So What\u0000" +
            "REPLAYGAIN_TRACK_GAIN=-3.51 dB\u0000" +
            "REPLAYGAIN_TRACK_PEAK=0.987\u0000" +
            "REPLAYGAIN_ALBUM_GAIN=-1.02 dB\u0000"
        val tags = ReplayGain.scanText(window)
        assertEquals("-3.51 dB", tags["replaygain_track_gain"])
        assertEquals("-1.02 dB", tags["replaygain_album_gain"])
        assertEquals("0.987", tags["replaygain_track_peak"])
    }

    @Test
    fun readsGainsOutOfATagMap() {
        val (track, album) = ReplayGain.readings(
            mapOf(
                "REPLAYGAIN_TRACK_GAIN" to "-3.51 dB",
                "REPLAYGAIN_ALBUM_GAIN" to "-1.02 dB",
                "REPLAYGAIN_TRACK_PEAK" to "0.987"
            )
        )
        close(-3.51, track!!)
        close(-1.02, album!!)
    }

    @Test
    fun loudnessOnlyFilesStillGetAGain() {
        val (track, album) = ReplayGain.readings(mapOf("REPLAYGAIN_TRACK_LOUDNESS" to "-24.0 LUFS"))
        close(6.0, track!!)
        assertNull(album)
    }

    @Test
    fun anUntaggedFileAsksForNothing() {
        val (track, album) = ReplayGain.readings(mapOf("TITLE" to "So What", "ARTIST" to "Miles Davis"))
        assertNull(track)
        assertNull(album)
        assertEquals(1f, ReplayGain.linear(0.0), 0.0001f)
    }

    // ----------------------------------------------------------- the index

    @Test
    fun indexAnswersPerTrackAndPerAlbum() {
        com.lyricssync.app.media.ReplayGainIndex.clear()
        com.lyricssync.app.media.ReplayGainIndex.put("content://a", 7L, -6.0, -2.0)
        com.lyricssync.app.media.ReplayGainIndex.put("content://b", 7L, -1.0, -2.0)
        com.lyricssync.app.media.ReplayGainIndex.put("content://c", 0L, null, null)

        close(-6.0, com.lyricssync.app.media.ReplayGainIndex.gainDb("content://a", 7L, ReplayGain.Basis.TRACK))
        close(-1.0, com.lyricssync.app.media.ReplayGainIndex.gainDb("content://b", 7L, ReplayGain.Basis.TRACK))
        // Album mode: both songs of album 7 move by the same amount.
        close(-2.0, com.lyricssync.app.media.ReplayGainIndex.gainDb("content://a", 7L, ReplayGain.Basis.ALBUM))
        close(-2.0, com.lyricssync.app.media.ReplayGainIndex.gainDb("content://b", 7L, ReplayGain.Basis.ALBUM))
        // A song with no reading at all is left exactly as mastered.
        assertEquals(1f, com.lyricssync.app.media.ReplayGainIndex.linear("content://c", 0L, ReplayGain.Basis.TRACK), 0.0001f)
        assertEquals(2, com.lyricssync.app.media.ReplayGainIndex.count())
        com.lyricssync.app.media.ReplayGainIndex.clear()
    }
}
