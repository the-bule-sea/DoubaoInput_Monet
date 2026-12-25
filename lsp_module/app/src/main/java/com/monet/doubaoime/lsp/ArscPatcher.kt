package com.monet.doubaoime.lsp

import android.os.Build
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.charset.StandardCharsets

/**
 * 从官方豆包 APK 的 resources.arsc 构建纯净最小覆盖表：
 * - 仅保留目标 21 个 color 资源（其余全部 NO_ENTRY 回退官方原包）
 * - 额外仅保留 1 个 drawable/bg_candidate_item_highlighted (night) 条目（其余全部 NO_ENTRY）
 * - 将该深色胶囊 AXML 中的硬编码蓝色原地改为系统深色 Monet 主容器色引用，
 *   配合 ResourcesProvider.loadFromTable(pfd, assetsProvider) 从底层 C++ AssetManager2 原生生效，
 *   完全免疫 ART 方法内联与未来版本的类名/文件名混淆。
 */
object ArscPatcher {

    private const val RES_STRING_POOL_TYPE = 0x0001
    private const val RES_TABLE_PACKAGE_TYPE = 0x0200
    private const val RES_TABLE_TYPE_TYPE = 0x0201
    private const val RES_TABLE_TYPE_SPEC = 0x0202
    private const val FLAG_COMPLEX = 0x0001
    private const val TYPE_REFERENCE = 0x01
    private const val TYPE_STRING = 0x03
    private const val TYPE_INT_COLOR_ARGB8 = 0x1C
    private const val TYPE_INT_COLOR_RGB8 = 0x1D
    private const val NO_ENTRY = -1 // 0xFFFFFFFF

    // API 34+ 系统公开 Monet 颜色资源 ID
    private const val SYS_SURFACE_CONTAINER_LIGHT = 0x01060070
    private const val SYS_SURFACE_CONTAINER_DARK = 0x0106009B
    private const val SYS_SECONDARY_CONTAINER_LIGHT = 0x01060062
    private const val SYS_SECONDARY_CONTAINER_DARK = 0x0106008D
    private const val SYS_PRIMARY_LIGHT = 0x01060060
    private const val SYS_PRIMARY_DARK = 0x0106008B
    private const val SYS_PRIMARY_CONTAINER_DARK = 0x01060089

    // API 31-33 降级系统 Monet 颜色资源 ID
    private const val SYS_NEUTRAL1_50 = 0x0106001F
    private const val SYS_NEUTRAL1_900 = 0x01060028
    private const val SYS_ACCENT1_100 = 0x0106003A
    private const val SYS_ACCENT2_700 = 0x0106004D
    private const val SYS_ACCENT1_600 = 0x0106003F
    private const val SYS_ACCENT1_200 = 0x0106003B
    private const val SYS_ACCENT1_700 = 0x01060040

    private const val TARGET_DARK_DRAWABLE_NAME = "bg_candidate_item_highlighted"

    private val SURFACE_CONTAINER_COLORS = setOf(
        "system_keyboard_bk",
        "keyboard_top_start_color",
        "keyboard_top_end_color",
        "navigation_bar_normal",
        "navigation_bar_ai_writing",
        "ime_color_f2f2f2",
        "ime_color_setting_bg",
        "more_candidate_panel_bg",
        "more_candidate_content_bg"
    )

    private val SECONDARY_CONTAINER_COLORS = setOf(
        "more_candidate_delete_bg",
        "ime_word_segmentation_item_selected_bg_color"
    )

    private val PRIMARY_COLORS = setOf(
        "theme_color",
        "ime_color_primary",
        "ime_color_4f84ff",
        "common_button_bk",
        "custom_toolbar_selected_text",
        "candidate_item_text_highlighted",
        "candidate_pinyin_segment_text_highlighted",
        "ime_button_bg_style_2",
        "ime_key_blue_clickable_bg_color",
        "ime_keyboard_candidate_font_bg"
    )

    data class PatchResult(
        val arscBytes: ByteArray,
        val keptCount: Int,
        val darkCandidateDrawablePath: String?
    )

