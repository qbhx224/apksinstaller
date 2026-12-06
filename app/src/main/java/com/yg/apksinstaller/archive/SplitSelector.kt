package com.yg.apksinstaller.archive

import android.content.Context
import android.os.Build
import java.util.Locale
import kotlin.math.abs

data class DeviceProfile(
    val supportedAbis: List<String>,
    val densityDpi: Int,
    val languageTags: Set<String>,
) {
    companion object {
        fun from(context: Context): DeviceProfile {
            val abis = Build.SUPPORTED_ABIS.filter { it.isNotBlank() }
            val dpi = context.resources.displayMetrics.densityDpi
            val config = context.resources.configuration
            val locales = buildSet {
                val list = config.locales
                for (i in 0 until list.size()) {
                    val locale = list[i] ?: continue
                    val lang = locale.language.lowercase(Locale.ROOT)
                    if (lang.isNotBlank()) add(lang)
                    val country = locale.country.lowercase(Locale.ROOT)
                    if (lang.isNotBlank() && country.isNotBlank()) {
                        add("${lang}_${country}")
                        add("${lang}-${country}")
                    }
                }
                if (isEmpty()) {
                    val def = Locale.getDefault()
                    if (def.language.isNotBlank()) add(def.language.lowercase(Locale.ROOT))
                }
            }
            return DeviceProfile(
                supportedAbis = abis,
                densityDpi = dpi,
                languageTags = locales,
            )
        }
    }
}

data class RawSplitCandidate(
    val entryName: String,
    val size: Long,
    val manifest: ParsedApkManifest?,
    val nativeAbis: Set<String>,
)

data class SplitSelectionResult(
    val splits: List<SplitEntry>,
    val warnings: List<String>,
)

object SplitSelector {

    private val ABI_ALIASES = mapOf(
        "arm64_v8a" to "arm64-v8a",
        "arm64-v8a" to "arm64-v8a",
        "armeabi_v7a" to "armeabi-v7a",
        "armeabi-v7a" to "armeabi-v7a",
        "armeabi" to "armeabi",
        "x86_64" to "x86_64",
        "x86-64" to "x86_64",
        "x86" to "x86",
        "mips64" to "mips64",
        "mips" to "mips",
    )

    private val DPI_VALUES = mapOf(
        "ldpi" to 120,
        "mdpi" to 160,
        "tvdpi" to 213,
        "hdpi" to 240,
        "xhdpi" to 320,
        "xxhdpi" to 480,
        "xxxhdpi" to 640,
    )

    private val NON_LOCALE_CONFIG_TOKENS = setOf(
        "master", "base", "config", "split", "standalone",
        "nodpi", "anydpi", "tvdpi", "ldpi", "mdpi", "hdpi", "xhdpi", "xxhdpi", "xxxhdpi",
        "arm64", "armeabi", "v7a", "v8a", "x86", "x86_64", "mips", "mips64",
        "astc", "etc1", "etc2", "dxt1", "pvrtc", "atc", "s3tc",
        "tier1", "tier2", "tier3", "high", "medium", "low",
    )

