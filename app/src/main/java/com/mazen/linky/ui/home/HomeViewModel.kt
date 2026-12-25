package com.mazen.linky.ui.home

import androidx.lifecycle.ViewModel
import com.mazen.linky.model.FormatOption
import com.mazen.linky.model.LinkyVideoInfo
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

sealed interface FetchUiState {
    object Idle : FetchUiState
    object Loading : FetchUiState
    data class Success(val info: LinkyVideoInfo) : FetchUiState
    data class Error(val message: String) : FetchUiState
}

class HomeViewModel : ViewModel() {
    var videoInfo: LinkyVideoInfo? = null
    var selectedFormat: FormatOption? = null
    var isAudioSelected: Boolean = false
    var isFetching: Boolean = false
    var isDownloading: Boolean = false

    private val _fetchState = MutableStateFlow<FetchUiState>(FetchUiState.Idle)
    val fetchState: StateFlow<FetchUiState> = _fetchState.asStateFlow()

    private val _sharedLink = MutableStateFlow<String?>(null)
    val sharedLink: StateFlow<String?> = _sharedLink.asStateFlow()

    fun setSharedLink(url: String) {
        _sharedLink.value = url
    }

    fun consumeSharedLink() {
        _sharedLink.value = null
    }

    fun setFetchLoading() {
        isFetching = true
        videoInfo = null
        selectedFormat = null
        _fetchState.value = FetchUiState.Loading
    }

    fun setFetchSuccess(info: LinkyVideoInfo) {
        isFetching = false
        videoInfo = info
        isAudioSelected = false
        selectedFormat = null
        _fetchState.value = FetchUiState.Success(info)
    }

    fun setFetchError(message: String) {
        isFetching = false
        _fetchState.value = FetchUiState.Error(message)
    }

    fun clearFetchState() {
        isFetching = false
        _fetchState.value = FetchUiState.Idle
    }
}
