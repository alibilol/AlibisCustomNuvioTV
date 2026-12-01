package com.nuvio.tv.data.repository

import com.nuvio.tv.data.remote.api.TvMazeEpisodeDto
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import com.nuvio.tv.domain.model.PosterShape
import com.nuvio.tv.domain.model.Video
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class TvMazeReleaseDateMergeTest {

    private fun episode(
        season: Int?,
        episode: Int?,
        released: String?,
        imdbSeason: Int? = null,
        imdbEpisode: Int? = null
    ) = Video(
        id = "tt11041332:$season:$episode",
        title = "S${season}E$episode",
        released = released,
        thumbnail = null,
        season = season,
        episode = episode,
        overview = null,
        imdbSeason = imdbSeason,
        imdbEpisode = imdbEpisode
    )

    private fun series(vararg videos: Video) = Meta(
        id = "tt11041332",
        type = ContentType.SERIES,
        name = "Series",
        poster = null,
        posterShape = PosterShape.POSTER,
        background = null,
        logo = null,
        description = null,
        releaseInfo = null,
        imdbRating = null,
        genres = emptyList(),
        runtime = null,
        director = emptyList(),
        cast = emptyList(),
        videos = videos.toList(),
        country = null,
        awards = null,
        language = null,
        links = emptyList()
    )

    @Test
    fun streamingDateReplacesBroadcastDate() {
        // Broadcast listing is two days behind the streaming release.
        val meta = series(
            episode(4, 1, "2026-11-23T05:00:00.000Z"),
            episode(4, 2, "2026-11-30T05:00:00.000Z")
        )
        val airstamps = mapOf(
            EpisodeKey(4, 1) to "2026-11-20T12:00:00+00:00",
            EpisodeKey(4, 2) to "2026-11-27T12:00:00+00:00"
        )

        val merged = mergeTvMazeReleaseDates(meta, airstamps)

        assertEquals(
            listOf("2026-11-20T12:00:00+00:00", "2026-11-27T12:00:00+00:00"),
            merged.videos.map { it.released }
        )
    }

    @Test
    fun missingAddonDateIsFilledIn() {
        val meta = series(episode(1, 1, null))

        val merged = mergeTvMazeReleaseDates(meta, mapOf(EpisodeKey(1, 1) to "2026-01-02T01:00:00+00:00"))

        assertEquals("2026-01-02T01:00:00+00:00", merged.videos.single().released)
    }

    @Test
    fun distantDateIsTreatedAsADifferentEpisode() {
        val meta = series(episode(1, 3, "2026-01-01"))

        val merged = mergeTvMazeReleaseDates(meta, mapOf(EpisodeKey(1, 3) to "2026-02-15T12:00:00+00:00"))

        assertEquals("2026-01-01", merged.videos.single().released)
    }

    @Test
    fun specialsAndUnnumberedVideosAreLeftAlone() {
        val meta = series(
            episode(0, 1, "2026-01-01"),
            episode(null, null, "2026-01-01")
        )
        val airstamps = mapOf(EpisodeKey(0, 1) to "2026-01-03T12:00:00+00:00")

        assertSame(meta, mergeTvMazeReleaseDates(meta, airstamps))
    }

    @Test
    fun imdbNumberingIsPreferredWhenTheAddonUsesItsOwn() {
        val meta = series(episode(1, 1001, "2026-03-01", imdbSeason = 2, imdbEpisode = 4))

        val merged = mergeTvMazeReleaseDates(meta, mapOf(EpisodeKey(2, 4) to "2026-02-27T12:00:00+00:00"))

        assertEquals("2026-02-27T12:00:00+00:00", merged.videos.single().released)
    }

    @Test
    fun unchangedMetaIsReturnedAsIs() {
        val meta = series(episode(1, 1, "2026-01-01"))

        assertSame(meta, mergeTvMazeReleaseDates(meta, emptyMap()))
        assertSame(meta, mergeTvMazeReleaseDates(meta, mapOf(EpisodeKey(1, 2) to "2026-01-08T12:00:00+00:00")))
    }

    @Test
    fun episodeListParsingSkipsEntriesWithoutAirstamps() {
        val parsed = listOf(
            TvMazeEpisodeDto(season = 1, number = 1, airstamp = "2026-01-01T12:00:00+00:00"),
            TvMazeEpisodeDto(season = 1, number = 2, airstamp = null),
            TvMazeEpisodeDto(season = 1, number = null, airstamp = "2026-01-15T12:00:00+00:00"),
            TvMazeEpisodeDto(season = 1, number = 3, airstamp = " ")
        ).toAirstampMap()

        assertEquals(mapOf(EpisodeKey(1, 1) to "2026-01-01T12:00:00+00:00"), parsed)
    }
}
