package com.yg.apksinstaller.archive

import android.content.Context
import android.net.Uri
import android.os.Build
import android.provider.OpenableColumns
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipInputStream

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
        val target = File(directory, "${System.currentTimeMillis()}_${sanitizeFileName(displayName)}")
        try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                target.outputStream().use { output ->
                    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                    var copied = 0L
                    while (true) {
                        val read = input.read(buffer)
                        if (read < 0) break
                        copied += read
                        if (copied > MAX_ARCHIVE_BYTES) {
                            throw IOException("安装包超过 ${MAX_ARCHIVE_BYTES / (1024 * 1024 * 1024)} GB 限制")
                        }
                        output.write(buffer, 0, read)
                    }
                }
            } ?: throw IOException("无法读取所选文件：$uri")
        } catch (error: Throwable) {
            target.delete()
            throw error
        }
        return target
    }

    fun detectFormat(displayName: String): BundleFormat =
        when (displayName.substringAfterLast('.', "").lowercase(Locale.ROOT)) {
            "apks" -> BundleFormat.APKS
            "apkm" -> BundleFormat.APKM
            "xapk" -> BundleFormat.XAPK
            "apk" -> BundleFormat.APK
            else -> BundleFormat.ZIP
        }

    fun inspect(archive: File, displayName: String): BundleInfo {
        validateArchiveSize(archive)
        val format = detectFormat(displayName)
        ZipFile(archive).use { zip ->
            validateZipEntries(zip)
            if (isStandaloneApk(zip, format)) {
                return inspectSingleApk(archive, zip, displayName)
            }

            val bundleMeta = readBundleMetadata(zip)
            val allApkEntries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .filter { it.name.lowercase(Locale.ROOT).endsWith(".apk") }
                .filterNot { it.name.startsWith("__MACOSX/") }
                .filterNot { it.name.startsWith("META-INF/") }
                .toList()

            // If XAPK manifest.json explicitly lists split_apks, prefer those entries (if all exist)
            val apkEntries = if (bundleMeta?.declaredApkFiles?.isNotEmpty() == true) {
                val declared = bundleMeta.declaredApkFiles
                val matched = allApkEntries.filter { entry ->
                    entry.name in declared || entry.name.substringAfterLast('/') in declared
                }
                matched.ifEmpty { allApkEntries }
            } else {
                allApkEntries
            }

            if (apkEntries.isEmpty()) {
                throw IOException("压缩包内没有找到任何 .apk 文件")
            }

            val obbEntries = zip.entries().asSequence()
                .filter { !it.isDirectory }
                .filter { it.name.lowercase(Locale.ROOT).endsWith(".obb") }
                .filterNot { it.name.startsWith("__MACOSX/") }
                .map { entry ->
                    ObbEntry(
                        entryName = entry.name,
                        size = entry.size.coerceAtLeast(0L),
                        fileName = entry.name.substringAfterLast('/'),
                    )
                }
                .toList()

            val candidates = apkEntries.map { entry ->
                val inspection = inspectNestedApk(zip, entry)
                RawSplitCandidate(
                    entryName = entry.name,
                    size = entry.size.coerceAtLeast(0L),
                    manifest = inspection.manifest,
                    nativeAbis = inspection.nativeAbis,
                )
            }

            val selection = SplitSelector.select(candidates, DeviceProfile.from(context))
            val baseSplit = selection.splits.firstOrNull { it.isBase } ?: selection.splits.first()
            val baseCandidate = candidates.firstOrNull { it.entryName == baseSplit.entryName }

            val probe = extractBaseApk(zip, baseSplit.entryName)
            val packageInfo = readPackageInfo(probe)
            val appLabel = packageInfo?.applicationInfo?.let { appInfo ->
                runCatching {
                    appInfo.sourceDir = probe.absolutePath
                    appInfo.publicSourceDir = probe.absolutePath
                    context.packageManager.getApplicationLabel(appInfo).toString()
                }.getOrNull()
            }
            probe.delete()

            val manifestMeta = baseCandidate?.manifest
            val packageName = packageInfo?.packageName
                ?: manifestMeta?.packageName
                ?: bundleMeta?.packageName
            val versionName = packageInfo?.versionName
                ?: manifestMeta?.versionName
                ?: bundleMeta?.versionName
            val versionCode = packageInfo?.let { info ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            }?.takeIf { it > 0L }
                ?: manifestMeta?.versionCode?.takeIf { it > 0L }
                ?: bundleMeta?.versionCode
                ?: 0L

            return BundleInfo(
                displayName = displayName,
                format = format,
                isSingleApk = false,
                packageName = packageName,
                versionName = versionName,
                versionCode = versionCode,
                appLabel = appLabel ?: bundleMeta?.appLabel,
                splits = selection.splits,
                obbs = obbEntries,
                warnings = selection.warnings,
            )
        }
    }

    private fun isStandaloneApk(zip: ZipFile, format: BundleFormat): Boolean {
        val hasManifest = zip.getEntry("AndroidManifest.xml") != null
        if (!hasManifest) return false
        if (format == BundleFormat.APK) return true
        // Even if renamed to .zip, if it has AndroidManifest.xml + classes.dex/resources.arsc and no bundle metadata
        val hasBundleFiles = zip.getEntry("manifest.json") != null ||
            zip.getEntry("info.json") != null ||
            zip.getEntry("toc.pb") != null
        return !hasBundleFiles && (zip.getEntry("resources.arsc") != null || zip.getEntry("classes.dex") != null)
    }

    private fun inspectSingleApk(archive: File, zip: ZipFile, displayName: String): BundleInfo {
        val manifestBytes = zip.getEntry("AndroidManifest.xml")?.let { entry ->
            zip.getInputStream(entry).use { it.readBytes() }
        }
        val parsedManifest = manifestBytes?.let(ApkManifestParser::parse)
        val nativeAbis = scanAbisInZip(zip)
        val device = DeviceProfile.from(context)
        val warnings = mutableListOf<String>()
        if (nativeAbis.isNotEmpty() && nativeAbis.none { it in device.supportedAbis }) {
            warnings += "该 APK 仅包含 ${nativeAbis.joinToString("/")} 原生库，可能与当前设备架构（${device.supportedAbis.joinToString("/")}）不兼容"
        }

        val packageInfo = readPackageInfo(archive)
        val appLabel = packageInfo?.applicationInfo?.let { appInfo ->
            runCatching {
                appInfo.sourceDir = archive.absolutePath
                appInfo.publicSourceDir = archive.absolutePath
                context.packageManager.getApplicationLabel(appInfo).toString()
            }.getOrNull()
        }

        val split = SplitEntry(
            entryName = displayName,
            size = archive.length(),
            isBase = true,
            abis = nativeAbis,
            category = SplitCategory.BASE,
            recommended = true,
            compatible = true,
            tag = if (nativeAbis.isEmpty()) "base" else nativeAbis.joinToString("/"),
        )

        return BundleInfo(
            displayName = displayName,
            format = BundleFormat.APK,
            isSingleApk = true,
            packageName = packageInfo?.packageName ?: parsedManifest?.packageName,
            versionName = packageInfo?.versionName ?: parsedManifest?.versionName,
            versionCode = packageInfo?.let { info ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) info.longVersionCode else info.versionCode.toLong()
            }?.takeIf { it > 0L } ?: parsedManifest?.versionCode ?: 0L,
            appLabel = appLabel,
            splits = listOf(split),
            obbs = emptyList(),
            warnings = warnings,
        )
    }

    private fun scanAbisInZip(zip: ZipFile): Set<String> {
        val abis = mutableSetOf<String>()
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!entry.isDirectory) {
                extractAbiFromLibPath(entry.name)?.let { abis += it }
            }
        }
        return abis
    }

    private data class NestedApkInspection(
        val manifest: ParsedApkManifest?,
        val nativeAbis: Set<String>,
    )

    private fun inspectNestedApk(zip: ZipFile, apkEntry: ZipEntry): NestedApkInspection {
        var manifest: ParsedApkManifest? = null
        val nativeAbis = mutableSetOf<String>()
        runCatching {
            ZipInputStream(BufferedInputStream(zip.getInputStream(apkEntry), DEFAULT_BUFFER_SIZE)).use { inner ->
                while (true) {
                    val entry = inner.nextEntry ?: break
                    val name = entry.name
                    if (name == "AndroidManifest.xml" && manifest == null) {
                        val bytes = readBounded(inner, MAX_MANIFEST_BYTES)
                        manifest = ApkManifestParser.parse(bytes)
                    } else if (!entry.isDirectory && name.startsWith("lib/")) {
                        extractAbiFromLibPath(name)?.let { nativeAbis += it }
                    }
                    inner.closeEntry()
                }
            }
        }
        return NestedApkInspection(manifest = manifest, nativeAbis = nativeAbis)
    }

    private fun extractAbiFromLibPath(path: String): String? {
        if (!path.startsWith("lib/") || !path.endsWith(".so")) return null
        val parts = path.split('/')
        if (parts.size < 3) return null
        return parts[1].takeIf { it.isNotBlank() }
    }

    private fun readBounded(input: ZipInputStream, maxBytes: Int): ByteArray {
        val out = ByteArrayOutputStream()
        val buf = ByteArray(8 * 1024)
        var total = 0
        while (total < maxBytes) {
            val n = input.read(buf, 0, minOf(buf.size, maxBytes - total))
            if (n < 0) break
            out.write(buf, 0, n)
            total += n
        }
        return out.toByteArray()
    }

    private fun validateArchiveSize(archive: File) {
        if (!archive.isFile || archive.length() <= 0L) {
            throw IOException("安装包为空或无法访问")
        }
        if (archive.length() > MAX_ARCHIVE_BYTES) {
            throw IOException("安装包超过 ${MAX_ARCHIVE_BYTES / (1024 * 1024 * 1024)} GB 限制")
        }
    }

    private fun validateZipEntries(zip: ZipFile) {
        var count = 0
        var declaredSize = 0L
        val entries = zip.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            count++
            if (count > MAX_ZIP_ENTRIES) {
                throw IOException("压缩包包含过多文件，已拒绝继续解析")
            }
            if (entry.size > 0L) {
                declaredSize += entry.size
                if (declaredSize > MAX_DECLARED_UNCOMPRESSED_BYTES) {
                    throw IOException("压缩包展开体积超过限制，已拒绝继续解析")
                }
            }
        }
    }

    private data class BundleMetadata(
        val packageName: String? = null,
        val appLabel: String? = null,
        val versionName: String? = null,
        val versionCode: Long = 0L,
        val declaredApkFiles: Set<String> = emptySet(),
    )

    private fun readBundleMetadata(zip: ZipFile): BundleMetadata? {
        // XAPK: manifest.json
        zip.getEntry("manifest.json")?.let { entry ->
            return runCatching {
                val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                val json = JSONObject(text)
                val declared = mutableSetOf<String>()
                json.optJSONArray("split_apks")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val file = arr.optJSONObject(i)?.optString("file")?.takeIf { it.isNotBlank() }
                        if (file != null) declared += file
                    }
                }
                BundleMetadata(
                    packageName = json.optString("package_name").takeIf { it.isNotBlank() },
                    appLabel = json.optString("name").takeIf { it.isNotBlank() },
                    versionName = json.optString("version_name").takeIf { it.isNotBlank() },
                    versionCode = json.optLong("version_code", 0L),
                    declaredApkFiles = declared,
                )
            }.getOrNull()
        }
        // APKM: info.json
        zip.getEntry("info.json")?.let { entry ->
            return runCatching {
                val text = zip.getInputStream(entry).use { it.readBytes().toString(Charsets.UTF_8) }
                val json = JSONObject(text)
                BundleMetadata(
                    packageName = json.optString("pname").takeIf { it.isNotBlank() },
                    appLabel = json.optString("app_name").takeIf { it.isNotBlank() },
                    versionName = json.optString("release_version").takeIf { it.isNotBlank() },
                    versionCode = json.optString("versioncode").toLongOrNull() ?: json.optLong("versioncode", 0L),
                )
            }.getOrNull()
        }
        return null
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
        private const val MAX_MANIFEST_BYTES = 4 * 1024 * 1024
        private const val MAX_ARCHIVE_BYTES = 4L * 1024 * 1024 * 1024
        private const val MAX_DECLARED_UNCOMPRESSED_BYTES = 16L * 1024 * 1024 * 1024
        private const val MAX_ZIP_ENTRIES = 10_000
    }
}
