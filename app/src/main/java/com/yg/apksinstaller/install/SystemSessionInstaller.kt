package com.yg.apksinstaller.install

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import com.yg.apksinstaller.archive.BundleInfo
import com.yg.apksinstaller.archive.SplitEntry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.InputStream
import java.util.Locale
import java.util.zip.ZipFile

class UnknownSourcesPermissionException :
    InstallException("尚未授予“安装未知应用”权限，请在系统设置中允许后重试")

class SystemSessionInstaller(private val context: Context) {

    fun canRequestPackageInstalls(): Boolean = context.packageManager.canRequestPackageInstalls()

    suspend fun install(
        info: BundleInfo,
        archive: File,
        selectedSplits: List<SplitEntry>,
        onLog: (String) -> Unit,
        onProgress: (Float, String) -> Unit,
        onUserAction: (Intent) -> Unit,
    ): InstallOutcome = withContext(Dispatchers.IO) {
        if (!canRequestPackageInstalls()) {
            throw UnknownSourcesPermissionException()
        }
        val packageName = info.packageName
            ?: throw InstallException("无法从安装包中读取应用 ID，可能是加密或损坏的包")
        if (selectedSplits.isEmpty()) {
            throw InstallException("请至少选择一个待安装的 APK 分片")
        }
        if (!archive.exists()) {
            throw InstallException("缓存的安装包文件已不存在，请重新选择安装包")
        }

        val packageInstaller = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(packageName)
            val estimated = selectedSplits.sumOf { it.size }
            if (estimated > 0L) {
                setSize(estimated)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
            }
        }

        val sessionId = packageInstaller.createSession(params)
        onLog("已创建系统安装会话 $sessionId（免 Root / ADB 模式）")

        var committed = false
        val completion = CompletableDeferred<Pair<Int, String?>>()

        try {
            val estimatedTotal = selectedSplits.sumOf { it.size }.coerceAtLeast(1L)
            var writtenTotal = 0L
            var lastReported = 0L

            packageInstaller.openSession(sessionId).use { session ->
                fun writeSplit(input: InputStream, split: SplitEntry, index: Int) {
                    val safeName = split.fileName.replace(Regex("[^A-Za-z0-9._-]"), "_")
                    val stageName = String.format(Locale.ROOT, "%02d_%s", index, safeName)
                    val declaredSize = split.size.takeIf { it > 0L } ?: -1L
                    onProgress(
                        (writtenTotal.toFloat() / estimatedTotal).coerceIn(0f, 1f),
                        "写入分片 ${index + 1}/${selectedSplits.size}：${split.fileName}",
                    )
                    var splitWritten = 0L
                    session.openWrite(stageName, 0, declaredSize).use { out ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            val read = input.read(buffer)
                            if (read < 0) break
                            out.write(buffer, 0, read)
                            splitWritten += read
                            writtenTotal += read
                            if (writtenTotal - lastReported >= PROGRESS_STEP) {
                                lastReported = writtenTotal
                                onProgress(
                                    (writtenTotal.toFloat() / estimatedTotal).coerceIn(0f, 1f),
                                    "写入 ${split.fileName}  ${PrivilegeInstaller.humanBytes(writtenTotal)} / ${PrivilegeInstaller.humanBytes(estimatedTotal)}",
                                )
                            }
                        }
                        session.fsync(out)
                    }
                    if (splitWritten <= 0L) {
                        throw InstallException("分片 ${split.fileName} 写入字节数为 0，可能已损坏")
                    }
                    onLog("已写入 ${split.fileName}（${PrivilegeInstaller.humanBytes(splitWritten)}）")
                }

                if (info.isSingleApk) {
                    archive.inputStream().use { input ->
                        writeSplit(input, selectedSplits.first(), 0)
                    }
                } else {
                    ZipFile(archive).use { zip ->
                        for ((index, split) in selectedSplits.withIndex()) {
                            val entry = zip.getEntry(split.entryName)
                                ?: throw InstallException("压缩包内缺少分片 ${split.entryName}")
                            zip.getInputStream(entry).use { input ->
                                writeSplit(input, split, index)
                            }
                        }
                    }
                }

                SessionInstallBus.register(
                    sessionId = sessionId,
                    callbacks = SessionCallbacks(
                        onUserAction = { confirmIntent ->
                            onLog("已弹出系统安装确认界面，请点击确认…")
                            onProgress(1f, "等待用户在系统弹窗中确认安装")
                            onUserAction(confirmIntent)
                        },
                        onFinished = { status, message ->
                            completion.complete(status to message)
                        },
                    ),
                )

                val receiverIntent = Intent(context, SessionInstallReceiver::class.java)
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val pendingIntent = PendingIntent.getBroadcast(context, sessionId, receiverIntent, flags)

                onProgress(1f, "正在提交系统安装会话…")
                onLog("提交系统安装会话 $sessionId …")
                session.commit(pendingIntent.intentSender)
                committed = true
            }

            val (status, rawMessage) = completion.await()
            if (status != PackageInstaller.STATUS_SUCCESS) {
                throw InstallException(describeFailure(status), rawMessage.orEmpty())
            }
            onLog("安装成功：$packageName")
            if (info.obbs.isNotEmpty()) {
                onLog("提示：免 Root 模式未自动复制 ${info.obbs.size} 个 OBB 文件，如需写入 OBB 请连接特权服务或手动放入 Android/obb/$packageName/")
            }

            InstallOutcome(
                packageName = packageName,
                installedSplits = selectedSplits.size,
                installedObbs = 0,
            )
        } catch (error: Throwable) {
            if (!committed) {
                runCatching { packageInstaller.abandonSession(sessionId) }
            }
            throw error
        } finally {
            SessionInstallBus.unregister(sessionId)
        }
    }

    private fun describeFailure(status: Int): String = when (status) {
        PackageInstaller.STATUS_FAILURE_ABORTED -> "已取消安装"
        PackageInstaller.STATUS_FAILURE_BLOCKED -> "安装被系统拦截"
        PackageInstaller.STATUS_FAILURE_CONFLICT -> "与已安装应用冲突（签名不一致或版本降级，请先手动卸载旧版）"
        PackageInstaller.STATUS_FAILURE_INCOMPATIBLE -> "安装包与当前设备不兼容"
        PackageInstaller.STATUS_FAILURE_INVALID -> "安装包无效或已损坏"
        PackageInstaller.STATUS_FAILURE_STORAGE -> "设备存储空间不足"
        else -> "系统安装失败（code=$status）"
    }

    companion object {
        private const val BUFFER_SIZE = 64 * 1024
        private const val PROGRESS_STEP = 512L * 1024
    }
}
