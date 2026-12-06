package com.yg.apksinstaller.install

import android.content.Context
import android.os.Build
import com.yg.apksinstaller.archive.BundleInfo
import com.yg.apksinstaller.archive.SplitEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import priv.kit.core.Privilege
import priv.kit.core.command.PrivilegeCommand
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

open class InstallException(message: String, val detail: String = "") : IOException(if (detail.isBlank()) message else "$message\n$detail")

data class InstallOptions(
    val replace: Boolean = true,
    val allowDowngrade: Boolean = false,
    val grantPermissions: Boolean = false,
    val spoofPlayStore: Boolean = true,
    val bypassLowTargetSdk: Boolean = true,
    val uninstallFirst: Boolean = false,
    val installObb: Boolean = true,
)

data class InstallOutcome(
    val packageName: String,
    val installedSplits: Int,
    val installedObbs: Int,
)

class PrivilegeInstaller(private val context: Context) {

    suspend fun install(
        info: BundleInfo,
        archive: File,
        selectedSplits: List<SplitEntry>,
        options: InstallOptions,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (Privilege.serverState.value == null) {
            throw InstallException("特权服务未连接，请先在“特权服务”页通过 Root / ADB 启动")
        }
        val packageName = info.packageName
            ?: throw InstallException("无法从安装包中读取应用 ID，可能是加密或损坏的包")
        if (selectedSplits.isEmpty()) {
            throw InstallException("请至少选择一个待安装的 APK 分片")
        }
        if (!archive.exists()) {
            throw InstallException("缓存的安装包文件已不存在，请重新选择安装包")
        }

        val stagingDir = "${STAGING_ROOT}/${System.currentTimeMillis()}"
        val staging = Privilege.file(stagingDir)
        if (!staging.mkdirs() && !staging.isDirectory()) {
            throw InstallException("无法创建暂存目录 $stagingDir")
        }
        onLog("暂存目录：$stagingDir")

        try {
            val staged = stageSplits(info, archive, selectedSplits, staging, onLog, onProgress)
            val totalWritten = staged.sumOf { it.second }
            if (totalWritten <= 0L) {
                throw InstallException("分片推送后总字节数为 0，安装包可能已损坏")
            }

            if (options.uninstallFirst) {
                onLog("按设置先卸载 $packageName")
                val removed = runShell(listOf("pm", "uninstall", "--user", "current", packageName), 180_000)
                onLog(if (removed.succeeded) "已卸载旧版本" else "卸载返回：${removed.lastLine()}")
            }

            val sessionId = createSession(totalWritten, options, onLog)
            try {
                for ((index, item) in staged.withIndex()) {
                    val (remotePath, actualSize) = item
                    val name = remotePath.substringAfterLast('/')
                    onProgress(
                        (index + 1).toFloat() / staged.size,
                        "写入分片 ${index + 1}/${staged.size}：$name",
                    )
                    val result = runShell(
                        listOf("pm", "install-write", "-S", actualSize.toString(), sessionId.toString(), name, remotePath),
                        600_000,
                    )
                    if (!result.succeededWithSuccess) {
                        throw InstallException("写入分片 $name 失败", result.detail())
                    }
                    onLog("已写入 $name（${humanBytes(actualSize)}）")
                }

                onLog("提交安装会话 $sessionId …")
                val commit = runShell(listOf("pm", "install-commit", sessionId.toString()), 900_000)
                if (!commit.succeededWithSuccess) {
                    throw InstallException("安装提交失败", commit.detail())
                }
                onLog("安装成功：$packageName")
            } catch (error: Throwable) {
                runCatching { runShell(listOf("pm", "install-abandon", sessionId.toString()), 60_000) }
                throw error
            }

            var obbCount = 0
            if (options.installObb && !info.isSingleApk && info.obbs.isNotEmpty()) {
                obbCount = installObbs(info, archive, packageName, onLog, onProgress)
            }

            InstallOutcome(
                packageName = packageName,
                installedSplits = staged.size,
                installedObbs = obbCount,
            )
        } finally {
            val cleaned = runCatching { staging.deleteRecursively() }.getOrDefault(false)
            onLog(if (cleaned) "已清理暂存文件" else "暂存目录未能完全删除：$stagingDir")
        }
    }

