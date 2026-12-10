package com.abhinavxt.novelforge.ui.viewmodel

import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.abhinavxt.novelforge.data.BackupInfo
import com.abhinavxt.novelforge.data.BackupManager
import com.abhinavxt.novelforge.data.BackupResult
import com.abhinavxt.novelforge.data.BackupSelection
import com.abhinavxt.novelforge.data.AppFont
import com.abhinavxt.novelforge.data.AppTheme
import com.abhinavxt.novelforge.data.ColorScheme
import com.abhinavxt.novelforge.data.DictionaryLanguage
import com.abhinavxt.novelforge.data.ThemeMode
import com.abhinavxt.novelforge.data.ThemePreferences
import com.abhinavxt.novelforge.data.recs.RecPrefs
import com.abhinavxt.novelforge.data.recs.Recommender
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

data class RecsSettingsUi(
    val enabled: Boolean = false,
    val wifiOnly: Boolean = true,
    val adultSources: Boolean = false,
    val running: Boolean = false,
    val dismissedCount: Int = 0,
    /** [Recommender.genreKey] keys. */
    val blockedGenres: Set<String> = emptySet(),
    /** [Recommender.lang] codes; empty = all. */
    val allowedLanguages: Set<String> = emptySet(),
    val lastRun: String? = null
)

sealed class BackupUiState {
    object Idle : BackupUiState()
    object Loading : BackupUiState()
    data class BackupSuccess(val message: String) : BackupUiState()
    data class RestoreSuccess(val message: String) : BackupUiState()
    data class Error(val message: String) : BackupUiState()
    data class ConfirmRestore(val info: BackupInfo, val uri: Uri) : BackupUiState()
}

