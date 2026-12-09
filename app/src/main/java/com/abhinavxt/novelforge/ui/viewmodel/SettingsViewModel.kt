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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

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
    private val themePreferences: ThemePreferences
) : ViewModel() {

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
        private val themePreferences: ThemePreferences
    ) : ViewModelProvider.Factory {
        @Suppress("UNCHECKED_CAST")
        override fun <T : ViewModel> create(modelClass: Class<T>): T {
            return SettingsViewModel(backupManager, themePreferences) as T
        }
    }
}