    private fun stageSplits(
        info: BundleInfo,
        archive: File,
        selectedSplits: List<SplitEntry>,
        staging: priv.kit.core.file.PrivilegeFile,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
    ): List<Pair<String, Long>> {
        val estimatedTotal = selectedSplits.sumOf { it.size }.coerceAtLeast(1L)
        var pushed = 0L
        var lastReported = 0L
        val staged = ArrayList<Pair<String, Long>>(selectedSplits.size)

        fun copyStream(input: InputStream, split: SplitEntry, index: Int): Pair<String, Long> {
            val safeFileName = split.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
            val remoteName = String.format(Locale.ROOT, "%02d_%s", index, safeFileName)
            val remote = staging.resolve(remoteName)
            onProgress(
                (pushed.toFloat() / estimatedTotal).coerceIn(0f, 1f),
                "推送到设备 ${index + 1}/${selectedSplits.size}：${split.fileName}",
            )
            var splitWritten = 0L
            remote.openOutputStream().use { output ->
                val buffer = ByteArray(BUFFER_SIZE)
                while (true) {
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                    splitWritten += read
                    pushed += read
                    if (pushed - lastReported >= PROGRESS_STEP) {
                        lastReported = pushed
                        onProgress(
                            (pushed.toFloat() / estimatedTotal).coerceIn(0f, 1f),
                            "推送 ${split.fileName}  ${humanBytes(pushed)} / ${humanBytes(estimatedTotal)}",
                        )
                    }
                }
            }
            if (splitWritten <= 0L) {
                throw InstallException("分片 ${split.fileName} 写入字节数为 0，可能已损坏")
            }
            onLog("已推送 ${split.fileName}（${humanBytes(splitWritten)}）")
            return remote.absolutePath to splitWritten
        }

        if (info.isSingleApk) {
            val single = selectedSplits.first()
            archive.inputStream().use { input ->
                staged += copyStream(input, single, 0)
            }
        } else {
            ZipFile(archive).use { zip ->
                for ((index, split) in selectedSplits.withIndex()) {
                    val entry = zip.getEntry(split.entryName)
                        ?: throw InstallException("压缩包内缺少分片 ${split.entryName}")
                    zip.getInputStream(entry).use { input ->
                        staged += copyStream(input, split, index)
                    }
                }
            }
        }

        onProgress(1f, "分片推送完成，共 ${humanBytes(pushed)}")
        return staged
    }

    private suspend fun createSession(
        totalSize: Long,
        options: InstallOptions,
        onLog: (String) -> Unit,
    ): Int {
        val useBypass = options.bypassLowTargetSdk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
        var result = runShell(buildCreateArgs(totalSize, options, includeBypass = useBypass), 180_000)

        // Fallback if a custom ROM rejects --bypass-low-target-sdk-block
        if (!result.succeededWithSuccess && useBypass && result.combined.contains("bypass-low-target-sdk-block", ignoreCase = true)) {
            onLog("当前系统不支持 --bypass-low-target-sdk-block，自动回退重试…")
            result = runShell(buildCreateArgs(totalSize, options, includeBypass = false), 180_000)
        }

        if (!result.succeededWithSuccess) {
            throw InstallException("创建安装会话失败", result.detail())
        }
        val session = SESSION_REGEX.find(result.combined)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw InstallException("无法解析安装会话 ID", result.detail())
        onLog("已创建安装会话 $session")
        return session
    }

    private fun buildCreateArgs(
        totalSize: Long,
        options: InstallOptions,
        includeBypass: Boolean,
    ): List<String> = buildList {
        add("pm")
        add("install-create")
        add("--user")
        add("current")
        add("-S")
        add(totalSize.toString())
        if (options.replace) add("-r")
        if (options.allowDowngrade) add("-d")
        if (options.grantPermissions) add("-g")
        if (options.spoofPlayStore) {
            add("-i")
            add(PLAY_STORE_PACKAGE)
        }
        if (includeBypass) {
            add("--bypass-low-target-sdk-block")
        }
    }

