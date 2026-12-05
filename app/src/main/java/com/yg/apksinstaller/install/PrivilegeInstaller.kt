package com.yg.apksinstaller.install

import android.content.Context
import com.yg.apksinstaller.archive.BundleInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import priv.kit.core.Privilege
import priv.kit.core.command.PrivilegeCommand
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class InstallException(message: String, val detail: String = "") : IOException(if (detail.isBlank()) message else "$message\n$detail")

data class InstallOptions(
    val replace: Boolean = true,
    val allowDowngrade: Boolean = false,
    val grantPermissions: Boolean = false,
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
        options: InstallOptions,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (Privilege.serverState.value == null) {
            throw InstallException("特权服务未连接，请先在“特权服务”页通过 Root / ADB 启动")
        }
        val packageName = info.packageName
            ?: throw InstallException("无法从安装包中读取应用 ID，可能是加密或损坏的包")

        val stagingDir = "${STAGING_ROOT}/${System.currentTimeMillis()}"
        val staging = Privilege.file(stagingDir)
        if (!staging.mkdirs() && !staging.isDirectory()) {
            throw InstallException("无法创建暂存目录 $stagingDir")
        }
        onLog("暂存目录：$stagingDir")

        try {
            val staged = stageSplits(info, archive, staging, onLog, onProgress)

            if (options.uninstallFirst) {
                onLog("按设置先卸载 $packageName")
                val removed = runShell(listOf("pm", "uninstall", packageName), 180_000)
                onLog(if (removed.succeeded) "已卸载旧版本" else "卸载返回：${removed.lastLine()}")
            }

            val sessionId = createSession(info, staged.sumOf { it.second }, options, onLog)
            try {
                for ((index, item) in staged.withIndex()) {
                    val (remotePath, size) = item
                    val name = remotePath.substringAfterLast('/')
                    onProgress(
                        (index + 1).toFloat() / staged.size,
                        "写入分片 ${index + 1}/${staged.size}：$name",
                    )
                    val result = runShell(
                        listOf("pm", "install-write", "-S", size.toString(), sessionId.toString(), name, remotePath),
                        600_000,
                    )
                    if (!result.succeeded) {
                        throw InstallException("写入分片 $name 失败", result.detail())
                    }
                    onLog("已写入 $name")
                }

                onLog("提交安装会话 $sessionId …")
                val commit = runShell(listOf("pm", "install-commit", sessionId.toString()), 900_000)
                if (!commit.succeeded) {
                    throw InstallException("安装提交失败", commit.detail())
                }
                onLog("安装成功：$packageName")
            } catch (error: Throwable) {
                runCatching { runShell(listOf("pm", "install-abandon", sessionId.toString()), 60_000) }
                throw error
            }

            var obbCount = 0
            if (options.installObb && info.obbs.isNotEmpty()) {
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
        staging: priv.kit.core.file.PrivilegeFile,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
    ): List<Pair<String, Long>> {
        val totalBytes = info.splits.sumOf { it.size }.coerceAtLeast(1L)
        var pushed = 0L
        var lastReported = 0L
        val staged = ArrayList<Pair<String, Long>>(info.splits.size)

        ZipFile(archive).use { zip ->
            for ((index, split) in info.splits.withIndex()) {
                val entry = zip.getEntry(split.entryName)
                    ?: throw InstallException("压缩包内缺少分片 ${split.entryName}")
                val remoteName = "%02d_%s".format(index, split.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                val remote = staging.resolve(remoteName)
                onProgress(
                    pushed.toFloat() / totalBytes,
                    "推送到设备 ${index + 1}/${info.splits.size}：${split.fileName}",
                )
                zip.getInputStream(entry).use { input ->
                    remote.openOutputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            pushed += read
                            if (pushed - lastReported >= PROGRESS_STEP) {
                                lastReported = pushed
                                onProgress(
                                    (pushed.toFloat() / totalBytes).coerceIn(0f, 1f),
                                    "推送 ${split.fileName}  ${humanBytes(pushed)} / ${humanBytes(totalBytes)}",
                                )
                            }
                        }
                    }
                }
                staged += remote.absolutePath to split.size
                onLog("已推送 ${split.fileName}（${humanBytes(split.size)}）")
            }
        }
        onProgress(1f, "分片推送完成，共 ${humanBytes(pushed)}")
        return staged
    }

    private suspend fun createSession(
        info: BundleInfo,
        totalSize: Long,
        options: InstallOptions,
        onLog: (String) -> Unit,
    ): Int {
        val arguments = buildList {
            add("pm")
            add("install-create")
            add("-S")
            add(totalSize.toString())
            if (options.replace) add("-r")
            if (options.allowDowngrade) add("-d")
            if (options.grantPermissions) add("-g")
        }

        val result = runShell(arguments, 180_000)
        if (!result.succeeded) {
            throw InstallException("创建安装会话失败", result.detail())
        }
        val session = SESSION_REGEX.find(result.combined)?.groupValues?.get(1)?.toIntOrNull()
            ?: throw InstallException("无法解析安装会话 ID", result.detail())
        onLog("已创建安装会话 $session")
        return session
    }

    private fun installObbs(
        info: BundleInfo,
        archive: File,
        packageName: String,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
    ): Int {
        val targetDir = "/sdcard/Android/obb/$packageName"
        val target = Privilege.file(targetDir)
        if (!target.mkdirs() && !target.isDirectory()) {
            onLog("无法创建 OBB 目录 $targetDir，已跳过")
            return 0
        }
        var installed = 0
        ZipFile(archive).use { zip ->
            for ((index, obb) in info.obbs.withIndex()) {
                val entry = zip.getEntry(obb.entryName) ?: continue
                onProgress(
                    (index + 1).toFloat() / info.obbs.size,
                    "写入 OBB ${obb.fileName}",
                )
                zip.getInputStream(entry).use { input ->
                    target.resolve(obb.fileName).openOutputStream().use { output ->
                        input.copyTo(output, BUFFER_SIZE)
                    }
                }
                installed++
                onLog("已写入 OBB ${obb.fileName}（${humanBytes(obb.size)}）")
            }
        }
        return installed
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
        val succeeded: Boolean get() = exitCode == 0 && !combined.contains("Failure")
        fun lastLine(): String = combined.lineSequence().lastOrNull { it.isNotBlank() } ?: "exit=$exitCode"
        fun detail(): String = combined.trim().ifBlank { "exit=$exitCode" }
    }

    companion object {
        private const val STAGING_ROOT = "/data/local/tmp/apks_installer"
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP = 512L * 1024
        private val SESSION_REGEX = Regex("""\[(\d+)]""")
        private val SAFE_ARG = Regex("[A-Za-z0-9_./:=@%+,^-]+")

        fun humanBytes(bytes: Long): String {
            if (bytes < 1024) return "$bytes B"
            val kb = bytes / 1024.0
            if (kb < 1024) return "%.1f KB".format(kb)
            val mb = kb / 1024.0
            if (mb < 1024) return "%.1f MB".format(mb)
            return "%.2f GB".format(mb / 1024.0)
        }
    }
}