class SettingsViewModel(
    private val backupManager: BackupManager,
    private val themePreferences: ThemePreferences,
    private val recPrefs: RecPrefs? = null,
    private val recsStore: RecsStore? = null,
    private val onRecsSettingsChanged: () -> Unit = {},
    private val onRecsDisabled: () -> Unit = {},
    private val refreshRecs: () -> Unit = {},
    recsRunning: Flow<Boolean> = flowOf(false)
) : ViewModel() {

    private val _recs = MutableStateFlow(readRecs())
    val recs: StateFlow<RecsSettingsUi> = combine(_recs, recsRunning, recsStore?.observeDismissalCount() ?: flowOf(0)) { r, running, n ->
        // lastRun is re-read on every emission: the worker writes it, then running flips to false.
        r.copy(running = running, dismissedCount = n, lastRun = recPrefs?.lastRun)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, _recs.value)

    private fun readRecs() = RecsSettingsUi(
        enabled = recPrefs?.enabled ?: false,
        wifiOnly = recPrefs?.wifiOnly ?: true,
        adultSources = recPrefs?.adultSources ?: false,
        blockedGenres = recPrefs?.blockedGenres ?: emptySet(),
        allowedLanguages = recPrefs?.allowedLanguages ?: emptySet(),
        lastRun = recPrefs?.lastRun
    )

    fun setRecsEnabled(on: Boolean) {
        recPrefs?.enabled = on
        if (!on) {
            // Back to the never-run state, so Home offers "Find recommendations" instead of "nothing found".
            recPrefs?.firstRunDone = false
            recPrefs?.lastRun = null
        }
        if (on) onRecsSettingsChanged() else onRecsDisabled()
        _recs.value = readRecs()
    }

    fun setRecsWifiOnly(on: Boolean) {
        recPrefs?.wifiOnly = on
        onRecsSettingsChanged()
        _recs.value = readRecs()
    }

    fun setRecsAdultSources(on: Boolean) {
        recPrefs?.adultSources = on
        onRecsSettingsChanged()
        _recs.value = readRecs()
    }

    /** Genres offered in the blocked-genres dialog: one per genre key, original text, sorted. */
    private val _knownGenres = MutableStateFlow<List<String>>(emptyList())
    val knownGenres: StateFlow<List<String>> = _knownGenres.asStateFlow()

    fun loadKnownGenres() {
        viewModelScope.launch {
            _knownGenres.value = recsStore?.knownGenres().orEmpty()
                .distinctBy { Recommender.genreKey(it) }
                .filter { Recommender.genreKey(it).isNotEmpty() }
                .sortedBy { it.lowercase() }
        }
    }

    fun toggleBlockedGenre(name: String) {
        val key = Recommender.genreKey(name).ifEmpty { return }
        val cur = recPrefs?.blockedGenres ?: return
        recPrefs.blockedGenres = if (key in cur) cur - key else cur + key
        _recs.value = readRecs()
    }

    /** Languages of the installed sources, as lower-case codes, sorted. */
    fun installedLanguages(): List<String> =
        com.abhinavxt.novelforge.data.source.plugin.PluginManager.installed.value
            .map { Recommender.lang(it.lang) }.filter { it.isNotEmpty() }.distinct().sorted()

    fun toggleAllowedLanguage(code: String) {
        val key = Recommender.lang(code).ifEmpty { return }
        val cur = recPrefs?.allowedLanguages ?: return
        recPrefs.allowedLanguages = if (key in cur) cur - key else cur + key
        _recs.value = readRecs()
    }

    fun refreshRecsNow() {
        refreshRecs()
        _recs.value = readRecs()
    }

    fun clearRecsDismissals() {
        viewModelScope.launch { recsStore?.clearDismissals() }
    }

    private val _backupState = MutableStateFlow<BackupUiState>(BackupUiState.Idle)
    val backupState: StateFlow<BackupUiState> = _backupState.asStateFlow()

    // Survives activity recreation while the file picker is open.
    private val _backupSelection = MutableStateFlow(BackupSelection.ALL)
    val backupSelection: StateFlow<BackupSelection> = _backupSelection.asStateFlow()
    private val _showBackupOptions = MutableStateFlow(false)
    val showBackupOptions: StateFlow<Boolean> = _showBackupOptions.asStateFlow()
    fun setBackupSelection(selection: BackupSelection) { _backupSelection.value = selection }
    fun setShowBackupOptions(show: Boolean) { _showBackupOptions.value = show }

    // Theme state — delegates to ThemePreferences StateFlows
    val themeMode: StateFlow<ThemeMode> = themePreferences.themeMode
    val colorScheme: StateFlow<ColorScheme> = themePreferences.colorScheme
    val appTheme: StateFlow<AppTheme> = themePreferences.appTheme
    val appFont: StateFlow<AppFont> = themePreferences.appFont
    val customPrimaryColor: StateFlow<Long> = themePreferences.customPrimaryColor
    val customAppBackground: StateFlow<Long> = themePreferences.customAppBackground
    val customAppTextColor: StateFlow<Long> = themePreferences.customAppTextColor
    val dictionaryLanguage: StateFlow<DictionaryLanguage> = themePreferences.dictionaryLanguage

    fun setThemeMode(mode: ThemeMode) {
        themePreferences.setThemeMode(mode)
    }

    fun setColorScheme(scheme: ColorScheme) {
        themePreferences.setColorScheme(scheme)
    }

    fun setAppFont(font: AppFont) {
        themePreferences.setAppFont(font)
    }

    fun setAppTheme(theme: AppTheme) {
        themePreferences.setAppTheme(theme)
    }

    fun setCustomAppBackground(color: Long) {
        themePreferences.setCustomAppBackground(color)
    }

    fun setCustomAppTextColor(color: Long) {
        themePreferences.setCustomAppTextColor(color)
    }

    fun setCustomPrimaryColor(color: Long) {
        themePreferences.setCustomPrimaryColor(color)
    }

    fun setDictionaryLanguage(language: DictionaryLanguage) {
        themePreferences.setDictionaryLanguage(language)
    }

    fun generateBackupFilename(): String {
        return backupManager.generateBackupFilename()
    }

    fun createBackup(uri: Uri, selection: BackupSelection = BackupSelection.ALL) {
        viewModelScope.launch {
            _backupState.value = BackupUiState.Loading

            when (val result = backupManager.createBackup(uri, selection)) {
                is BackupResult.Success -> {
                    _backupState.value = BackupUiState.BackupSuccess(result.message)
                }
                is BackupResult.Error -> {
                    _backupState.value = BackupUiState.Error(result.message)
                }
            }
        }
    }

    fun prepareRestore(uri: Uri) {
        viewModelScope.launch {
            _backupState.value = BackupUiState.Loading

            val info = backupManager.getBackupInfo(uri)
            if (info != null) {
                _backupState.value = BackupUiState.ConfirmRestore(info, uri)
            } else {
                _backupState.value = BackupUiState.Error(
                    "Could not read backup file. Please select a valid Novel Forge backup."
                )
            }
        }
    }

    fun confirmRestore(uri: Uri, includeDownloads: Boolean) {
        viewModelScope.launch {
            _backupState.value = BackupUiState.Loading

            when (val result = backupManager.restoreBackup(uri, includeDownloads)) {
                is BackupResult.Success -> {
                    _backupState.value = BackupUiState.RestoreSuccess(result.message)
                }
                is BackupResult.Error -> {
                    _backupState.value = BackupUiState.Error(result.message)
                }
            }
        }
    }

    fun cancelRestore() {
        _backupState.value = BackupUiState.Idle
    }

    fun dismissMessage() {
        _backupState.value = BackupUiState.Idle
    }

    class Factory(
        private val backupManager: BackupManager,
        private val themePreferences: ThemePreferences,
        private val recPrefs: RecPrefs? = null,
        private val recsStore: RecsStore? = null,
        private val onRecsSettingsChanged: () -> Unit = {},
        private val onRecsDisabled: () -> Unit = {},
        private val refreshRecs: () -> Unit = {},
        private val recsRunning: Flow<Boolean> = flowOf(false)
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(
                backupManager, themePreferences, recPrefs, recsStore,
                onRecsSettingsChanged, onRecsDisabled, refreshRecs, recsRunning
            ) as T
        }
    }
}