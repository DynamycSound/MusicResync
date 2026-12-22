package pl.lambada.songsync.data

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import pl.lambada.songsync.data.remote.lyrics_providers.LyricsFormat
import pl.lambada.songsync.domain.model.LyricsSaveMode
import pl.lambada.songsync.domain.model.SortOrders
import pl.lambada.songsync.domain.model.SortValues
import pl.lambada.songsync.util.Providers
import pl.lambada.songsync.util.defaultProviderFallbackOrder
import pl.lambada.songsync.util.folders.FolderFilter
import pl.lambada.songsync.util.folders.FolderFilterMode
import pl.lambada.songsync.util.set

/**
 * Parses the comma-joined blacklist string back into folder paths. Crucially filters blank entries: a stored
 * empty string would otherwise become `[""]` (size 1), making `blacklistedFolders.isNotEmpty()` spuriously true
 * even when nothing is blacklisted. Pure + internal so it's unit-testable without a DataStore.
 */
internal fun parseBlacklistedFolders(raw: String): List<String> =
    raw.split(",").filter { it.isNotBlank() }

/**
 * Parses the persisted provider fallback order (comma-joined enum names) back into a full provider list.
 * Robust against renames/removals (unknown names are dropped) and additions: a provider missing from the stored
 * value (one added in an update, which the user never got to place) goes in right after the provider it follows
 * in the default order, or first if it leads the default order, and the user's own providers keep their order.
 * Pure + internal so it's unit-testable without a DataStore.
 */
internal fun parseProviderOrder(raw: String): List<Providers> {
    val stored = raw.split(",").mapNotNull { name ->
        Providers.entries.find { it.name == name.trim() }
    }.distinct()
    if (stored.isEmpty()) return defaultProviderFallbackOrder
    val order = stored.toMutableList()
    defaultProviderFallbackOrder.forEachIndexed { index, provider ->
        if (provider in order) return@forEachIndexed
        // Every earlier default provider is in the list by now, so the predecessor is always found.
        val after = if (index == 0) -1 else order.indexOf(defaultProviderFallbackOrder[index - 1])
        order.add(after + 1, provider)
    }
    return order
}

/** Parses the persisted disabled-provider set (comma-joined enum names), dropping unknown names. */
internal fun parseDisabledProviders(raw: String): Set<Providers> =
    raw.split(",").mapNotNull { name -> Providers.entries.find { it.name == name.trim() } }.toSet()

class UserSettingsController(private val dataStore: DataStore<Preferences>) {
    // Read the ENTIRE preferences snapshot once at construction (a single blocking read) instead of one
    // runBlocking { data.first() } per field. UserSettingsController is built on the main thread in
    // MainActivity.onCreate, so the old ~17 separate blocking reads stacked up into a noticeable startup stall.
    // This isolates the startup blocking to this single point. (A fully async settings load would ripple through
    // every screen that reads these as plain state, so it's intentionally out of scope for this change.)
    private val prefs: Preferences = runBlocking(Dispatchers.IO) { dataStore.data.first() }

    var passedInit by mutableStateOf(prefs[passedInitKey] ?: false)
        private set

    var selectedProvider by mutableStateOf(
        // Default to LRCLib (no keys, reliable, returns synced+plain+duration). Null-safe: a value
        // stored for a since-removed provider (e.g. Musixmatch) falls back to LRCLib instead of crashing.
        Providers.entries
            .find { it.displayName == (prefs[selectedProviderKey] ?: Providers.LRCLIB.displayName) }
            ?: Providers.LRCLIB
    )
        private set

    // Hidden folders (exact match). Stored as a string set since #21 so folder names containing commas survive a
    // restart; until the first write after updating, the legacy comma-joined "blacklist" value is read as-is.
    var blacklistedFolders by mutableStateOf(
        prefs[blacklistedFoldersSetKey]?.toList()
            ?: parseBlacklistedFolders(prefs[legacyBlacklistedFoldersKey] ?: "")
    )
        private set

    // Folder whitelist (issue #21). Defaults keep the pre-#21 behavior: show everything except hidden folders.
    var folderFilterMode by mutableStateOf(FolderFilterMode.fromKey(prefs[folderFilterModeKey]))
        private set

    var folderWhitelistIncluded by mutableStateOf(prefs[folderWhitelistIncludedKey] ?: emptySet())
        private set

    var folderWhitelistExcluded by mutableStateOf(prefs[folderWhitelistExcludedKey] ?: emptySet())
        private set