    private data class MonetTargets(
        val surfaceLight: Int,
        val surfaceDark: Int,
        val secondaryLight: Int,
        val secondaryDark: Int,
        val primaryLight: Int,
        val primaryDark: Int,
        val primaryContainerDark: Int
    )

    private fun resolveTargets(sdkInt: Int): MonetTargets {
        return if (sdkInt >= 34) {
            MonetTargets(
                surfaceLight = SYS_SURFACE_CONTAINER_LIGHT,
                surfaceDark = SYS_SURFACE_CONTAINER_DARK,
                secondaryLight = SYS_SECONDARY_CONTAINER_LIGHT,
                secondaryDark = SYS_SECONDARY_CONTAINER_DARK,
                primaryLight = SYS_PRIMARY_LIGHT,
                primaryDark = SYS_PRIMARY_DARK,
                primaryContainerDark = SYS_PRIMARY_CONTAINER_DARK
            )
        } else {
            MonetTargets(
                surfaceLight = SYS_NEUTRAL1_50,
                surfaceDark = SYS_NEUTRAL1_900,
                secondaryLight = SYS_ACCENT1_100,
                secondaryDark = SYS_ACCENT2_700,
                primaryLight = SYS_ACCENT1_600,
                primaryDark = SYS_ACCENT1_200,
                primaryContainerDark = SYS_ACCENT1_700
            )
        }
    }

    private fun readU16(buf: ByteArray, off: Int): Int {
        return (buf[off].toInt() and 0xFF) or ((buf[off + 1].toInt() and 0xFF) shl 8)
    }

