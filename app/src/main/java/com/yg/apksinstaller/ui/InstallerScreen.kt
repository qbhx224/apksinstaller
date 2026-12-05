package com.yg.apksinstaller.ui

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
                BundleCard(state = state, onPick = onPick)
                OptionsCard(
                    options = state.options,
                    hasObb = bundle.info.obbs.isNotEmpty(),
                    onUpdate = onUpdateOptions,
                )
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
                        enabled = !state.installing && serverConnected,
                    ) { Text(if (state.installing) "安装中…" else "开始安装") }
                }
                if (!serverConnected) {
                    Text(
                        text = "安装需要通过 priv-kit 建立 Root 或 ADB 特权连接，点右上角进入“特权服务”页启动。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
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
                    text = if (serverConnected) "特权服务已连接" else "特权服务未连接",
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = if (serverConnected) {
                        "pm 安装会话将由特权进程执行，可直接安装拆分包"
                    } else {
                        "点击进入特权页，使用 Root / 无线 ADB / 手动脚本启动"
                    },
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            Text("进入", style = MaterialTheme.typography.labelLarge)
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
                    text = "支持 .apks / .apkm / .xapk / .apk（含 zip 拆分包的变体）",
                    style = MaterialTheme.typography.bodySmall,
                )
                Button(onClick = onPick) { Text("选择安装包") }
            }
        }
    }
}

@Composable
private fun BundleCard(state: InstallerUiState, onPick: () -> Unit) {
    val bundle = state.bundle ?: return
    val info = bundle.info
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
                    if (info.isMultiSplit) append(" · ${info.splits.size} 个分片") else append(" · 单 APK")
                    append(" · ")
                    append(PrivilegeInstaller.humanBytes(info.totalApkBytes))
                },
                style = MaterialTheme.typography.bodySmall,
            )
            Text(
                text = info.displayName,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
            Spacer(Modifier.height(4.dp))
            info.splits.forEach { split ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = split.fileName,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.weight(1f),
                    )
                    if (split.isBase) LabelChip("base")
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
            TextButton(onClick = onPick) { Text("换个安装包") }
        }
    }
}

@Composable
private fun LabelChip(text: String) {
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small,
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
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
                title = "覆盖安装（-r）",
                subtitle = "保留应用数据，替换已安装版本",
                checked = options.replace,
                onCheckedChange = { value -> onUpdate { it.copy(replace = value) } },
            )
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
                    subtitle = "复制到 /sdcard/Android/obb/<包名>/",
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