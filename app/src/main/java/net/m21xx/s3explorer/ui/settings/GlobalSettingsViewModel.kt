package net.m21xx.s3explorer.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import net.m21xx.s3explorer.data.local.preferences.GlobalPreferences
import net.m21xx.s3explorer.data.local.preferences.SettingsDataStore
import javax.inject.Inject

@HiltViewModel
class GlobalSettingsViewModel @Inject constructor(
    private val settingsDataStore: SettingsDataStore
) : ViewModel() {

    val uiState: StateFlow<GlobalPreferences> = settingsDataStore.globalPreferences.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = GlobalPreferences()
    )

    fun toggleSafMount(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setSafMount(enabled)
        }
    }

    fun toggleTrustSsl(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setTrustSsl(enabled)
        }
    }

    fun toggleLockScreen(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setLockScreen(enabled)
        }
    }

    fun setLockGracePeriod(seconds: Int) {
        viewModelScope.launch {
            settingsDataStore.setLockGracePeriod(seconds)
        }
    }

    fun toggleLongDateFormat(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setLongDateFormat(enabled)
        }
    }

    fun toggleHideDotfiles(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setHideDotfiles(enabled)
        }
    }

    fun toggleShowThumbnails(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setShowThumbnails(enabled)
        }
    }

    fun toggleShowVideoThumbnails(enabled: Boolean) {
        viewModelScope.launch {
            settingsDataStore.setShowVideoThumbnails(enabled)
        }
    }

    fun updateThumbnailCacheSizeMB(sizeMB: Int) {
        viewModelScope.launch {
            val rounded = ((sizeMB + 32) / 64 * 64).coerceIn(64, 2048)
            settingsDataStore.setThumbnailCacheSizeMB(rounded)
        }
    }

    fun updateVideoCacheSizeMB(sizeMB: Int) {
        viewModelScope.launch {
            val rounded = ((sizeMB + 64) / 128 * 128).coerceIn(128, 4096)
            settingsDataStore.setVideoCacheSizeMB(rounded)
        }
    }

    fun setThemeMode(mode: String) {
        viewModelScope.launch {
            settingsDataStore.setThemeMode(mode)
        }
    }

    fun setCustomUserAgent(userAgent: String) {
        viewModelScope.launch {
            settingsDataStore.setCustomUserAgent(userAgent)
        }
    }
}