    private fun readU32(buf: ByteArray, off: Int): Int {
        return (buf[off].toInt() and 0xFF) or
            ((buf[off + 1].toInt() and 0xFF) shl 8) or
            ((buf[off + 2].toInt() and 0xFF) shl 16) or
            ((buf[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun writeU32(buf: ByteArray, off: Int, value: Int) {
        buf[off] = (value and 0xFF).toByte()
        buf[off + 1] = ((value ushr 8) and 0xFF).toByte()
        buf[off + 2] = ((value ushr 16) and 0xFF).toByte()
        buf[off + 3] = ((value ushr 24) and 0xFF).toByte()
    }

    private fun parseStringPool(buf: ByteArray, base: Int): List<String> {
        val headerSize = readU16(buf, base + 2)
        val strCount = readU32(buf, base + 8)
        val flags = readU32(buf, base + 16)
        val strStart = readU32(buf, base + 20)
        val isUtf8 = (flags and (1 shl 8)) != 0
        val offsetsBase = base + headerSize
        val stringsBase = base + strStart

        val result = ArrayList<String>(strCount)
        for (i in 0 until strCount) {
            val strOff = readU32(buf, offsetsBase + i * 4)
            var p = stringsBase + strOff
            val s = try {
                if (isUtf8) {
                    val cLen = buf[p].toInt() and 0xFF
                    p += 1
                    if ((cLen and 0x80) != 0) p += 1
                    var bLen = buf[p].toInt() and 0xFF
                    p += 1
                    if ((bLen and 0x80) != 0) {
                        bLen = ((bLen and 0x7F) shl 8) or (buf[p].toInt() and 0xFF)
                        p += 1
                    }
                    String(buf, p, bLen, StandardCharsets.UTF_8)
                } else {
                    var cLen = readU16(buf, p)
                    p += 2
                    if ((cLen and 0x8000) != 0) {
                        cLen = ((cLen and 0x7FFF) shl 16) or readU16(buf, p)
                        p += 2
                    }
                    String(buf, p, cLen * 2, StandardCharsets.UTF_16LE)
                }
            } catch (_: Throwable) {
                ""
            }
            result.add(s)
        }
        return result
    }

    private fun isNightConfig(buf: ByteArray, typeChunkPos: Int): Boolean {
        val configOff = typeChunkPos + 20
        val configSize = readU32(buf, configOff)
        if (configSize < 32) return false
        val uiMode = buf[configOff + 29].toInt() and 0xFF
        return (uiMode and 0x30) == 0x20
    }

    private fun buildUtf8StringPool(strings: List<String>): ByteArray {
        if (strings.isEmpty()) {
            val bb = ByteBuffer.allocate(28).order(ByteOrder.LITTLE_ENDIAN)
            bb.putShort(RES_STRING_POOL_TYPE.toShort())
            bb.putShort(28)
            bb.putInt(28)
            bb.putInt(0)
            bb.putInt(0)
            bb.putInt(0x100)
            bb.putInt(0)
            bb.putInt(0)
            return bb.array()
        }

        val offsets = IntArray(strings.size)
        val dataOut = ByteArrayOutputStream()
        for (i in strings.indices) {
            offsets[i] = dataOut.size()
            val s = strings[i]
            val utf8 = s.toByteArray(StandardCharsets.UTF_8)
            // 仅存短路径 (e.g. "res/g-1.xml"), 长度远小于 128
            dataOut.write(s.length and 0x7F)
            dataOut.write(utf8.size and 0x7F)
            dataOut.write(utf8)
            dataOut.write(0)
        }
        val rawData = dataOut.toByteArray()
        val headerSize = 28
        val stringsStart = headerSize + strings.size * 4
        val unpaddedTotal = stringsStart + rawData.size
        val paddedTotal = (unpaddedTotal + 3) and 3.inv()

        val bb = ByteBuffer.allocate(paddedTotal).order(ByteOrder.LITTLE_ENDIAN)
        bb.putShort(RES_STRING_POOL_TYPE.toShort())
        bb.putShort(headerSize.toShort())
        bb.putInt(paddedTotal)
        bb.putInt(strings.size)
        bb.putInt(0) // styleCount
        bb.putInt(0x100) // UTF8_FLAG
        bb.putInt(stringsStart)
        bb.putInt(0) // stylesStart
        for (off in offsets) {
            bb.putInt(off)
        }
        bb.put(rawData)
        return bb.array()
    }

    /**
     * 原地修补深色候选词胶囊二进制 AXML（如 res/g-1.xml），
     * 将其中硬编码的蓝色 ARGB/RGB Res_value 改写为系统深色 Monet 主容器色引用。
     */
    fun patchDarkCandidateXml(axmlBytes: ByteArray, sdkInt: Int = Build.VERSION.SDK_INT): Pair<ByteArray, Int> {
        val out = axmlBytes.copyOf()
        val bb = ByteBuffer.wrap(out).order(ByteOrder.LITTLE_ENDIAN)
        val targetRef = resolveTargets(sdkInt).primaryContainerDark
        var replaced = 0
        var i = 0
        while (i <= out.size - 8) {
            if (readU16(out, i) == 8 && out[i + 2].toInt() == 0) {
                val dt = out[i + 3].toInt() and 0xFF
                if (dt == TYPE_INT_COLOR_ARGB8 || dt == TYPE_INT_COLOR_RGB8) {
                    val argb = readU32(out, i + 4)
                    val r = (argb ushr 16) and 0xFF
                    val b = argb and 0xFF
                    if (b > r + 40 && b > 150) {
                        bb.putShort(i, 8)
                        bb.put(i + 2, 0)
                        bb.put(i + 3, TYPE_REFERENCE.toByte())
                        bb.putInt(i + 4, targetRef)
                        replaced++
                        i += 8
                        continue
                    }
                }
            }
            i++
        }
        return out to replaced
    }

    fun buildMinimalTable(input: ByteArray, includeDarkDrawable: Boolean = true): PatchResult {
        return buildMinimalTableForSdk(input, Build.VERSION.SDK_INT, includeDarkDrawable)
    }

    /**
     * 核心纯字节实现，接收显式 sdkInt 便于在宿主或独立 JVM 测试中直接验证。
     */
    fun buildMinimalTableForSdk(
        input: ByteArray,
        sdkInt: Int,
        includeDarkDrawable: Boolean = true
    ): PatchResult {
        val targets = resolveTargets(sdkInt)
        val tableHdrSize = readU16(input, 2)
        var pos = tableHdrSize

        var globalStrings: List<String> = emptyList()
        if (pos < input.size - 8 && readU16(input, pos) == RES_STRING_POOL_TYPE) {
            globalStrings = parseStringPool(input, pos)
            pos += readU32(input, pos + 4)
        }

        val outPkgs = ByteArrayOutputStream()
        var keptTotal = 0
        var darkDrawablePath: String? = null

        while (pos < input.size - 8) {
            val ct = readU16(input, pos)
            val hs = readU16(input, pos + 2)
            val cs = readU32(input, pos + 4)

            if (ct != RES_TABLE_PACKAGE_TYPE) {
                pos += maxOf(cs, 8)
                continue
            }

            val pkgEnd = pos + cs
            val pkgHdr = input.copyOfRange(pos, pos + hs)
            val tsOff = readU32(input, pos + 268)
            val ksOff = readU32(input, pos + 276)
            val tsSize = if (tsOff > 0) readU32(input, pos + tsOff + 4) else 0
            val ksSize = if (ksOff > 0) readU32(input, pos + ksOff + 4) else 0
            val tsBytes = if (tsSize > 0) input.copyOfRange(pos + tsOff, pos + tsOff + tsSize) else ByteArray(0)
            val ksBytes = if (ksSize > 0) input.copyOfRange(pos + ksOff, pos + ksOff + ksSize) else ByteArray(0)

            val typeStrings = if (tsOff > 0) parseStringPool(input, pos + tsOff) else emptyList()
            val keyStrings = if (ksOff > 0) parseStringPool(input, pos + ksOff) else emptyList()

            val newTsOff = if (tsBytes.isNotEmpty()) pkgHdr.size else 0
            val newKsOff = if (ksBytes.isNotEmpty()) pkgHdr.size + tsBytes.size else 0
            writeU32(pkgHdr, 268, newTsOff)
            writeU32(pkgHdr, 276, newKsOff)

            val pkgBody = ByteArrayOutputStream()
            pkgBody.write(tsBytes)
            pkgBody.write(ksBytes)

            var drawableSpecBytes: ByteArray? = null
            var drawableNightChunk: ByteArray? = null

            var inner = pos + hs
            while (inner < pkgEnd - 8) {
                val ict = readU16(input, inner)
                val ihs = readU16(input, inner + 2)
                val ics = readU32(input, inner + 4)

                if (ict == RES_TABLE_TYPE_SPEC) {
                    val tidx = (input[inner + 8].toInt() and 0xFF) - 1
                    val tname = if (tidx in typeStrings.indices) typeStrings[tidx] else ""
                    if (tname == "color") {
                        pkgBody.write(input, inner, ics)
                    } else if (tname == "drawable") {
                        drawableSpecBytes = input.copyOfRange(inner, inner + ics)
                    }
                } else if (ict == RES_TABLE_TYPE_TYPE) {
                    val tidx = (input[inner + 8].toInt() and 0xFF) - 1
                    val tname = if (tidx in typeStrings.indices) typeStrings[tidx] else ""
                    val typeFlags = input[inner + 9].toInt() and 0xFF

                    if (tname == "color" && (typeFlags and 0x03) == 0) {
                        val isNight = isNightConfig(input, inner)
                        val chunk = input.copyOfRange(inner, inner + ics)
                        val bb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                        val entryCount = readU32(chunk, 12)
                        val entriesStart = readU32(chunk, 16)
                        var chunkKept = 0

                        for (i in 0 until entryCount) {
                            val slot = ihs + i * 4
                            val eo = readU32(chunk, slot)
                            if (eo == NO_ENTRY) continue

                            val ep = entriesStart + eo
                            if (ep + 16 > chunk.size) {
                                writeU32(chunk, slot, NO_ENTRY)
                                continue
                            }

                            val entrySize = readU16(chunk, ep)
                            val entryFlags = readU16(chunk, ep + 2)
                            val keyIdx = readU32(chunk, ep + 4)
                            val name = if (keyIdx in keyStrings.indices) keyStrings[keyIdx] else ""

                            val targetRef = if ((entryFlags and FLAG_COMPLEX) == 0) {
                                when (name) {
                                    in SURFACE_CONTAINER_COLORS -> if (isNight) targets.surfaceDark else targets.surfaceLight
                                    in SECONDARY_CONTAINER_COLORS -> if (isNight) targets.secondaryDark else targets.secondaryLight
                                    in PRIMARY_COLORS -> if (isNight) targets.primaryDark else targets.primaryLight
                                    else -> 0
                                }
                            } else {
                                0
                            }

                            val valPos = ep + entrySize
                            if (targetRef != 0 && valPos + 8 <= chunk.size && readU16(chunk, valPos) >= 8) {
                                bb.putShort(valPos, 8)
                                bb.put(valPos + 2, 0)
                                bb.put(valPos + 3, TYPE_REFERENCE.toByte())
                                bb.putInt(valPos + 4, targetRef)
                                chunkKept++
                            } else {
                                writeU32(chunk, slot, NO_ENTRY)
                            }
                        }

                        if (chunkKept > 0) {
                            pkgBody.write(chunk)
                            keptTotal += chunkKept
                        }
                    } else if (
                        includeDarkDrawable &&
                        tname == "drawable" &&
                        (typeFlags and 0x03) == 0 &&
                        isNightConfig(input, inner) &&
                        darkDrawablePath == null
                    ) {
                        val chunk = input.copyOfRange(inner, inner + ics)
                        val bb = ByteBuffer.wrap(chunk).order(ByteOrder.LITTLE_ENDIAN)
                        val entryCount = readU32(chunk, 12)
                        val entriesStart = readU32(chunk, 16)
                        var foundPath: String? = null

                        for (i in 0 until entryCount) {
                            val slot = ihs + i * 4
                            val eo = readU32(chunk, slot)
                            if (eo == NO_ENTRY) continue

                            val ep = entriesStart + eo
                            if (ep + 16 > chunk.size) {
                                writeU32(chunk, slot, NO_ENTRY)
                                continue
                            }

                            val entrySize = readU16(chunk, ep)
                            val entryFlags = readU16(chunk, ep + 2)
                            val keyIdx = readU32(chunk, ep + 4)
                            val name = if (keyIdx in keyStrings.indices) keyStrings[keyIdx] else ""
                            val valPos = ep + entrySize

                            if (
                                foundPath == null &&
                                (entryFlags and FLAG_COMPLEX) == 0 &&
                                name == TARGET_DARK_DRAWABLE_NAME &&
                                valPos + 8 <= chunk.size &&
                                readU16(chunk, valPos) >= 8 &&
                                (chunk[valPos + 3].toInt() and 0xFF) == TYPE_STRING
                            ) {
                                val strIdx = readU32(chunk, valPos + 4)
                                val path = if (strIdx in globalStrings.indices) globalStrings[strIdx] else null
                                if (
                                    !path.isNullOrEmpty() &&
                                    path.endsWith(".xml") &&
                                    path.length < 120 &&
                                    path.toByteArray(StandardCharsets.UTF_8).size < 128
                                ) {
                                    // 重指向最小表 Global StringPool 索引 0
                                    bb.putShort(valPos, 8)
                                    bb.put(valPos + 2, 0)
                                    bb.put(valPos + 3, TYPE_STRING.toByte())
                                    bb.putInt(valPos + 4, 0)
                                    foundPath = path
                                    continue
                                }
                            }
                            writeU32(chunk, slot, NO_ENTRY)
                        }

                        if (foundPath != null) {
                            darkDrawablePath = foundPath
                            drawableNightChunk = chunk
                            keptTotal++
                        }
                    }
                }
                inner += maxOf(ics, 8)
            }

            if (drawableSpecBytes != null && drawableNightChunk != null) {
                pkgBody.write(drawableSpecBytes)
                pkgBody.write(drawableNightChunk)
            }

            val bodyBytes = pkgBody.toByteArray()
            writeU32(pkgHdr, 4, pkgHdr.size + bodyBytes.size)
            outPkgs.write(pkgHdr)
            outPkgs.write(bodyBytes)
            pos = pkgEnd
        }

        val newGlobalPool = buildUtf8StringPool(
            if (darkDrawablePath != null) listOf(darkDrawablePath!!) else emptyList()
        )
        val finalOut = ByteArrayOutputStream()
        finalOut.write(input, 0, tableHdrSize)
        finalOut.write(newGlobalPool)
        finalOut.write(outPkgs.toByteArray())
        val bytes = finalOut.toByteArray()
        writeU32(bytes, 4, bytes.size)
        return PatchResult(bytes, keptTotal, darkDrawablePath)
    }
}