    fun select(candidates: List<RawSplitCandidate>, device: DeviceProfile): SplitSelectionResult {
        val warnings = mutableListOf<String>()

        // 1. Handle bundletool archives containing both splits/ and standalones/
        val hasSplitsDir = candidates.any { it.entryName.startsWith("splits/", ignoreCase = true) }
        val hasStandalonesDir = candidates.any { it.entryName.startsWith("standalones/", ignoreCase = true) }
        val working = if (hasSplitsDir && hasStandalonesDir) {
            warnings += "检测到 bundletool 全量包，已忽略 standalones/ 目录，仅使用 splits/ 分片"
            candidates.filterNot { it.entryName.startsWith("standalones/", ignoreCase = true) }
        } else {
            candidates
        }

        // 2. Identify base APK reliably (prefer AXML manifest with no split attribute)
        val baseCandidate = pickBaseCandidate(working)

        // 3. Classify every candidate
        val classified = working.map { candidate ->
            val isBase = candidate.entryName == baseCandidate.entryName
            classify(candidate, isBase)
        }

        // 4. Decide recommended & compatible per configForSplit group
        val groupedByParent = classified.groupBy { it.configForSplit ?: "" }
        val recommendedEntries = mutableSetOf<String>()
        val incompatibleEntries = mutableSetOf<String>()
        val tagOverrides = mutableMapOf<String, String>()

        for ((parent, group) in groupedByParent) {
            // Base and feature/unknown splits are always recommended
            group.filter {
                it.category == SplitCategory.BASE ||
                    it.category == SplitCategory.FEATURE ||
                    it.category == SplitCategory.UNKNOWN
            }.forEach { recommendedEntries += it.entryName }

            // ABI splits: pick ONLY the single best matching ABI for this device
            val abiSplits = group.filter { it.category == SplitCategory.ABI }
            if (abiSplits.isNotEmpty()) {
                val compatibleAbis = abiSplits.mapNotNull { split ->
                    val bestRank = split.abis
                        .map { device.supportedAbis.indexOf(it) }
                        .filter { it >= 0 }
                        .minOrNull()
                    if (bestRank != null) split to bestRank else null
                }
                for (split in abiSplits) {
                    val isCompatible = split.abis.any { it in device.supportedAbis }
                    if (!isCompatible) {
                        incompatibleEntries += split.entryName
                        tagOverrides[split.entryName] = "不兼容 ${split.abis.joinToString("/")}"
                    }
                }
                val bestAbiSplit = compatibleAbis.minByOrNull { it.second }?.first
                if (bestAbiSplit != null) {
                    recommendedEntries += bestAbiSplit.entryName
                } else {
                    val scope = if (parent.isBlank()) "" else "（模块 $parent）"
                    warnings += "未找到匹配当前设备架构（${device.supportedAbis.joinToString("/")}）的 ABI 分片$scope"
                }
            }

            // DPI splits: pick the single closest DPI (preferring >= device DPI like Android)
            val dpiSplits = group.filter { it.category == SplitCategory.DPI }
            if (dpiSplits.isNotEmpty()) {
                val bestDpiSplit = dpiSplits.minWithOrNull(
                    compareBy<SplitEntry>(
                        { split ->
                            val dpiVal = DPI_VALUES[split.dpi] ?: Int.MAX_VALUE
                            if (dpiVal >= device.densityDpi) 0 else 1
                        },
                        { split ->
                            val dpiVal = DPI_VALUES[split.dpi] ?: Int.MAX_VALUE
                            abs(dpiVal - device.densityDpi)
                        },
                    ),
                )
                if (bestDpiSplit != null) {
                    recommendedEntries += bestDpiSplit.entryName
                }
            }

            // Locale splits: pick splits matching device language(s), fallback to en if none match
            val localeSplits = group.filter { it.category == SplitCategory.LOCALE }
            if (localeSplits.isNotEmpty()) {
                val matched = localeSplits.filter { split ->
                    val loc = split.locale?.lowercase(Locale.ROOT) ?: return@filter false
                    loc in device.languageTags || loc.substringBefore('_').substringBefore('-') in device.languageTags
                }
                if (matched.isNotEmpty()) {
                    matched.forEach { recommendedEntries += it.entryName }
                } else {
                    val english = localeSplits.filter {
                        val loc = it.locale?.lowercase(Locale.ROOT)
                        loc == "en" || loc?.startsWith("en_") == true || loc?.startsWith("en-") == true
                    }
                    if (english.isNotEmpty()) {
                        english.forEach { recommendedEntries += it.entryName }
                    } else {
                        // Fallback to first locale split so resources aren't completely missing
                        recommendedEntries += localeSplits.first().entryName
                    }
                }
            }
        }

        val finalSplits = classified.map { split ->
            val isRecommended = split.isBase || split.entryName in recommendedEntries
            val isCompatible = split.entryName !in incompatibleEntries
            split.copy(
                recommended = isRecommended,
                compatible = isCompatible,
                tag = tagOverrides[split.entryName] ?: split.tag,
            )
        }.sortedWith(
            compareByDescending<SplitEntry> { it.isBase }
                .thenByDescending { it.recommended }
                .thenByDescending { it.compatible }
                .thenBy { it.category.ordinal }
                .thenBy { it.entryName },
        )

        return SplitSelectionResult(splits = finalSplits, warnings = warnings)
    }

    private fun pickBaseCandidate(candidates: List<RawSplitCandidate>): RawSplitCandidate {
        if (candidates.size == 1) return candidates.first()

        // 1. Best signal: parsed AXML manifest with no `split` attribute
        val manifestBases = candidates.filter { it.manifest != null && it.manifest.splitName == null }
        if (manifestBases.size == 1) return manifestBases.first()
        if (manifestBases.size > 1) {
            manifestBases.firstOrNull { isBaseFileName(it.entryName) }?.let { return it }
            return manifestBases.maxBy { it.size }
        }

        // 2. Fallback filename heuristics
        candidates.firstOrNull { isBaseFileName(it.entryName) }?.let { return it }
        candidates.firstOrNull {
            val name = it.entryName.substringAfterLast('/').lowercase(Locale.ROOT)
            name == "base-master.apk"
        }?.let { return it }
        candidates.firstOrNull {
            val name = it.entryName.substringAfterLast('/').lowercase(Locale.ROOT)
            !name.startsWith("config.") && !name.startsWith("split_config.") && !name.startsWith("base-")
        }?.let { return it }

        return candidates.first()
    }

    private fun isBaseFileName(entryName: String): Boolean {
        val name = entryName.substringAfterLast('/').lowercase(Locale.ROOT)
        return name == "base.apk" || name == "base-master.apk"
    }

