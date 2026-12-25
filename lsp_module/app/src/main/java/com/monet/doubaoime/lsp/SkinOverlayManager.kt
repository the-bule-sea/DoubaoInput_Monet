package com.monet.doubaoime.lsp

import android.content.Context
import android.content.res.AssetFileDescriptor
import android.content.res.Resources
import android.content.res.loader.AssetsProvider
import android.content.res.loader.ResourcesLoader
import android.content.res.loader.ResourcesProvider
import android.graphics.Color
import android.os.Build
import android.os.ParcelFileDescriptor
import java.io.File
import java.util.Collections
import java.util.WeakHashMap
import java.util.regex.Pattern
import java.util.zip.ZipFile

/**
 * 通过 Android 官方 ResourcesLoader API 联合挂载：
 * 1) ArscPatcher 生成的纯净最小 resources.arsc（含 21 个 color + 1 个深色候选词胶囊 drawable）
 *    并配套单文件 AssetsProvider 提供原地 Monet 化后的深色胶囊 AXML，底层原生生效、免疫 ART 内联
 * 2) 动态生成的 C++ 皮肤 XML（保持 cls_default_bk 与 default_bk 透明以不遮挡原生顶栏/候选栏，功能键使用高饱和动态 Monet 色）
 */
object SkinOverlayManager {

    private const val SKIN_COLORS_REL = "assets/skin/default/values/colors.xml"
    private const val SKIN_DARK_COLORS_REL = "assets/skin/default/values/dark_colors.xml"
    private const val SKIN_STYLE_REL = "assets/skin/default/style.xml"
    private const val ARSC_ENTRY = "resources.arsc"
    private const val ARSC_CACHE_VER = "v5_minimal"

    private val COLOR_TAG_PATTERN = Pattern.compile("<color\\s+name=\"([^\"]+)\">([^<]*)</color>")

    @Volatile
    private var origColorsXml: String? = null

    @Volatile
    private var origDarkColorsXml: String? = null

    @Volatile
    private var origStyleXml: String? = null

    @Volatile
    private var lastSignature: Int = 0

    @Volatile
    private var tableProvider: ResourcesProvider? = null

    @Volatile
    private var skinDirProvider: ResourcesProvider? = null

    @Volatile
    private var sharedLoader: ResourcesLoader? = null

    private val mountedResources: MutableSet<Resources> =
        Collections.newSetFromMap(WeakHashMap())

    /**
     * 确保当前 Context.resources 已挂载最新的最小 ARSC + C++ 皮肤双 Provider。
     * 返回 true 表示调色板或皮肤目录本次刚发生更新。
     */
    @Synchronized
    fun ensureMounted(context: Context): Boolean {
        val sourceDir = context.applicationInfo.sourceDir
        if (origColorsXml == null || origDarkColorsXml == null || origStyleXml == null) {
            cacheOriginalsFromApk(sourceDir)
        }
        val rawLight = origColorsXml ?: return false
        val rawDark = origDarkColorsXml ?: return false
        val rawStyle = origStyleXml ?: return false

        try {
            ensureTableProvider(context, sourceDir)
        } catch (_: Throwable) {
            // tableProvider 降级时不阻塞皮肤目录挂载，避免导致宿主崩溃
        }

        val palette = MonetPalette.from(context)
        val sig = palette.signature()
        val skinChanged = (skinDirProvider == null || sig != lastSignature)

        if (skinChanged) {
            val skinRoot = File(context.cacheDir, "doubao_monet_skin")
            val valuesDir = File(skinRoot, "assets/skin/default/values")
            val skinDir = File(skinRoot, "assets/skin/default")
            valuesDir.mkdirs()

            writeAtomic(File(valuesDir, "colors.xml"), patchColorsXml(rawLight, buildLightColorMap(palette)))
            writeAtomic(File(valuesDir, "dark_colors.xml"), patchColorsXml(rawDark, buildDarkColorMap(palette)))
            writeAtomic(File(skinDir, "style.xml"), patchStyleXml(rawStyle))

            val oldSkin = skinDirProvider
            val newSkin = ResourcesProvider.loadFromDirectory(skinRoot.absolutePath, null)

            val loader = sharedLoader ?: ResourcesLoader().also { sharedLoader = it }
            val providers = ArrayList<ResourcesProvider>(2)
            tableProvider?.let { providers.add(it) }
            providers.add(newSkin)
            loader.setProviders(providers)

            skinDirProvider = newSkin
            lastSignature = sig

            if (oldSkin != null) {
                try {
                    oldSkin.close()
                } catch (_: Throwable) {
                }
            }
        }

        val loader = sharedLoader ?: return skinChanged
        val res = context.resources
        if (!mountedResources.contains(res)) {
            res.addLoaders(loader)
            mountedResources.add(res)
        }
        return skinChanged
    }

