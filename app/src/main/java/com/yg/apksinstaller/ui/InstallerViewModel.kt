package com.yg.apksinstaller.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yg.apksinstaller.archive.BundleReader
import com.yg.apksinstaller.archive.LoadedBundle
import com.yg.apksinstaller.install.InstallOptions
import com.yg.apksinstaller.install.PrivilegeInstaller
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import priv.kit.core.Privilege

data class InstallerUiState(
    val analyzing: Boolean = false,
    val installing: Boolean = false,
    val bundle: LoadedBundle? = null,
    val options: InstallOptions = InstallOptions(),
    val progress: Float? = null,
    val status: String = "",
    val logs: List<String> = emptyList(),
    val message: String? = null,
)

class InstallerViewModel(application: Application) : AndroidViewModel(application) {

    private val reader = BundleReader(application)
    private val installer = PrivilegeInstaller(application)

    private val mutableState = MutableStateFlow(InstallerUiState())
    val state: StateFlow<InstallerUiState> = mutableState.asStateFlow()

    val serverConnected: StateFlow<Boolean> = Privilege.serverState
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Privilege.serverState.value != null)

    fun load(uri: Uri) {
        viewModelScope.launch {
            mutableState.update {
                it.copy(analyzing = true, installing = false, bundle = null, logs = emptyList(), progress = null, message = null)
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    val name = reader.displayNameOf(uri)
                    val archive = reader.copyToCache(uri, name)
                    val info = reader.inspect(archive, name)
                    LoadedBundle(archive = archive, info = info)
                }
            }.onSuccess { loaded ->
                mutableState.update { it.copy(analyzing = false, bundle = loaded, status = "已解析安装包") }
            }.onFailure { error ->
                mutableState.update {
                    it.copy(analyzing = false, bundle = null, message = error.message ?: "解析安装包失败")
                }
            }
        }
    }

    fun updateOptions(transform: (InstallOptions) -> InstallOptions) {
        mutableState.update { it.copy(options = transform(it.options)) }
    }

    fun install() {
        val loaded = mutableState.value.bundle ?: return
        if (mutableState.value.installing) return
        if (Privilege.serverState.value == null) {
            mutableState.update { it.copy(message = "特权服务未连接：请先在“特权服务”页启动 Root 或 ADB 服务") }
            return
        }
        viewModelScope.launch {
            mutableState.update {
                it.copy(
                    installing = true,
                    progress = 0f,
                    status = "开始安装",
                    logs = emptyList(),
                    message = null,
                )
            }
            val options = mutableState.value.options
            runCatching {
                installer.install(
                    info = loaded.info,
                    archive = loaded.archive,
                    options = options,
                    onLog = { line ->
                        mutableState.update { it.copy(logs = (it.logs + line).takeLast(200)) }
                    },
                    onProgress = { fraction, text ->
                        mutableState.update { it.copy(progress = fraction, status = text) }
                    },
                )
            }.onSuccess { outcome ->
                val obb = if (outcome.installedObbs > 0) "，OBB ${outcome.installedObbs} 个" else ""
                mutableState.update {
                    it.copy(
                        installing = false,
                        progress = null,
                        status = "安装完成",
                        message = "安装成功：${outcome.packageName}（${outcome.installedSplits} 个分片$obb）",
                    )
                }
                loaded.archive.delete()
            }.onFailure { error ->
                mutableState.update {
                    it.copy(
                        installing = false,
                        progress = null,
                        status = "安装失败",
                        message = error.message ?: "安装失败",
                    )
                }
            }
        }
    }

    fun clearMessage() {
        mutableState.update { it.copy(message = null) }
    }

    override fun onCleared() {
        mutableState.value.bundle?.archive?.delete()
        super.onCleared()
    }
}