package com.nuvio.tv.data.repository

import com.nuvio.tv.domain.model.Meta
import io.mockk.coEvery
import io.mockk.mockk

/** A [TvMazeReleaseDateService] that leaves every meta unchanged, for tests not about release dates. */
internal fun passthroughTvMazeReleaseDates(): TvMazeReleaseDateService {
    val service = mockk<TvMazeReleaseDateService>()
    coEvery { service.apply(any()) } answers { firstArg<Meta>() }
    return service
}
