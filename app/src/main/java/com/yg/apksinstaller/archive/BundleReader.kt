package com.yg.apksinstaller.archive

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

class BundleReader(private val context: Context) {

    fun displayNameOf(uri: Uri): String {
        val fallback = uri.lastPathSegment?.substringAfterLast('/') ?: "bundle.apks"
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val index = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        if (index >= 0) cursor.getString(index) else null
                    } else {
                        null
                    }
                }
        }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
    }

    fun copyToCache(uri: Uri, displayName: String): File {
        val directory = File(context.cacheDir, "bundles").apply { mkdirs() }
        directory.listFiles()?.forEach { stale ->
            if (System.currentTimeMillis() - stale.lastModified() > 6 * 60 * 60 * 1000L) {
                stale.delete()
            }
        }
        val target = File(directory, sanitizeFileName(displayName))
        context.contentResolver.openInputStream(uri)?.use { input ->
            target.outputStream().use { output -> input.copyTo(output, DEFAULT_BUFFER_SIZE) }
        } ?: throw IOException("无法读取所选文件：$uri")
        return target
    }

    fun detectFormat(displayName: String): BundleFormat =
        when (displayName.substringAfterLast('.', "").lowercase()) {
            "apks" -> BundleFormat.APKS
            "apkm" -> BundleFormat.APKM
            "xapk" -> BundleFormat.XAPK
            "apk" -> BundleFormat.APK
            else -> BundleFormat.ZIP
        }

    fun inspect(archive: File, displayName: String): BundleInfo {
        val format = detectFormat(displayName)
        ZipFile(archive).use { zip ->
            val apkEntries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .filter { it.name.lowercase().endsWith(".apk") }
                .filterNot { it.name.startsWith("__MACOSX/") }
                .filterNot { it.name.startsWith("META-INF/") }
                .toList()

            if (apkEntries.isEmpty()) {
                throw IOException("压缩包内没有找到任何 .apk 文件")
            }

            val obbEntries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .filter { it.name.lowercase().endsWith(".obb") }
                .map { entry ->
                    ObbEntry(
                        entryName = entry.name,
                        size = entry.size.coerceAtLeast(0L),
                        fileName = entry.name.substringAfterLast('/'),
                    )
                }
                .toList()

            val baseEntry = pickBaseEntry(apkEntries.map { it.name })
            val splits = apkEntries
                .map { entry ->
                    SplitEntry(
                        entryName = entry.name,
                        size = entry.size.coerceAtLeast(0L),
                        isBase = entry.name == baseEntry,
                    )
                }
                .sortedWith(compareByDescending<SplitEntry> { it.isBase }.thenBy { it.entryName })

            val probe = extractBaseApk(zip, baseEntry)
            val packageInfo = readPackageInfo(probe)
            val appLabel = packageInfo?.applicationInfo?.let { appInfo ->
                runCatching {
                    appInfo.sourceDir = probe.absolutePath
                    appInfo.publicSourceDir = probe.absolutePath
                    context.packageManager.getApplicationLabel(appInfo).toString()
                }.getOrNull()
            }
            probe.delete()

            return BundleInfo(
                displayName = displayName,
                format = format,
                packageName = packageInfo?.packageName,
                versionName = packageInfo?.versionName,
                versionCode = packageInfo?.let { info ->
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
                } ?: 0L,
                appLabel = appLabel,
                splits = splits,
                obbs = obbEntries,
            )
        }
    }

    private fun pickBaseEntry(names: List<String>): String {
        names.firstOrNull { it == "base.apk" || it.endsWith("/base.apk") }?.let { return it }
        names.firstOrNull { it.substringAfterLast('/').startsWith("base", ignoreCase = true) }?.let { return it }
        if (names.size == 1) return names.first()
        names.firstOrNull { !it.substringAfterLast('/').startsWith("config.", ignoreCase = true) }
            ?.let { return it }
        return names.first()
    }

    private fun extractBaseApk(zip: ZipFile, entryName: String): File {
        val directory = File(context.cacheDir, "probe").apply { mkdirs() }
        val target = File(directory, "base-${System.nanoTime()}.apk")
        val entry = zip.getEntry(entryName) ?: throw IOException("找不到基础包 $entryName")
        zip.getInputStream(entry).use { input ->
            target.outputStream().use { output -> input.copyTo(output, DEFAULT_BUFFER_SIZE) }
        }
        return target
    }

    @Suppress("DEPRECATION")
    private fun readPackageInfo(apk: File) = runCatching {
        context.packageManager.getPackageArchiveInfo(apk.absolutePath, 0)
    }.getOrNull()

    private fun sanitizeFileName(name: String): String {
        val cleaned = name.replace(Regex("[^A-Za-z0-9._-]"), "_")
        return if (cleaned.isBlank()) "bundle-${System.currentTimeMillis()}.apks" else cleaned
    }

    companion object {
        private const val DEFAULT_BUFFER_SIZE = 64 * 1024
    }
}