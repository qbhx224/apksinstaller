package com.yg.apksinstaller.archive

import java.io.File

enum class BundleFormat(val displayName: String) {
    APKS("APKS"),
    APKM("APKM"),
    XAPK("XAPK"),
    APK("APK"),
    ZIP("ZIP"),
}

data class SplitEntry(
    val entryName: String,
    val size: Long,
    val isBase: Boolean,
) {
    val fileName: String get() = entryName.substringAfterLast('/')
}

data class ObbEntry(
    val entryName: String,
    val size: Long,
    val fileName: String,
)

data class BundleInfo(
    val displayName: String,
    val format: BundleFormat,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long,
    val appLabel: String?,
    val splits: List<SplitEntry>,
    val obbs: List<ObbEntry>,
) {
    val totalApkBytes: Long get() = splits.sumOf { it.size }
    val totalObbBytes: Long get() = obbs.sumOf { it.size }
    val isMultiSplit: Boolean get() = splits.size > 1
}

data class LoadedBundle(
    val archive: File,
    val info: BundleInfo,
)