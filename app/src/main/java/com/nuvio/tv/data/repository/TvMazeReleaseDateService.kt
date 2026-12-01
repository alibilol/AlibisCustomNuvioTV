package com.nuvio.tv.data.repository

import android.util.Log
import com.nuvio.tv.core.util.parseEpisodeReleaseInstant
import com.nuvio.tv.data.local.LayoutPreferenceDataStore
import com.nuvio.tv.data.remote.api.TvMazeApi
import com.nuvio.tv.data.remote.api.TvMazeEpisodeDto
import com.nuvio.tv.domain.model.ContentType
import com.nuvio.tv.domain.model.Meta
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Duration
import java.util.concurrent.ConcurrentHashMap
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Corrects episode release dates using TVmaze.
 *
 * Metadata addons such as Cinemeta take episode dates from TMDB/TVDB, which list the linear
 * broadcast schedule and often keep the weekly placeholder dates entered before a season airs.
 * Shows that stream ahead of their broadcast (e.g. a Friday streaming drop for a Sunday
 * broadcast) end up displayed days late. TVmaze tracks the streaming schedule for web channels
 * and exposes exact timestamps, so its `airstamp` is preferred when it plausibly describes the
 * same episode.
 */
@Singleton
class TvMazeReleaseDateService @Inject constructor(
    private val api: TvMazeApi,
    private val layoutPreferenceDataStore: LayoutPreferenceDataStore
) {
    companion object {
        private const val TAG = "TvMazeReleaseDates"
        private const val LOOKUP_TIMEOUT_MS = 5_000L
    }

    /** Lookups are cached per IMDb id for the process; failed or unknown shows cache as empty. */
    private val cache = ConcurrentHashMap<String, Map<EpisodeKey, String>>()

    suspend fun apply(meta: Meta): Meta {
        if (meta.type != ContentType.SERIES && meta.type != ContentType.TV) return meta
        if (meta.videos.isEmpty()) return meta
        if (!layoutPreferenceDataStore.streamingReleaseDatesEnabled.first()) return meta
        val imdbId = resolveImdbId(meta) ?: return meta
        val airstamps = withTimeoutOrNull(LOOKUP_TIMEOUT_MS) { fetchAirstamps(imdbId) } ?: return meta
        return mergeTvMazeReleaseDates(meta, airstamps)
    }

    private suspend fun fetchAirstamps(imdbId: String): Map<EpisodeKey, String> {
        cache[imdbId]?.let { return it }

        val airstamps = try {
            // The lookup endpoint redirects to /shows/{id} and drops any extra query parameters,
            // so the episode list needs a second request.
            val show = api.lookupShowByImdb(imdbId).body()
            show?.let { api.getEpisodes(it.id).body() }?.toAirstampMap().orEmpty()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.d(TAG, "No TVmaze schedule for $imdbId: ${e.message}")
            emptyMap()
        }

        cache[imdbId] = airstamps
        return airstamps
    }

    private fun resolveImdbId(meta: Meta): String? =
        sequenceOf(meta.imdbId, meta.id)
            .mapNotNull { candidate -> candidate?.trim()?.substringBefore(':') }
            .firstOrNull { IMDB_ID_REGEX.matches(it) }
}

private val IMDB_ID_REGEX = Regex("""^tt\d+$""")

internal data class EpisodeKey(val season: Int, val episode: Int)

/**
 * TVmaze and the addon may number a season differently (split or combined episodes, specials
 * counted as regular episodes). A matching pair should air within days of each other; anything
 * further apart is more likely a different episode, so the addon's date is kept.
 */
internal val MAX_RELEASE_DATE_CORRECTION: Duration = Duration.ofDays(10)

internal fun mergeTvMazeReleaseDates(meta: Meta, airstamps: Map<EpisodeKey, String>): Meta {
    if (airstamps.isEmpty()) return meta

    var changed = false
    val videos = meta.videos.map { video ->
        // Prefer the IMDb numbering when the addon uses its own (e.g. absolute anime numbering).
        val season = video.imdbSeason ?: video.season
        val episode = video.imdbEpisode ?: video.episode
        if (season == null || episode == null || season < 1) return@map video

        val airstamp = airstamps[EpisodeKey(season, episode)] ?: return@map video
        val tvMazeInstant = parseEpisodeReleaseInstant(airstamp) ?: return@map video
        val addonInstant = parseEpisodeReleaseInstant(video.released)

        val plausible = addonInstant == null ||
            Duration.between(addonInstant, tvMazeInstant).abs() <= MAX_RELEASE_DATE_CORRECTION
        if (!plausible || video.released == airstamp) return@map video

        changed = true
        video.copy(released = airstamp)
    }
    return if (changed) meta.copy(videos = videos) else meta
}

internal fun List<TvMazeEpisodeDto>.toAirstampMap(): Map<EpisodeKey, String> =
    mapNotNull { episode ->
        val season = episode.season ?: return@mapNotNull null
        val number = episode.number ?: return@mapNotNull null
        val airstamp = episode.airstamp?.trim()?.takeIf(String::isNotEmpty) ?: return@mapNotNull null
        EpisodeKey(season, number) to airstamp
    }.toMap()