    /** The effective folder filter (hidden folders + whitelist rules), rebuilt only when one of its parts changes. */
    val folderFilter: FolderFilter by derivedStateOf {
        FolderFilter.create(folderFilterMode, blacklistedFolders, folderWhitelistIncluded, folderWhitelistExcluded)
    }

    // Provider fallback chain (issue #6): the full, user-arrangeable order providers are tried in, plus the set
    // the user switched off. The effective chain is [enabledProviderOrder].
    var providerOrder by mutableStateOf(parseProviderOrder(prefs[providerOrderKey] ?: ""))
        private set

    var disabledProviders by mutableStateOf(parseDisabledProviders(prefs[disabledProvidersKey] ?: ""))
        private set

    /** The providers actually tried, in the user's order. Never empty: falls back to LRCLib if all are off. */
    val enabledProviderOrder: List<Providers>
        get() = providerOrder.filterNot { it in disabledProviders }.ifEmpty { listOf(Providers.LRCLIB) }

    var hideLyrics by mutableStateOf(prefs[hideLyricsKey] ?: false)
        private set

    // Songs the user hid from the home list (issue #18), by file path. A string SET, not a comma-joined string,
    // so paths containing commas round-trip safely.
    var hiddenSongs by mutableStateOf(prefs[hiddenSongsKey] ?: emptySet())
        private set

    var includeTranslation by mutableStateOf(prefs[includeTranslationKey] ?: false)
        private set

    var includeRomanization by mutableStateOf(prefs[includeRomanizationKey] ?: false)
        private set

    var multiPersonWordByWord by mutableStateOf(prefs[multiPersonWordByWordKey] ?: false)
        private set

    /** The extras to ask providers for, whichever search is running. */
    val lyricsFormat: LyricsFormat
        get() = LyricsFormat(includeTranslation, includeRomanization, multiPersonWordByWord)

    var pureBlack by mutableStateOf(prefs[pureBlackKey] ?: true)
        private set

    var disableMarquee by mutableStateOf(prefs[disableMarqueeKey] ?: false)
        private set

    var sdCardPath by mutableStateOf(prefs[sdCardPathKey])
        private set

    var showPath by mutableStateOf(prefs[showPathKey] ?: false)
        private set

    var directlyModifyTimestamps by mutableStateOf(prefs[directlyModifyTimestampsKey] ?: false)
        private set

    var sortOrder by mutableStateOf(
        SortOrders.entries
            .find { it.queryName == (prefs[sortOrderKey] ?: SortOrders.ASCENDING.queryName) }!!
    )
        private set

    // Batch-download dialog toggles, remembered across runs (and app restarts) so users don't have to re-enable
    // "Embed lyrics" / "Add unsynced fallback" etc. before every batch.
    var batchSaveLrc by mutableStateOf(prefs[batchSaveLrcKey] ?: true)
        private set

    var batchEmbedLyrics by mutableStateOf(prefs[batchEmbedLyricsKey] ?: false)
        private set

    var batchAddUnsyncedFallback by mutableStateOf(prefs[batchAddUnsyncedFallbackKey] ?: false)
        private set

    var batchCorrectMetadata by mutableStateOf(prefs[batchCorrectMetadataKey] ?: false)
        private set

    var batchSkipExisting by mutableStateOf(prefs[batchSkipExistingKey] ?: true)
        private set

    // Default ON: songs a previous run already searched and found no lyrics for are left out so a rerun doesn't
    // keep asking the providers for songs that have nothing. Songs that errored out (network/IO) are still
    // retried. Turn off to re-check the empty ones too.
    var batchSkipNoLyrics by mutableStateOf(prefs[batchSkipNoLyricsKey] ?: true)
        private set

    var batchAutoTryProviders by mutableStateOf(prefs[batchAutoTryProvidersKey] ?: true)
    var batchFastMode by mutableStateOf(prefs[batchFastModeKey] ?: true)
        private set

    // Fast mode for the single-song search: every enabled provider still races, just with tighter per-provider
    // budgets and fewer retries (MatchConfig.fast). On by default, matching batchFastMode; a choice the user
    // stored explicitly (on or off) is kept.
    var singleFastMode by mutableStateOf(prefs[singleFastModeKey] ?: true)
        private set

    var sortBy by mutableStateOf(
        SortValues.entries
            .find { it.name == (prefs[sortByKey] ?: SortValues.TITLE.name) }!!
    )
        private set