    private suspend fun installObbs(
        info: BundleInfo,
        archive: File,
        packageName: String,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
    ): Int {
        val userId = resolveCurrentUserId()
        val primaryDir = "/storage/emulated/$userId/Android/obb/$packageName"
        val fallbackDir = "/sdcard/Android/obb/$packageName"
        val targetDir = if (Privilege.file(primaryDir).let { it.mkdirs() || it.isDirectory() }) {
            primaryDir
        } else if (Privilege.file(fallbackDir).let { it.mkdirs() || it.isDirectory() }) {
            fallbackDir
        } else {
            onLog("无法创建 OBB 目录 $primaryDir，已跳过")
            return 0
        }

        val target = Privilege.file(targetDir)
        var installed = 0
        ZipFile(archive).use { zip ->
            for ((index, obb) in info.obbs.withIndex()) {
                val entry = zip.getEntry(obb.entryName) ?: continue
                onProgress(
                    (index + 1).toFloat() / info.obbs.size,
                    "写入 OBB ${obb.fileName}",
                )
                var written = 0L
                zip.getInputStream(entry).use { input ->
                    target.resolve(obb.fileName).openOutputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                        }
                    }
                }
                installed++
                onLog("已写入 OBB ${obb.fileName}（${humanBytes(written)}）")
            }
        }

        if (installed > 0) {
            fixObbPermissions(targetDir, packageName, userId, onLog)
        }
        return installed
    }

    private suspend fun resolveCurrentUserId(): Int {
        val result = runCatching { runShell(listOf("am", "get-current-user"), 15_000) }.getOrNull()
        return result?.stdout?.trim()?.toIntOrNull() ?: 0
    }

    private suspend fun fixObbPermissions(
        obbDir: String,
        packageName: String,
        userId: Int,
        onLog: (String) -> Unit,
    ) {
        val dataDir = "/data/user/$userId/$packageName"
        val statResult = runCatching { runShell(listOf("stat", "-c", "%u:%g", dataDir), 15_000) }.getOrNull()
        val uidGid = statResult?.stdout?.trim()?.takeIf { it.matches(UID_GID_REGEX) }

        val chmodDir = runCatching { runShell(listOf("chmod", "0771", obbDir), 15_000) }.getOrNull()
        runCatching {
            runShell(
                listOf("sh", "-c", "chmod 0660 ${quote(obbDir)}/*.obb 2>/dev/null || true"),
                15_000,
            )
        }
        if (uidGid != null) {
            val uid = uidGid.substringBefore(':')
            val chown = runCatching {
                runShell(listOf("chown", "-R", "$uid:ext_obb_rw", obbDir), 15_000)
            }.getOrNull()
            if (chown == null || !chown.succeeded) {
                runCatching { runShell(listOf("chown", "-R", uidGid, obbDir), 15_000) }
            }
        }
        runCatching { runShell(listOf("restorecon", "-R", obbDir), 15_000) }

        if (chmodDir?.succeeded == true) {
            onLog("已修正 OBB 目录权限（$obbDir）")
        }
    }

    private suspend fun runShell(arguments: List<String>, timeoutMillis: Long): CommandResult {
        val line = arguments.joinToString(" ") { quote(it) }
        val process = Privilege.startCommand(
            PrivilegeCommand(listOf("/system/bin/sh", "-c", line)),
            timeoutMillis,
        )
        return process.use {
            val result = it.awaitResult()
            CommandResult(
                exitCode = result.exitCode,
                stdout = result.stdout.toString(Charsets.UTF_8),
                stderr = result.stderr.toString(Charsets.UTF_8),
            )
        }
    }

    private fun quote(value: String): String =
        if (value.matches(SAFE_ARG)) value else "'" + value.replace("'", "'\\''") + "'"

    private data class CommandResult(val exitCode: Int, val stdout: String, val stderr: String) {
        val combined: String get() = listOf(stdout, stderr).filter { it.isNotBlank() }.joinToString("\n")
        val succeeded: Boolean
            get() = exitCode == 0 &&
                !combined.contains("Failure", ignoreCase = true) &&
                !combined.contains("INSTALL_FAILED")
        val succeededWithSuccess: Boolean
            get() = succeeded && combined.contains("Success", ignoreCase = true)
        fun lastLine(): String = combined.lineSequence().lastOrNull { it.isNotBlank() } ?: "exit=$exitCode"
        fun detail(): String = combined.trim().ifBlank { "exit=$exitCode" }
    }

    companion object {
        private const val STAGING_ROOT = "/data/local/tmp/apks_installer"
        private const val PLAY_STORE_PACKAGE = "com.android.vending"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP = 512L * 1024
        private val SESSION_REGEX = Regex("""\[(\d+)]""")
        private val SAFE_ARG = Regex("[A-Za-z0-9_./:=@%+,^-]+")
        private val UID_GID_REGEX = Regex("""^\d+:\d+$""")

        fun humanBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return "%.1f KB".format(Locale.ROOT, kb)
            val mb = kb / 1024.0
            if (mb < 1024) return "%.1f MB".format(Locale.ROOT, mb)
            return "%.2f GB".format(Locale.ROOT, mb / 1024.0)
        }
    }
}
