package com.yg.apksinstaller.archive

import java.io.File

enum class BundleFormat(val displayName: String) {
    APKS("APKS"),
    APKM("APKM"),
    XAPK("XAPK"),
    APK("APK"),
    ZIP("ZIP"),
}

enum class SplitCategory(val label: String) {
    BASE("base"),
    ABI("ABI"),
    DPI("DPI"),
    LOCALE("语言"),
    FEATURE("特性"),
    UNKNOWN("分片"),
}

data class SplitEntry(
    val entryName: String,
    val size: Long,
    val isBase: Boolean,
    val splitName: String? = null,
    val configForSplit: String? = null,
    val abis: Set<String> = emptySet(),
    val dpi: String? = null,
    val locale: String? = null,
    val category: SplitCategory = if (isBase) SplitCategory.BASE else SplitCategory.UNKNOWN,
    val recommended: Boolean = true,
    val compatible: Boolean = true,
    val tag: String? = null,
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
    val isSingleApk: Boolean = false,
    val packageName: String?,
    val versionName: String?,
    val versionCode: Long,
    val appLabel: String?,
    val splits: List<SplitEntry>,
    val obbs: List<ObbEntry>,
    val warnings: List<String> = emptyList(),
) {
    val totalApkBytes: Long get() = splits.sumOf { it.size }
    val totalObbBytes: Long get() = obbs.sumOf { it.size }
    val isMultiSplit: Boolean get() = splits.size > 1
}

data class LoadedBundle(
    val archive: File,
    val info: BundleInfo,
)