    // Issue #23: where saved lyrics go (a .lrc file, inside the song, or both). Defaults to .lrc, as before.
    var lyricsSaveMode by mutableStateOf(LyricsSaveMode.fromKey(prefs[lyricsSaveModeKey]))
        private set

    // The newest release the "update available" popup was shown for, and how many times. The popup appears on the
    // first launches after a release comes out; after that only the top-bar button stays.
    var updatePopupTag by mutableStateOf(prefs[updatePopupTagKey])
        private set

    var updatePopupCount by mutableIntStateOf(prefs[updatePopupCountKey] ?: 0)
        private set

    fun updatePassedInit(to: Boolean) {
        dataStore.set(passedInitKey, to)
        passedInit = to
    }

    fun updateSelectedProviders(to: Providers) {
        dataStore.set(selectedProviderKey, to.displayName)
        selectedProvider = to
    }

    /** Replaces the hidden-folder list. Adding a folder here hides it in every folder-filter mode. */
    fun updateBlacklistedFolders(to: List<String>) {
        dataStore.set(blacklistedFoldersSetKey, to.toSet())
        blacklistedFolders = to
    }

    /** Persists a whole folder filter (mode, hidden folders, whitelist rules) in a single DataStore write. */
    fun updateFolderFilter(to: FolderFilter) {
        runBlocking(Dispatchers.IO) {
            dataStore.edit {
                it[folderFilterModeKey] = to.mode.key
                it[blacklistedFoldersSetKey] = to.hidden
                it[folderWhitelistIncludedKey] = to.included
                it[folderWhitelistExcludedKey] = to.excluded
            }
        }
        folderFilterMode = to.mode
        blacklistedFolders = to.hidden.toList()
        folderWhitelistIncluded = to.included
        folderWhitelistExcluded = to.excluded
    }

    fun updateProviderOrder(to: List<Providers>) {
        dataStore.set(providerOrderKey, to.joinToString(",") { it.name })
        providerOrder = to
    }

    fun updateProviderEnabled(provider: Providers, enabled: Boolean) {
        val to = if (enabled) disabledProviders - provider else disabledProviders + provider
        dataStore.set(disabledProvidersKey, to.joinToString(",") { it.name })
        disabledProviders = to
    }

    fun updateHideLyrics(to: Boolean) {
        dataStore.set(hideLyricsKey, to)
        hideLyrics = to
    }

    fun updateHiddenSongs(to: Set<String>) {
        dataStore.set(hiddenSongsKey, to)
        hiddenSongs = to
    }

    fun updateIncludeTranslation(to: Boolean) {
        dataStore.set(includeTranslationKey, to)
        includeTranslation = to
    }

    fun updateIncludeRomanization(to: Boolean) {
        dataStore.set(includeRomanizationKey, to)
        includeRomanization = to
    }

    fun updateMultiPersonWordByWord(to: Boolean) {
        dataStore.set(multiPersonWordByWordKey, to)
        multiPersonWordByWord = to
    }

    fun updateDisableMarquee(to: Boolean) {
        dataStore.set(disableMarqueeKey, to)
        disableMarquee = to
    }

    fun updatePureBlack(to: Boolean) {
        dataStore.set(pureBlackKey, to)
        pureBlack = to
    }

    fun updateSdCardPath(to: String) {
        dataStore.set(sdCardPathKey, to)
        sdCardPath = to
    }

    fun updateShowPath(to: Boolean) {
        dataStore.set(showPathKey, to)
        showPath = to
    }

    fun updateDirectlyModifyTimestamps(to: Boolean) {
        dataStore.set(directlyModifyTimestampsKey, to)
        directlyModifyTimestamps = to
    }

    fun updateBatchSaveLrc(to: Boolean) {
        dataStore.set(batchSaveLrcKey, to)
        batchSaveLrc = to
    }

    fun updateBatchEmbedLyrics(to: Boolean) {
        dataStore.set(batchEmbedLyricsKey, to)
        batchEmbedLyrics = to
    }

    fun updateBatchAddUnsyncedFallback(to: Boolean) {
        dataStore.set(batchAddUnsyncedFallbackKey, to)
        batchAddUnsyncedFallback = to
    }

    fun updateBatchCorrectMetadata(to: Boolean) {
        dataStore.set(batchCorrectMetadataKey, to)
        batchCorrectMetadata = to
    }

    fun updateBatchSkipExisting(to: Boolean) {
        dataStore.set(batchSkipExistingKey, to)
        batchSkipExisting = to
    }

