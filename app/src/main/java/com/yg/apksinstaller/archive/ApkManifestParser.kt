package com.yg.apksinstaller.archive

import java.nio.ByteBuffer
import java.nio.ByteOrder

data class ParsedApkManifest(
    val packageName: String? = null,
    val splitName: String? = null,
    val configForSplit: String? = null,
    val versionName: String? = null,
    val versionCode: Long = 0L,
    val isFeatureSplit: Boolean = false,
)

/**
 * Lightweight zero-dependency reader for Android binary XML (AndroidManifest.xml).
 * Extracts root <manifest> attributes (package, split, configForSplit, versionName, versionCode, isFeatureSplit).
 */
object ApkManifestParser {

    private const val RES_XML_TYPE = 0x0003
    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_XML_RESOURCE_MAP_TYPE = 0x0180
    private const val RES_XML_START_ELEMENT_TYPE = 0x0102

    private const val UTF8_FLAG = 1 shl 8

    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_DEC = 0x10
    private const val TYPE_INT_HEX = 0x11
    private const val TYPE_INT_BOOLEAN = 0x12

    private const val ATTR_VERSION_CODE = 0x0101021b
    private const val ATTR_VERSION_NAME = 0x0101021c
    private const val ATTR_IS_FEATURE_SPLIT = 0x0101055b
    private const val ATTR_VERSION_CODE_MAJOR = 0x01010576

    fun parse(bytes: ByteArray): ParsedApkManifest? = runCatching {
        if (bytes.size < 8) return null
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        val rootType = buf.short.toInt() and 0xFFFF
        val rootHeaderSize = buf.short.toInt() and 0xFFFF
        val rootSize = buf.int
        if (rootType != RES_XML_TYPE || rootHeaderSize < 8 || rootSize > bytes.size) return null

        var strings: List<String> = emptyList()
        var resourceIds = IntArray(0)

        var offset = rootHeaderSize
        while (offset + 8 <= rootSize) {
            val chunkType = buf.getShort(offset).toInt() and 0xFFFF
            val chunkHeaderSize = buf.getShort(offset + 2).toInt() and 0xFFFF
            val chunkSize = buf.getInt(offset + 4)
            if (chunkSize < 8 || offset + chunkSize > rootSize) break

            when (chunkType) {
                RES_STRING_POOL_TYPE -> {
                    strings = parseStringPool(buf, offset, chunkHeaderSize, chunkSize)
                }

                RES_XML_RESOURCE_MAP_TYPE -> {
                    val count = (chunkSize - chunkHeaderSize) / 4
                    if (count > 0) {
                        resourceIds = IntArray(count) { i ->
                            buf.getInt(offset + chunkHeaderSize + i * 4)
                        }
                    }
                }

                RES_XML_START_ELEMENT_TYPE -> {
                    val elem = parseStartElement(buf, offset, chunkHeaderSize, chunkSize, strings, resourceIds)
                    if (elem != null) return elem
                }
            }
            offset += chunkSize
        }
        null
    }.getOrNull()

