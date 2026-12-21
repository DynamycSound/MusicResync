@file:Suppress("SpellCheckingInspection")

package pl.lambada.songsync.ui.screens.settings

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Scaffold
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.res.stringResource
import androidx.navigation.NavController
import pl.lambada.songsync.R
import pl.lambada.songsync.data.remote.UpdateState
import pl.lambada.songsync.data.UserSettingsController
import pl.lambada.songsync.ui.components.SettingsHeadLabel
import pl.lambada.songsync.ui.screens.settings.components.OffsetModeSwitch
import pl.lambada.songsync.ui.screens.settings.components.SettingsScreenTopBar
import pl.lambada.songsync.ui.screens.settings.components.AppInfoSection
import pl.lambada.songsync.ui.screens.settings.components.ContributorsSection
import pl.lambada.songsync.ui.screens.settings.components.CreditsSection
import pl.lambada.songsync.ui.screens.settings.components.ExternalLinkSection
import pl.lambada.songsync.ui.screens.settings.components.FastModeSwitch
import pl.lambada.songsync.ui.screens.settings.components.LyricsSaveModeSetting
import pl.lambada.songsync.ui.screens.settings.components.MarqueeSwitch
import pl.lambada.songsync.ui.screens.settings.components.MultiPersonSwitch
import pl.lambada.songsync.ui.screens.settings.components.ProviderOrderSection
import pl.lambada.songsync.ui.screens.settings.components.PureBlackThemeSwitch
import pl.lambada.songsync.ui.screens.settings.components.RomanizationSwitch
import pl.lambada.songsync.ui.screens.settings.components.SdCardPathSetting
import pl.lambada.songsync.ui.screens.settings.components.ShowPathSwitch
import pl.lambada.songsync.ui.screens.settings.components.SpotifySecretsStatus
import pl.lambada.songsync.ui.screens.settings.components.UpdateAvailableDialog
import pl.lambada.songsync.util.ext.getVersion

/**
 * Composable function for AboutScreen component.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsScreen(
    viewModel: SettingsViewModel,
    userSettingsController: UserSettingsController,
    navController: NavController
) {
    val context = LocalContext.current
    val uriHandler = LocalUriHandler.current
    val version = context.getVersion()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior()

    Scaffold(
        modifier = Modifier.nestedScroll(scrollBehavior.nestedScrollConnection),
        topBar = {
            SettingsScreenTopBar(
                navController = navController,
                scrollBehavior = scrollBehavior
            )
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier.fillMaxWidth(),
            contentPadding = paddingValues
        ) {
            item { SettingsHeadLabel(label = stringResource(id = R.string.theme)) }
            item {
                if (isSystemInDarkTheme()) PureBlackThemeSwitch(
                    selected = userSettingsController.pureBlack,
                    onToggle = { userSettingsController.updatePureBlack(it) }
                )
            }
            item {
                MarqueeSwitch(
                    selected = userSettingsController.disableMarquee,
                    onToggle = { userSettingsController.updateDisableMarquee(it) }
                )
            }
            item {
                ShowPathSwitch(
                    selected = userSettingsController.showPath,
                    onToggle = { userSettingsController.updateShowPath(it) }
                )
            }

            item { SettingsHeadLabel(label = stringResource(R.string.saving_lyrics)) }
            item {
                LyricsSaveModeSetting(
                    selected = userSettingsController.lyricsSaveMode,
                    onSelect = { userSettingsController.updateLyricsSaveMode(it) }
                )
            }

            item { SettingsHeadLabel(label = stringResource(id = R.string.provider)) }
            // Most-used first: fast matching affects every search; the rest are format tweaks.
            item {
                FastModeSwitch(
                    selected = userSettingsController.singleFastMode,
                    onToggle = { userSettingsController.updateSingleFastMode(it) }
                )
            }
            item {
                MultiPersonSwitch(
                    selected = userSettingsController.multiPersonWordByWord,
                    onToggle = { userSettingsController.updateMultiPersonWordByWord(it) }
                )
            }
            item {
                RomanizationSwitch(
                    selected = userSettingsController.includeRomanization,
                    onToggle = { userSettingsController.updateIncludeRomanization(it) }
                )
            }
            item {
                OffsetModeSwitch(
                    selected = userSettingsController.directlyModifyTimestamps,
                    onToggle = { userSettingsController.updateDirectlyModifyTimestamps(it) }
                )
            }
            item { SpotifySecretsStatus() }

            item { SettingsHeadLabel(label = stringResource(id = R.string.provider_order)) }
            item {
                ProviderOrderSection(
                    order = userSettingsController.providerOrder,
                    disabled = userSettingsController.disabledProviders,
                    onMove = { provider, delta ->
                        val current = userSettingsController.providerOrder.toMutableList()
                        val from = current.indexOf(provider)
                        val to = from + delta
                        if (from != -1 && to in current.indices) {
                            current.removeAt(from)
                            current.add(to, provider)
                            userSettingsController.updateProviderOrder(current)
                        }
                    },
                    onToggle = { provider, enabled ->
                        userSettingsController.updateProviderEnabled(provider, enabled)
                    },
                )
            }

            item { SettingsHeadLabel(label = stringResource(R.string.now_playing)) }
            item { pl.lambada.songsync.nowplaying.NowPlayingSettingItem() }

            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
                item { SettingsHeadLabel(label = stringResource(R.string.sd_card)) }
                item {
                    SdCardPathSetting(
                        sdPath = userSettingsController.sdCardPath,
                        onClearPath = { userSettingsController.updateSdCardPath("") },
                        onUpdatePath = { newPath ->
                            userSettingsController.updateSdCardPath(
                                newPath
                            )
                        }
                    )
                }
            }

            item { SettingsHeadLabel(label = stringResource(R.string.about_songsync)) }
            item {
                AppInfoSection(
                    version = version,
                    onCheckForUpdates = { viewModel.checkForUpdates(context) }
                )
            }

            item { SettingsHeadLabel(label = stringResource(R.string.source_code)) }
            item {
                ExternalLinkSection(
                    url = "https://github.com/DynamycSound/MusicResync",
                    uriHandler = uriHandler
                )
            }

            item { SettingsHeadLabel(stringResource(R.string.contributors)) }
            item { ContributorsSection(uriHandler = uriHandler) }

            item { SettingsHeadLabel(label = stringResource(id = R.string.thanks_to)) }
            item { CreditsSection(uriHandler = uriHandler) }
        }
    }

    val updateState = viewModel.updateState
    if (updateState is UpdateState.UpdateAvailable) {
        UpdateAvailableDialog(
            onDismiss = viewModel::dismissUpdate,
            onDownloadRequest = { uriHandler.openUri(updateState.release.htmlURL) },
            latestVersion = updateState.release.tagName,
            currentVersion = version,
            changelog = updateState.release.changelog ?: ""
        )
    }
}