    fun updateBatchSkipNoLyrics(to: Boolean) {
        dataStore.set(batchSkipNoLyricsKey, to)
        batchSkipNoLyrics = to
    }

    fun updateBatchAutoTryProviders(to: Boolean) {
        dataStore.set(batchAutoTryProvidersKey, to)
        batchAutoTryProviders = to
    }

    fun updateBatchFastMode(to: Boolean) {
        dataStore.set(batchFastModeKey, to)
        batchFastMode = to
    }

    fun updateSingleFastMode(to: Boolean) {
        dataStore.set(singleFastModeKey, to)
        singleFastMode = to
    }

    fun updateSortOrder(to: SortOrders) {
        dataStore.set(sortOrderKey, to.queryName)
        sortOrder = to
    }

    fun updateSortBy(to: SortValues) {
        dataStore.set(sortByKey, to.name)
        sortBy = to
    }

    /** Also points the batch "save .lrc" / "embed" switches at the new choice; they stay adjustable per run. */
    fun updateLyricsSaveMode(to: LyricsSaveMode) {
        dataStore.set(lyricsSaveModeKey, to.name)
        lyricsSaveMode = to
        updateBatchSaveLrc(to.writesLrc)
        updateBatchEmbedLyrics(to.embeds)
    }

    /** Counts one showing of the update popup for release [tag]; a different tag starts the count over. */
    fun recordUpdatePopupShown(tag: String) {
        val count = if (tag == updatePopupTag) updatePopupCount + 1 else 1
        runBlocking(Dispatchers.IO) {
            dataStore.edit {
                it[updatePopupTagKey] = tag
                it[updatePopupCountKey] = count
            }
        }
        updatePopupTag = tag
        updatePopupCount = count
    }
}

private val passedInitKey = booleanPreferencesKey("passed_init")
private val selectedProviderKey = stringPreferencesKey("provider")
private val legacyBlacklistedFoldersKey = stringPreferencesKey("blacklist") // pre-#21, read-only migration source
private val blacklistedFoldersSetKey = stringSetPreferencesKey("blacklist_folders")
private val folderFilterModeKey = stringPreferencesKey("folder_filter_mode")
private val folderWhitelistIncludedKey = stringSetPreferencesKey("folder_whitelist_included")
private val folderWhitelistExcludedKey = stringSetPreferencesKey("folder_whitelist_excluded")
private val providerOrderKey = stringPreferencesKey("provider_fallback_order")
private val disabledProvidersKey = stringPreferencesKey("disabled_providers")
private val hideLyricsKey = booleanPreferencesKey("hide_lyrics")
private val hiddenSongsKey = stringSetPreferencesKey("hidden_songs")
private val includeTranslationKey = booleanPreferencesKey("include_translation")
private val includeRomanizationKey = booleanPreferencesKey("include_romanization")
private val multiPersonWordByWordKey = booleanPreferencesKey("multi_person_word_by_word")
private val disableMarqueeKey = booleanPreferencesKey("marquee_disable")
private val pureBlackKey = booleanPreferencesKey("pure_black")
private val sdCardPathKey = stringPreferencesKey("sd_card_path")
private val showPathKey = booleanPreferencesKey("show_path")
private val sortOrderKey = stringPreferencesKey("sort_order")
private val sortByKey = stringPreferencesKey("sort_by")
private val directlyModifyTimestampsKey = booleanPreferencesKey("directly_modify_timestamps")
private val batchSaveLrcKey = booleanPreferencesKey("batch_save_lrc")
private val batchEmbedLyricsKey = booleanPreferencesKey("batch_embed_lyrics")
private val batchAddUnsyncedFallbackKey = booleanPreferencesKey("batch_add_unsynced_fallback")
private val batchCorrectMetadataKey = booleanPreferencesKey("batch_correct_metadata")
private val batchSkipExistingKey = booleanPreferencesKey("batch_skip_existing")
private val batchSkipNoLyricsKey = booleanPreferencesKey("batch_skip_no_lyrics")
private val batchAutoTryProvidersKey = booleanPreferencesKey("batch_auto_try_providers")
private val batchFastModeKey = booleanPreferencesKey("batch_fast_mode")
private val singleFastModeKey = booleanPreferencesKey("single_fast_mode")
private val lyricsSaveModeKey = stringPreferencesKey("lyrics_save_mode")
private val updatePopupTagKey = stringPreferencesKey("update_popup_tag")
private val updatePopupCountKey = intPreferencesKey("update_popup_count")