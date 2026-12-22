package pl.lambada.songsync.activities.quicksearch.viewmodel

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import pl.lambada.songsync.R
import pl.lambada.songsync.data.UserSettingsController
import pl.lambada.songsync.data.remote.lyrics_providers.LyricsProviderService
import pl.lambada.songsync.data.remote.lyrics_providers.SmartLyricsMatcher
import pl.lambada.songsync.domain.model.SongInfo
import pl.lambada.songsync.nowplaying.LyricsLookup
import pl.lambada.songsync.util.ResourceState
import pl.lambada.songsync.util.ScreenState
import pl.lambada.songsync.util.ext.isOnline
import pl.lambada.songsync.util.networking.runSuspendCatching
import pl.lambada.songsync.util.parseLyrics

class QuickLyricsSearchViewModel(
    val userSettingsController: UserSettingsController,
    private val lyricsProviderService: LyricsProviderService
) : ViewModel() {
    private val mutableState = MutableStateFlow(QuickSearchViewState())
    val state = mutableState.asStateFlow()

    data class QuickSearchViewState(
        val song: Pair<String, String>? = null, // Pair of song title and artist's name
        val screenState: ScreenState<SongInfo> = ScreenState.Loading,
        val lyricsState: ResourceState<String> = ResourceState.Loading(),
        val parsedLyrics: List<Pair<String, String>> = emptyList()
    )

    private var search: Job? = null

    /** Looks the shared song up at every provider, judged the same way as a song from the library. */
    private fun fetchSongData(song: Pair<String, String>, context: Context) {
        search?.cancel()
        updateScreenState(ScreenState.Loading)
        updateLyricsState(ResourceState.Loading())
        mutableState.update { it.copy(parsedLyrics = emptyList()) }
        val (title, artist) = song

        search = viewModelScope.launch(Dispatchers.IO) {
            launch {
                val cover = runSuspendCatching { lyricsProviderService.getCoverCandidates(title, artist, max = 1) }
                    .getOrNull()?.firstOrNull()
                updateScreenState(ScreenState.Success(SongInfo(title, artist, albumCoverLink = cover)))
            }

            val found = runSuspendCatching {
                val (local, candidates) = LyricsLookup.librarySong(title, artist, filePath = null, durationMs = null)
                val order = listOf(userSettingsController.selectedProvider) + userSettingsController.enabledProviderOrder
                LyricsLookup(SmartLyricsMatcher(providerService = lyricsProviderService), userSettingsController.lyricsFormat)
                    .best(local, candidates, order)
            }.getOrNull()

            if (found == null || !found.synced) {
                val message = if (context.isOnline()) R.string.no_synced_lyrics_found else R.string.no_internet_message
                updateLyricsState(ResourceState.Error(context.getString(message)))
            } else {
                mutableState.update { it.copy(parsedLyrics = parseLyrics(found.text)) }
                updateLyricsState(ResourceState.Success(found.text))
            }
        }
    }

    private fun updateScreenState(screenState: ScreenState<SongInfo>) {
        if (screenState != mutableState.value.screenState) {
            mutableState.update {
                it.copy(screenState = screenState)
            }
        }
    }

    private fun updateLyricsState(lyricsState: ResourceState<String>) {
        if (lyricsState != mutableState.value.lyricsState) {
            mutableState.update {
                it.copy(lyricsState = lyricsState)
            }
        }
    }

    fun onEvent(event: Event) {
        when (event) {
            is Event.Fetch -> {
                mutableState.update {
                    it.copy(song = event.song)
                }
                fetchSongData(event.song, event.context)
            }
        }
    }

    interface Event {
        data class Fetch(val song: Pair<String, String>, val context: Context) : Event
    }
}