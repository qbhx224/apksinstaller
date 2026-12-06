package com.yg.apksinstaller.ui

import android.os.Build
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.yg.apksinstaller.install.InstallOptions
import com.yg.apksinstaller.install.PrivilegeInstaller

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun InstallerScreen(
    state: InstallerUiState,
    serverConnected: Boolean,
    onPick: () -> Unit,
    onInstall: () -> Unit,
    onOpenPrivilege: () -> Unit,
    onToggleSplit: (String) -> Unit,
    onResetSplits: () -> Unit,
    onUpdateOptions: ((InstallOptions) -> InstallOptions) -> Unit,
    onMessageShown: () -> Unit,
) {
    val snackbar = remember { SnackbarHostState() }
    LaunchedEffect(state.message) {
        val message = state.message ?: return@LaunchedEffect
        snackbar.showSnackbar(message)
        onMessageShown()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("APKS 安装器", fontWeight = FontWeight.SemiBold) },
                actions = {
                    TextButton(onClick = onOpenPrivilege) {
                        Text(if (serverConnected) "特权已连接" else "特权未连接")
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            modifier = Modifier
                .padding(padding)
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ConnectionCard(serverConnected = serverConnected, onOpenPrivilege = onOpenPrivilege)

            val bundle = state.bundle
            if (bundle == null) {
                EmptyCard(analyzing = state.analyzing, onPick = onPick)
            } else {
                BundleCard(
                    state = state,
                    onPick = onPick,
                    onToggleSplit = onToggleSplit,
                    onResetSplits = onResetSplits,
                )
                if (serverConnected) {
                    OptionsCard(
                        options = state.options,
                        hasObb = bundle.info.obbs.isNotEmpty(),
                        onUpdate = onUpdateOptions,
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    OutlinedButton(
                        onClick = onPick,
                        modifier = Modifier.weight(1f),
                        enabled = !state.installing,
                    ) { Text("重新选择") }
                    Button(
                        onClick = onInstall,
                        modifier = Modifier.weight(1f),
                        enabled = !state.installing && state.selectedSplits.isNotEmpty(),
                    ) {
                        Text(
                            when {
                                state.installing -> "安装中…"
                                serverConnected -> "特权安装"
                                else -> "开始安装"
                            },
                        )
                    }
                }
                if (!serverConnected) {
                    Text(
                        text = "当前使用免 Root 系统会话模式安装拆分包（需在系统弹窗中点确认）；若需静默安装、来源伪装、降级或自动写入 OBB，可点上方进入“特权服务”页连接 Root / ADB。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }

            if (state.installing || state.logs.isNotEmpty()) {
                ProgressCard(state = state)
            }
        }
    }
}

@Composable
private fun ConnectionCard(serverConnected: Boolean, onOpenPrivilege: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(
            containerColor = if (serverConnected) {
                MaterialTheme.colorScheme.primaryContainer
            } else {
                MaterialTheme.colorScheme.surfaceVariant
            },
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onOpenPrivilege)
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    text = if (serverConnected) "特权模式已连接" else "系统会话模式（免 Root / ADB）",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (serverConnected) {
                        "静默安装，支持来源伪装、降级、授权限与 OBB 权限修正"
                    } else {
                        "可直接安装拆分包（弹窗确认）；如需静默或高级选项，点击配置特权"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text(if (serverConnected) "管理" else "特权", style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun EmptyCard(analyzing: Boolean, onPick: () -> Unit) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (analyzing) {
                CircularProgressIndicator(modifier = Modifier.size(32.dp))
                Text("正在解析安装包…")
            } else {
                Text("选择一个安装包", style = MaterialTheme.typography.titleMedium)
                Text(
                    text = "支持 .apks / .apkm / .xapk / .apk（自动按设备架构筛选兼容分片）",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onPick) { Text("选择安装包") }
            }
        }
    }
}

@Composable
private fun BundleCard(
    state: InstallerUiState,
    onPick: () -> Unit,
    onToggleSplit: (String) -> Unit,
    onResetSplits: () -> Unit,
) {
    val bundle = state.bundle ?: return
    val info = bundle.info
    val selectedList = info.splits.filter { it.isBase || it.entryName in state.selectedSplits }
    val selectedBytes = selectedList.sumOf { it.size }
    val recommendedSet = info.splits.filter { it.isBase || it.recommended }.map { it.entryName }.toSet()
    val selectionModified = state.selectedSplits != recommendedSet

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = info.appLabel ?: info.packageName ?: info.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f),
                )
                LabelChip(info.format.displayName)
            }
            Text(
                text = info.packageName ?: "未能读取应用 ID",
                style = MaterialTheme.typography.bodyMedium,
                fontFamily = FontFamily.Monospace,
            )
            Text(
                text = buildString {
                    append("版本 ")
                    append(info.versionName ?: "-")
                    append("（")
                    append(info.versionCode)
                    append("）")
                    if (info.isMultiSplit) {
                        append(" · 已选 ${selectedList.size}/${info.splits.size} 个分片")
                    } else {
                        append(" · 单 APK")
                    }
                    append(" · ")
                    append(PrivilegeInstaller.humanBytes(selectedBytes))
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = info.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )

            if (info.warnings.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.errorContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        info.warnings.forEach { warning ->
                            Text(
                                text = warning,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                            )
                        }
                    }
                }
            }

            if (info.isMultiSplit) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = "已自动勾选当前设备兼容分片，可按需微调",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                        modifier = Modifier.weight(1f),
                    )
                    if (selectionModified) {
                        TextButton(
                            onClick = onResetSplits,
                            enabled = !state.installing,
                        ) {
                            Text("恢复推荐")
                        }
                    }
                }
            } else {
                Spacer(Modifier.height(4.dp))
            }

            info.splits.forEach { split ->
                val checked = split.isBase || split.entryName in state.selectedSplits
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable(enabled = !state.installing && !split.isBase) {
                            onToggleSplit(split.entryName)
                        },
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (info.isMultiSplit) {
                        Checkbox(
                            checked = checked,
                            onCheckedChange = { if (!split.isBase) onToggleSplit(split.entryName) },
                            enabled = !state.installing && !split.isBase,
                        )
                    }
                    Text(
                        text = split.fileName,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        color = if (checked) {
                            MaterialTheme.colorScheme.onSurface
                        } else {
                            MaterialTheme.colorScheme.outline
                        },
                        modifier = Modifier.weight(1f),
                    )
                    val chipText = split.tag ?: if (split.isBase) "base" else null
                    if (chipText != null) {
                        Spacer(Modifier.size(4.dp))
                        LabelChip(
                            text = chipText,
                            containerColor = when {
                                !split.compatible -> MaterialTheme.colorScheme.errorContainer
                                split.isBase -> MaterialTheme.colorScheme.primaryContainer
                                else -> MaterialTheme.colorScheme.secondaryContainer
                            },
                            contentColor = when {
                                !split.compatible -> MaterialTheme.colorScheme.onErrorContainer
                                split.isBase -> MaterialTheme.colorScheme.onPrimaryContainer
                                else -> MaterialTheme.colorScheme.onSecondaryContainer
                            },
                        )
                    }
                    Spacer(Modifier.size(6.dp))
                    Text(
                        text = PrivilegeInstaller.humanBytes(split.size),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.outline,
                    )
                }
            }

            if (info.obbs.isNotEmpty()) {
                Text(
                    text = "附带 OBB：${info.obbs.size} 个（${PrivilegeInstaller.humanBytes(info.totalObbBytes)}）",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
            TextButton(onClick = onPick, enabled = !state.installing) { Text("换个安装包") }
        }
    }
}

