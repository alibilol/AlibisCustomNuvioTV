package com.nuvio.tv.data.remote.api

import com.squareup.moshi.JsonClass
import retrofit2.Response
import retrofit2.http.GET
import retrofit2.http.Path
import retrofit2.http.Query

/** TVmaze public API (https://www.tvmaze.com/api). No key required; data is CC BY-SA. */
interface TvMazeApi {

    /** Redirects to `/shows/{id}`; responds 404 when TVmaze does not know the IMDb id. */
    @GET("lookup/shows")
    suspend fun lookupShowByImdb(@Query("imdb") imdbId: String): Response<TvMazeShowDto>

    @GET("shows/{id}/episodes")
    suspend fun getEpisodes(@Path("id") showId: Int): Response<List<TvMazeEpisodeDto>>
}

@JsonClass(generateAdapter = true)
data class TvMazeShowDto(
    val id: Int
)

@JsonClass(generateAdapter = true)
data class TvMazeEpisodeDto(
    val season: Int? = null,
    val number: Int? = null,
    val airstamp: String? = null
)