    private fun parseStartElement(
        buf: ByteBuffer,
        chunkOffset: Int,
        chunkHeaderSize: Int,
        chunkSize: Int,
        strings: List<String>,
        resourceIds: IntArray,
    ): ParsedApkManifest? {
        val extOffset = chunkOffset + chunkHeaderSize
        if (extOffset + 20 > chunkOffset + chunkSize) return null

        val nameIdx = buf.getInt(extOffset + 4)
        val elementName = strings.getOrNull(nameIdx) ?: return null
        if (elementName != "manifest") return null

        val attrStart = buf.getShort(extOffset + 8).toInt() and 0xFFFF
        val attrSize = buf.getShort(extOffset + 10).toInt() and 0xFFFF
        val attrCount = buf.getShort(extOffset + 12).toInt() and 0xFFFF
        if (attrSize < 20) return null

        var packageName: String? = null
        var splitName: String? = null
        var configForSplit: String? = null
        var versionName: String? = null
        var versionCode = 0
        var versionCodeMajor = 0
        var isFeatureSplit = false

        val attrsBase = extOffset + attrStart
        for (i in 0 until attrCount) {
            val pos = attrsBase + i * attrSize
            if (pos + 20 > chunkOffset + chunkSize) break

            val attrNameIdx = buf.getInt(pos + 4)
            val rawValueIdx = buf.getInt(pos + 8)
            val valueType = buf.get(pos + 15).toInt() and 0xFF
            val valueData = buf.getInt(pos + 16)

            val attrName = strings.getOrNull(attrNameIdx)
            val attrResId = if (attrNameIdx in resourceIds.indices) resourceIds[attrNameIdx] else 0

            fun asString(): String? = when {
                rawValueIdx >= 0 -> strings.getOrNull(rawValueIdx)
                valueType == TYPE_STRING -> strings.getOrNull(valueData)
                else -> null
            }

            fun asInt(): Int? = when (valueType) {
                TYPE_INT_DEC, TYPE_INT_HEX -> valueData
                else -> null
            }

            fun asBoolean(): Boolean = when (valueType) {
                TYPE_INT_BOOLEAN -> valueData != 0
                else -> asString()?.equals("true", ignoreCase = true) == true
            }

            when {
                attrName == "package" -> packageName = asString()
                attrName == "split" -> splitName = asString()?.takeIf { it.isNotBlank() }
                attrName == "configForSplit" -> configForSplit = asString()?.takeIf { it.isNotBlank() }
                attrResId == ATTR_VERSION_NAME || attrName == "versionName" -> versionName = asString()
                attrResId == ATTR_VERSION_CODE || attrName == "versionCode" -> asInt()?.let { versionCode = it }
                attrResId == ATTR_VERSION_CODE_MAJOR || attrName == "versionCodeMajor" -> asInt()?.let { versionCodeMajor = it }
                attrResId == ATTR_IS_FEATURE_SPLIT || attrName == "isFeatureSplit" -> isFeatureSplit = asBoolean()
            }
        }

        val fullVersionCode = (versionCodeMajor.toLong() shl 32) or (versionCode.toLong() and 0xFFFFFFFFL)
        return ParsedApkManifest(
            packageName = packageName,
            splitName = splitName,
            configForSplit = configForSplit,
            versionName = versionName,
            versionCode = fullVersionCode,
            isFeatureSplit = isFeatureSplit,
        )
    }

    private fun parseStringPool(
        buf: ByteBuffer,
        chunkOffset: Int,
        chunkHeaderSize: Int,
        chunkSize: Int,
    ): List<String> {
        if (chunkHeaderSize < 28) return emptyList()
        val stringCount = buf.getInt(chunkOffset + 8)
        val flags = buf.getInt(chunkOffset + 16)
        val stringsStart = buf.getInt(chunkOffset + 20)
        if (stringCount <= 0 || stringCount > 200_000) return emptyList()

        val isUtf8 = (flags and UTF8_FLAG) != 0
        val offsetsBase = chunkOffset + chunkHeaderSize
        val dataBase = chunkOffset + stringsStart
        val chunkEnd = chunkOffset + chunkSize

        return List(stringCount) { index ->
            val strOffset = buf.getInt(offsetsBase + index * 4)
            val pos = dataBase + strOffset
            if (pos < dataBase || pos >= chunkEnd) {
                ""
            } else if (isUtf8) {
                readUtf8String(buf, pos, chunkEnd)
            } else {
                readUtf16String(buf, pos, chunkEnd)
            }
        }
    }

    private fun readUtf8String(buf: ByteBuffer, start: Int, limit: Int): String {
        var pos = start
        // UTF-16 length (skip)
        if (pos >= limit) return ""
        var b = buf.get(pos++).toInt() and 0xFF
        if ((b and 0x80) != 0) pos++
        // UTF-8 byte length
        if (pos >= limit) return ""
        b = buf.get(pos++).toInt() and 0xFF
        val byteLen = if ((b and 0x80) != 0) {
            if (pos >= limit) return ""
            ((b and 0x7F) shl 8) or (buf.get(pos++).toInt() and 0xFF)
        } else {
            b
        }
        val safeLen = byteLen.coerceAtMost((limit - pos).coerceAtLeast(0))
        val out = ByteArray(safeLen)
        for (i in 0 until safeLen) {
            out[i] = buf.get(pos + i)
        }
        return out.toString(Charsets.UTF_8)
    }

    private fun readUtf16String(buf: ByteBuffer, start: Int, limit: Int): String {
        var pos = start
        if (pos + 2 > limit) return ""
        val first = buf.getShort(pos).toInt() and 0xFFFF
        pos += 2
        val charLen = if ((first and 0x8000) != 0) {
            if (pos + 2 > limit) return ""
            val second = buf.getShort(pos).toInt() and 0xFFFF
            pos += 2
            ((first and 0x7FFF) shl 16) or second
        } else {
            first
        }
        val safeChars = charLen.coerceAtMost(((limit - pos) / 2).coerceAtLeast(0))
        val chars = CharArray(safeChars)
        for (i in 0 until safeChars) {
            chars[i] = (buf.getShort(pos + i * 2).toInt() and 0xFFFF).toChar()
        }
        return String(chars)
    }
}
