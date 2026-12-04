package com.hipotv.player

import android.app.Application
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class MainViewModel(app: Application) : AndroidViewModel(app) {
    private val dao = (app as HipoApp).db.videos()
    val scanner = Scanner(app)
    val videos = dao.observe().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    val scanning = MutableStateFlow(false)
    val message = MutableStateFlow("")
    private var job: Job? = null

    fun scan() {
        job?.cancel()
        job = viewModelScope.launch {
            scanning.value = true
            message.value = "Scanning storage..."
            try {
                val found = scanner.scan()
                dao.merge(found)
                message.value = "Scan complete: ${found.size} videos available"
                scanning.value = false
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.e("HipoTV", "Scan failed", e)
                message.value = "Scan failed: ${e.message}"
                scanning.value = false
            }
        }
    }

    fun cancelScan() {
        job?.cancel()
        scanning.value = false
        message.value = "Scan cancelled"
    }

    fun toggleFavorite(id: String) {
        viewModelScope.launch { dao.toggleFavorite(id) }
    }
}