@Composable
private fun LabelChip(
    text: String,
    containerColor: Color = MaterialTheme.colorScheme.secondaryContainer,
    contentColor: Color = MaterialTheme.colorScheme.onSecondaryContainer,
) {
    Surface(
        color = containerColor,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = contentColor,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun OptionsCard(
    options: InstallOptions,
    hasObb: Boolean,
    onUpdate: ((InstallOptions) -> InstallOptions) -> Unit,
) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(vertical = 8.dp)) {
            Text(
                text = "安装选项",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp),
            )
            OptionRow(
                title = "伪装为 Google Play 安装（-i）",
                subtitle = "设置安装来源为 com.android.vending，规避商店来源校验闪退",
                checked = options.spoofPlayStore,
                onCheckedChange = { value -> onUpdate { it.copy(spoofPlayStore = value) } },
            )
            OptionRow(
                title = "覆盖安装（-r）",
                subtitle = "保留应用数据，替换已安装版本",
                checked = options.replace,
                onCheckedChange = { value -> onUpdate { it.copy(replace = value) } },
            )
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                OptionRow(
                    title = "绕过低目标 SDK 限制",
                    subtitle = "允许在 Android 14+ 上安装旧版 targetSdk 应用",
                    checked = options.bypassLowTargetSdk,
                    onCheckedChange = { value -> onUpdate { it.copy(bypassLowTargetSdk = value) } },
                )
            }
            OptionRow(
                title = "允许降级（-d）",
                subtitle = "安装比当前设备更旧的版本",
                checked = options.allowDowngrade,
                onCheckedChange = { value -> onUpdate { it.copy(allowDowngrade = value) } },
            )
            OptionRow(
                title = "授予运行时权限（-g）",
                subtitle = "安装后直接授予清单中的运行时权限",
                checked = options.grantPermissions,
                onCheckedChange = { value -> onUpdate { it.copy(grantPermissions = value) } },
            )
            OptionRow(
                title = "安装前卸载",
                subtitle = "签名不一致导致更新失败时先卸载旧版本",
                checked = options.uninstallFirst,
                onCheckedChange = { value -> onUpdate { it.copy(uninstallFirst = value) } },
            )
            if (hasObb) {
                OptionRow(
                    title = "安装 OBB 数据包",
                    subtitle = "复制到 Android/obb/<包名>/ 并修正权限",
                    checked = options.installObb,
                    onCheckedChange = { value -> onUpdate { it.copy(installObb = value) } },
                )
            }
        }
    }
}

@Composable
private fun OptionRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ProgressCard(state: InstallerUiState) {
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("安装进度", style = MaterialTheme.typography.titleSmall)
            LinearProgressIndicator(
                progress = { state.progress ?: 0f },
                modifier = Modifier.fillMaxWidth(),
            )
            Text(
                text = state.status.ifBlank { "等待中" },
                style = MaterialTheme.typography.bodySmall,
            )
            if (state.logs.isNotEmpty()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = state.logs.takeLast(14).joinToString("\n"),
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        fontSize = 11.sp,
                        modifier = Modifier.padding(10.dp),
                    )
                }
            }
        }
    }
}