    private fun ensureTableProvider(context: Context, sourceDir: String) {
        if (tableProvider != null) return
        val apkFile = File(sourceDir)
        val arscDir = File(context.cacheDir, "doubao_monet_arsc").apply { mkdirs() }
        val arscFile = File(arscDir, "resources.arsc")
        val drawableFile = File(arscDir, "bg_cand_night.xml")
        val drawablePathFile = File(arscDir, "drawable_path.txt")
        val stampFile = File(arscDir, "stamp.txt")
        val expectedStamp = "${apkFile.length()}_${apkFile.lastModified()}_${Build.VERSION.SDK_INT}_$ARSC_CACHE_VER"

        val needRebuild = !arscFile.isFile() ||
            !stampFile.isFile() ||
            (drawablePathFile.isFile() && !drawableFile.isFile()) ||
            runCatching { stampFile.readText(Charsets.UTF_8) }.getOrNull() != expectedStamp

        if (needRebuild) {
            ZipFile(apkFile).use { zip ->
                val arscEntry = zip.getEntry(ARSC_ENTRY) ?: return
                val rawArsc = zip.getInputStream(arscEntry).use { it.readBytes() }
                val res = ArscPatcher.buildMinimalTable(rawArsc, includeDarkDrawable = true)
                // 安全守卫：确认成功裁剪为仅含目标资源的最小表，绝不挂载完整原表
                if (res.keptCount <= 0 || res.arscBytes.size >= rawArsc.size) {
                    return
                }

                var validDrawablePath: String? = null
                val dPath = res.darkCandidateDrawablePath
                if (!dPath.isNullOrEmpty()) {
                    val dEntry = zip.getEntry(dPath)
                    if (dEntry != null) {
                        val rawXml = zip.getInputStream(dEntry).use { it.readBytes() }
                        val (patchedXml, replaced) = ArscPatcher.patchDarkCandidateXml(rawXml)
                        if (replaced > 0) {
                            writeBytesAtomic(drawableFile, patchedXml)
                            validDrawablePath = dPath
                        }
                    }
                }

                if (validDrawablePath != null) {
                    writeAtomic(drawablePathFile, validDrawablePath)
                    writeBytesAtomic(arscFile, res.arscBytes)
                } else {
                    // 若未成功修补胶囊 XML，绝不能留下悬空的 drawable 路径引用；自动降级生成纯 color 最小表
                    if (drawableFile.exists()) drawableFile.delete()
                    if (drawablePathFile.exists()) drawablePathFile.delete()
                    val colorOnly = if (res.darkCandidateDrawablePath != null) {
                        ArscPatcher.buildMinimalTable(rawArsc, includeDarkDrawable = false)
                    } else {
                        res
                    }
                    if (colorOnly.keptCount <= 0 || colorOnly.arscBytes.size >= rawArsc.size) {
                        return
                    }
                    writeBytesAtomic(arscFile, colorOnly.arscBytes)
                }
                writeAtomic(stampFile, expectedStamp)
            }
        }

        val patchedDrawablePath = if (drawableFile.isFile() && drawablePathFile.isFile()) {
            runCatching { drawablePathFile.readText(Charsets.UTF_8).trim() }.getOrNull()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        val assetsProvider = if (patchedDrawablePath != null) {
            object : AssetsProvider {
                override fun loadAssetFd(path: String, accessMode: Int): AssetFileDescriptor? {
                    if (path.removePrefix("/") != patchedDrawablePath) return null
                    return try {
                        val fd = ParcelFileDescriptor.open(drawableFile, ParcelFileDescriptor.MODE_READ_ONLY)
                        AssetFileDescriptor(fd, 0, drawableFile.length())
                    } catch (_: Throwable) {
                        null
                    }
                }
            }
        } else {
            null
        }

        ParcelFileDescriptor.open(arscFile, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            tableProvider = ResourcesProvider.loadFromTable(pfd, assetsProvider)
        }
    }

    private fun cacheOriginalsFromApk(sourceDir: String) {
        ZipFile(sourceDir).use { zip ->
            origColorsXml = zip.getInputStream(zip.getEntry(SKIN_COLORS_REL))
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            origDarkColorsXml = zip.getInputStream(zip.getEntry(SKIN_DARK_COLORS_REL))
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
            origStyleXml = zip.getInputStream(zip.getEntry(SKIN_STYLE_REL))
                .bufferedReader(Charsets.UTF_8).use { it.readText() }
        }
    }

    private fun writeAtomic(target: File, content: String) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeText(content, Charsets.UTF_8)
        if (!tmp.renameTo(target)) {
            target.writeText(content, Charsets.UTF_8)
            tmp.delete()
        }
    }

