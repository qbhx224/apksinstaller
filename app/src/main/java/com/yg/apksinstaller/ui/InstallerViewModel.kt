package com.yg.apksinstaller.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.yg.apksinstaller.archive.BundleReader
import com.yg.apksinstaller.archive.LoadedBundle
import com.yg.apksinstaller.install.InstallOptions
import com.yg.apksinstaller.install.PrivilegeInstaller
import com.yg.apksinstaller.install.SystemSessionInstaller
import com.yg.apksinstaller.install.UnknownSourcesPermissionException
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
    val selectedSplits: Set<String> = emptySet(),
    val options: InstallOptions = InstallOptions(),
    val progress: Float? = null,
    val status: String = "",
    val logs: List<String> = emptyList(),
    val message: String? = null,
    val pendingInstallIntent: Intent? = null,
    val requestUnknownSourcesPermission: Boolean = false,
)

class InstallerViewModel(application: Application) : AndroidViewModel(application) {

    private val reader = BundleReader(application)
    private val privilegeInstaller = PrivilegeInstaller(application)
    private val systemInstaller = SystemSessionInstaller(application)

    private val mutableState = MutableStateFlow(InstallerUiState())
    val state: StateFlow<InstallerUiState> = mutableState.asStateFlow()

    val serverConnected: StateFlow<Boolean> = Privilege.serverState
        .map { it != null }
        .stateIn(viewModelScope, SharingStarted.Eagerly, Privilege.serverState.value != null)

    fun load(uri: Uri) {
        viewModelScope.launch {
            val previousArchive = mutableState.value.bundle?.archive
            mutableState.update {
                it.copy(
                    analyzing = true,
                    installing = false,
                    bundle = null,
                    selectedSplits = emptySet(),
                    logs = emptyList(),
                    progress = null,
                    message = null,
                )
            }
            runCatching {
                withContext(Dispatchers.IO) {
                    previousArchive?.delete()
                    val name = reader.displayNameOf(uri)
                    val archive = reader.copyToCache(uri, name)
                    val info = reader.inspect(archive, name)
                    LoadedBundle(archive = archive, info = info)
                }
            }.onSuccess { loaded ->
                val recommended = loaded.info.splits
                    .filter { it.isBase || it.recommended }
                    .map { it.entryName }
                    .toSet()
                mutableState.update {
                    it.copy(
                        analyzing = false,
                        bundle = loaded,
                        selectedSplits = recommended,
                        status = "已解析安装包",
                    )
                }
            }.onFailure { error ->
                mutableState.update {
                    it.copy(
                        analyzing = false,
                        bundle = null,
                        selectedSplits = emptySet(),
                        message = error.message ?: "解析安装包失败",
                    )
                }
            }
        }
    }

    fun toggleSplit(entryName: String) {
        val splits = mutableState.value.bundle?.info?.splits ?: return
        val target = splits.firstOrNull { it.entryName == entryName } ?: return
        if (target.isBase) return
        mutableState.update { state ->
            val updated = if (entryName in state.selectedSplits) {
                state.selectedSplits - entryName
            } else {
                state.selectedSplits + entryName
            }
            state.copy(selectedSplits = updated)
        }
    }

    fun resetRecommendedSplits() {
        val splits = mutableState.value.bundle?.info?.splits ?: return
        val recommended = splits.filter { it.isBase || it.recommended }.map { it.entryName }.toSet()
        mutableState.update { it.copy(selectedSplits = recommended) }
    }

    fun updateOptions(transform: (InstallOptions) -> InstallOptions) {
        mutableState.update { it.copy(options = transform(it.options)) }
    }

    fun install() {
        val current = mutableState.value
        val loaded = current.bundle ?: return
        if (current.installing) return

        val selectedSplits = loaded.info.splits.filter { it.isBase || it.entryName in current.selectedSplits }
        if (selectedSplits.isEmpty()) {
            mutableState.update { it.copy(message = "请至少选择一个分片") }
            return
        }

        val usePrivilege = Privilege.serverState.value != null
        if (!usePrivilege && !systemInstaller.canRequestPackageInstalls()) {
            mutableState.update {
                it.copy(
                    requestUnknownSourcesPermission = true,
                    message = "请先在系统设置中开启“允许安装未知应用”权限，再返回点击安装",
                )
            }
            return
        }

        viewModelScope.launch {
            mutableState.update {
                it.copy(
                    installing = true,
                    progress = 0f,
                    status = if (usePrivilege) "开始特权安装" else "开始系统会话安装",
                    logs = emptyList(),
                    message = null,
                )
            }
            val options = mutableState.value.options
            runCatching {
                if (usePrivilege) {
                    privilegeInstaller.install(
                        info = loaded.info,
                        archive = loaded.archive,
                        selectedSplits = selectedSplits,
                        options = options,
                        onLog = { line ->
                            mutableState.update { it.copy(logs = (it.logs + line).takeLast(200)) }
                        },
                        onProgress = { fraction, text ->
                            mutableState.update { it.copy(progress = fraction, status = text) }
                        },
                    )
                } else {
                    systemInstaller.install(
                        info = loaded.info,
                        archive = loaded.archive,
                        selectedSplits = selectedSplits,
                        onLog = { line ->
                            mutableState.update { it.copy(logs = (it.logs + line).takeLast(200)) }
                        },
                        onProgress = { fraction, text ->
                            mutableState.update { it.copy(progress = fraction, status = text) }
                        },
                        onUserAction = { confirmIntent ->
                            mutableState.update { it.copy(pendingInstallIntent = confirmIntent) }
                        },
                    )
                }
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
            }.onFailure { error ->
                mutableState.update {
                    it.copy(
                        installing = false,
                        progress = null,
                        status = "安装失败",
                        requestUnknownSourcesPermission = error is UnknownSourcesPermissionException,
                        message = error.message ?: "安装失败",
                    )
                }
            }
        }
    }

    fun consumePendingInstallIntent() {
        mutableState.update { it.copy(pendingInstallIntent = null) }
    }

    fun consumeUnknownSourcesRequest() {
        mutableState.update { it.copy(requestUnknownSourcesPermission = false) }
    }

    fun clearMessage() {
        mutableState.update { it.copy(message = null) }
    }

    override fun onCleared() {
        mutableState.value.bundle?.archive?.delete()
        super.onCleared()
    }
}