    private fun classify(candidate: RawSplitCandidate, isBase: Boolean): SplitEntry {
        val manifest = candidate.manifest
        val splitName = manifest?.splitName
        val configForSplit = manifest?.configForSplit
        val fileName = candidate.entryName.substringAfterLast('/')

        if (isBase) {
            return SplitEntry(
                entryName = candidate.entryName,
                size = candidate.size,
                isBase = true,
                splitName = null,
                configForSplit = null,
                abis = candidate.nativeAbis,
                category = SplitCategory.BASE,
                tag = "base",
            )
        }

        // Detect ABI: prefer actual lib/<abi>/ inside APK, fallback to splitName/fileName
        val detectedAbis = candidate.nativeAbis.ifEmpty { detectAbisFromName(splitName, fileName) }
        if (detectedAbis.isNotEmpty() && manifest?.isFeatureSplit != true) {
            return SplitEntry(
                entryName = candidate.entryName,
                size = candidate.size,
                isBase = false,
                splitName = splitName,
                configForSplit = configForSplit,
                abis = detectedAbis,
                category = SplitCategory.ABI,
                tag = detectedAbis.joinToString("/"),
            )
        }

        val configToken = extractConfigToken(splitName, fileName)

        // Detect DPI
        val dpi = configToken?.takeIf { it in DPI_VALUES }
        if (dpi != null) {
            return SplitEntry(
                entryName = candidate.entryName,
                size = candidate.size,
                isBase = false,
                splitName = splitName,
                configForSplit = configForSplit,
                dpi = dpi,
                category = SplitCategory.DPI,
                tag = dpi,
            )
        }

        // Detect Locale
        val locale = configToken?.takeIf { isLocaleToken(it) }
        if (locale != null) {
            return SplitEntry(
                entryName = candidate.entryName,
                size = candidate.size,
                isBase = false,
                splitName = splitName,
                configForSplit = configForSplit,
                locale = locale,
                category = SplitCategory.LOCALE,
                tag = "语言 $locale",
            )
        }

        // Feature split or generic split
        val isFeature = manifest?.isFeatureSplit == true ||
            (splitName != null && !splitName.startsWith("config.") && !splitName.contains(".config."))
        return SplitEntry(
            entryName = candidate.entryName,
            size = candidate.size,
            isBase = false,
            splitName = splitName,
            configForSplit = configForSplit,
            abis = detectedAbis,
            category = if (isFeature) SplitCategory.FEATURE else SplitCategory.UNKNOWN,
            tag = if (isFeature) "特性" else "分片",
        )
    }

    private fun detectAbisFromName(splitName: String?, fileName: String): Set<String> {
        val token = extractConfigToken(splitName, fileName)
        if (token != null) {
            ABI_ALIASES[token]?.let { return setOf(it) }
        }
        val lower = (splitName ?: fileName).lowercase(Locale.ROOT)
        val matched = mutableSetOf<String>()
        for ((alias, canonical) in ABI_ALIASES) {
            if (lower.contains(alias)) {
                matched += canonical
            }
        }
        // Avoid matching "x86" when "x86_64" matched, or "armeabi" when "armeabi-v7a" matched, or "mips" when "mips64" matched
        if ("x86_64" in matched) matched.remove("x86")
        if ("armeabi-v7a" in matched) matched.remove("armeabi")
        if ("mips64" in matched) matched.remove("mips")
        return matched
    }

    private fun extractConfigToken(splitName: String?, fileName: String): String? {
        if (!splitName.isNullOrBlank()) {
            val lower = splitName.lowercase(Locale.ROOT)
            if (lower.startsWith("config.")) return lower.removePrefix("config.")
            if (lower.contains(".config.")) return lower.substringAfterLast(".config.")
        }
        val stem = fileName.substringBeforeLast('.').lowercase(Locale.ROOT)
        return when {
            stem.startsWith("split_config.") -> stem.removePrefix("split_config.")
            stem.startsWith("config.") -> stem.removePrefix("config.")
            stem.contains(".config.") -> stem.substringAfterLast(".config.")
            stem.startsWith("base-") -> stem.removePrefix("base-")
            stem.startsWith("split_") && stem.contains("-") -> stem.substringAfterLast('-')
            else -> null
        }
    }

    private fun isLocaleToken(token: String): Boolean {
        if (token in NON_LOCALE_CONFIG_TOKENS) return false
        if (token in ABI_ALIASES) return false
        // ISO 639-1 (e.g. "zh", "en") or with region/script (e.g. "zh_cn", "pt_br", "zh_rCN", "b+zh+hans")
        return LOCALE_REGEX.matches(token)
    }

    private val LOCALE_REGEX = Regex("^[a-z]{2,3}([_-]([a-z]{2}|r[a-z]{2}|[a-z]{4}|[0-9]{3}))?$")
}