    private fun writeBytesAtomic(target: File, bytes: ByteArray) {
        val tmp = File(target.parentFile, "${target.name}.tmp")
        tmp.writeBytes(bytes)
        if (!tmp.renameTo(target)) {
            target.writeBytes(bytes)
            tmp.delete()
        }
    }

    private fun buildLightColorMap(p: MonetPalette): Map<String, String> {
        val keyPushed = MonetPalette.blend(p.keyLight, Color.BLACK, 0.08f)
        val actionPushed = MonetPalette.blend(p.actionLight, Color.BLACK, 0.10f)
        val floatBk = MonetPalette.blend(p.bgLight, Color.BLACK, 0.06f)

        return linkedMapOf(
            "default_bk" to "rgba(0, 0, 0, 0)",
            "keybutton_bk" to MonetPalette.toRgba(p.keyLight, 1.0f),
            "keybutton_pushed_bk" to MonetPalette.toRgba(keyPushed, 1.0f),
            "keybutton_func_bk" to MonetPalette.toRgba(p.funcLight, 1.0f),
            "keybutton_func_pushed_bk" to MonetPalette.toRgba(p.keyLight, 1.0f),
            "keybutton_func_border" to "rgba(0, 0, 0, 0)",
            "keybutton_white_shadow" to "rgba(0, 0, 0, 0.05)",
            "keybutton_gray_shadow" to "rgba(0, 0, 0, 0.05)",
            "keybutton_back" to MonetPalette.toRgba(p.funcLight, 1.0f),
            "keybutton_float_bk" to MonetPalette.toRgba(floatBk, 1.0f),
            "theme_color" to MonetPalette.toRgba(p.actionLight, 1.0f),
            "action_button_text" to MonetPalette.toRgba(p.actionTextLight, 1.0f),
            "action_button_pushedtext" to MonetPalette.toRgba(p.actionTextLight, 1.0f),
            "action_button_pushedbk" to MonetPalette.toRgba(actionPushed, 1.0f),
            "keybutton_text" to MonetPalette.toRgba(p.textLight, 1.0f),
            "keybutton_text_2" to MonetPalette.toRgba(p.textLight, 0.45f),
            "keybutton_text_3" to MonetPalette.toRgba(p.textLight, 0.45f),
            "title_text" to MonetPalette.toRgba(p.textLight, 1.0f),
            "keyboard_current_english" to MonetPalette.toHex8(p.textLight),
            "toolbar_idle_button_text" to MonetPalette.toRgba(p.textLight, 0.72f),
            "toolbar_idle_button_bk" to "rgba(0, 0, 0, 0)",
            "toolbar_custom_confirm_button_bk" to MonetPalette.toRgba(p.actionLight, 1.0f),
            "toolbar_cand_list_border" to "rgba(0, 0, 0, 0)",
            "first_cand_text_color" to MonetPalette.toRgba(p.primaryLight, 1.0f),
            "first_cand_pinyin_text_color" to MonetPalette.toRgba(p.primaryLight, 0.80f),
            "canditem_text" to MonetPalette.toRgba(p.textLight, 0.88f),
            "canditem_pushedbk" to "rgba(0, 0, 0, 0.05)",
            "canditem_selectedbk" to MonetPalette.toRgba(p.keyLight, 1.0f),
            "canditem_split" to "rgba(0, 0, 0, 0)",
            "symbol_container_bk" to "rgba(0, 0, 0, 0)",
            "number_symbollist_bk" to MonetPalette.toRgba(p.keyLight, 1.0f),
            "vertical_symbol_list_button_border" to "rgba(0, 0, 0, 0)",
            "morecands_list_bk" to "rgba(0, 0, 0, 0)",
            "morecands_backspace_bk" to MonetPalette.toRgba(p.funcLight, 1.0f),
            "morecands_filter_container_bk" to MonetPalette.toRgba(p.keyLight, 1.0f),
            "symbol_float_button_bk" to MonetPalette.toRgba(p.funcLight, 1.0f),
            "backspace_button_selectedbk" to MonetPalette.toRgba(actionPushed, 1.0f)
        )
    }

    private fun buildDarkColorMap(p: MonetPalette): Map<String, String> {
        val keyPushed = MonetPalette.blend(p.keyDark, Color.WHITE, 0.10f)
        val funcPushed = MonetPalette.blend(p.funcDark, Color.WHITE, 0.12f)
        val actionPushed = MonetPalette.blend(p.actionDark, Color.WHITE, 0.14f)
        val floatBk = MonetPalette.blend(p.bgDark, Color.WHITE, 0.08f)

        return linkedMapOf(
            "default_bk" to "rgba(0, 0, 0, 0)",
            "keybutton_bk" to MonetPalette.toRgba(p.keyDark, 1.0f),
            "keybutton_pushed_bk" to MonetPalette.toRgba(keyPushed, 1.0f),
            "keybutton_func_bk" to MonetPalette.toRgba(p.funcDark, 1.0f),
            "keybutton_func_pushed_bk" to MonetPalette.toRgba(funcPushed, 1.0f),
            "keybutton_func_border" to "rgba(0, 0, 0, 0)",
            "keybutton_white_shadow" to "rgba(0, 0, 0, 0.20)",
            "keybutton_gray_shadow" to "rgba(0, 0, 0, 0.20)",
            "keybutton_back" to MonetPalette.toRgba(p.funcDark, 1.0f),
            "keybutton_float_bk" to MonetPalette.toRgba(floatBk, 1.0f),
            "theme_color" to MonetPalette.toRgba(p.actionDark, 1.0f),
            "action_button_text" to MonetPalette.toRgba(p.actionTextDark, 1.0f),
            "action_button_pushedtext" to MonetPalette.toRgba(p.actionTextDark, 1.0f),
            "action_button_pushedbk" to MonetPalette.toRgba(actionPushed, 1.0f),
            "keybutton_text" to MonetPalette.toRgba(p.textDark, 1.0f),
            "keybutton_text_2" to MonetPalette.toRgba(p.textDark, 0.45f),
            "keybutton_text_3" to MonetPalette.toRgba(p.textDark, 0.45f),
            "title_text" to MonetPalette.toRgba(p.textDark, 1.0f),
            "keyboard_current_english" to MonetPalette.toHex8(p.textDark),
            "toolbar_idle_button_text" to MonetPalette.toRgba(p.textDark, 0.72f),
            "toolbar_idle_button_bk" to "rgba(0, 0, 0, 0)",
            "toolbar_custom_confirm_button_bk" to MonetPalette.toRgba(p.actionDark, 1.0f),
            "toolbar_cand_list_border" to "rgba(0, 0, 0, 0)",
            "first_cand_text_color" to MonetPalette.toRgba(p.primaryDark, 1.0f),
            "first_cand_pinyin_text_color" to MonetPalette.toRgba(p.primaryDark, 0.82f),
            "canditem_text" to MonetPalette.toRgba(p.textDark, 0.88f),
            "canditem_pushedbk" to "rgba(255, 255, 255, 0.08)",
            "canditem_selectedbk" to MonetPalette.toRgba(p.keyDark, 1.0f),
            "canditem_split" to "rgba(0, 0, 0, 0)",
            "symbol_container_bk" to "rgba(0, 0, 0, 0)",
            "number_symbollist_bk" to MonetPalette.toRgba(p.keyDark, 1.0f),
            "vertical_symbol_list_button_border" to "rgba(0, 0, 0, 0)",
            "morecands_list_bk" to "rgba(0, 0, 0, 0)",
            "morecands_backspace_bk" to MonetPalette.toRgba(p.funcDark, 1.0f),
            "morecands_filter_container_bk" to MonetPalette.toRgba(p.keyDark, 1.0f),
            "symbol_float_button_bk" to MonetPalette.toRgba(p.funcDark, 1.0f),
            "backspace_button_selectedbk" to MonetPalette.toRgba(actionPushed, 1.0f)
        )
    }

    private fun patchColorsXml(xmlContent: String, colorMap: Map<String, String>): String {
        val seen = HashSet<String>()
        val matcher = COLOR_TAG_PATTERN.matcher(xmlContent)
        val sb = StringBuffer(xmlContent.length + 512)
        while (matcher.find()) {
            val name = matcher.group(1) ?: ""
            seen.add(name)
            val newVal = colorMap[name]
            if (newVal != null) {
                val rep = "<color name=\"$name\">$newVal</color>"
                matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(rep))
            } else {
                matcher.appendReplacement(sb, java.util.regex.Matcher.quoteReplacement(matcher.group(0)!!))
            }
        }
        matcher.appendTail(sb)

        val missing = StringBuilder()
        for ((name, value) in colorMap) {
            if (!seen.contains(name)) {
                missing.append("    <color name=\"").append(name).append("\">").append(value).append("</color>\n")
            }
        }
        if (missing.isNotEmpty()) {
            val idx = sb.lastIndexOf("</resources>")
            if (idx >= 0) {
                sb.insert(idx, missing.toString())
            }
        }
        return sb.toString()
    }

    private fun patchStyleXml(xmlContent: String): String {
        var out = patchClassAttrs(
            xmlContent,
            "cls_bk_white_circle",
            mapOf("shadow_y_offset" to "1", "bkround" to "7")
        )
        out = patchClassAttrs(
            out,
            "cls_bk_gray_circle",
            mapOf("shadow_y_offset" to "1", "bordersize" to "0", "bkround" to "7")
        )
        out = patchClassAttrs(
            out,
            "cls_bk_theme_circle",
            mapOf("shadow_y_offset" to "1", "bkround" to "7")
        )
        return out
    }

    private fun patchClassAttrs(xml: String, className: String, attrs: Map<String, String>): String {
        val classPattern = Pattern.compile(
            "(<Class\\s+name=\"${Pattern.quote(className)}\"[^>]*?)(/>)",
            Pattern.DOTALL
        )
        val matcher = classPattern.matcher(xml)
        if (!matcher.find()) return xml
        var prefix = matcher.group(1) ?: return xml
        val suffix = matcher.group(2) ?: "/>"
        for ((attrName, attrVal) in attrs) {
            val attrPattern = Pattern.compile("(${Pattern.quote(attrName)}=\")([^\"]*)(\")")
            val am = attrPattern.matcher(prefix)
            prefix = if (am.find()) {
                am.replaceAll("$1$attrVal$3")
            } else {
                "$prefix $attrName=\"$attrVal\""
            }
        }
        return matcher.replaceFirst(java.util.regex.Matcher.quoteReplacement(prefix + suffix))
    }
}
