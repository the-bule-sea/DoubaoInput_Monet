package com.monet.doubaoime.lsp

import android.app.Activity
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView

/**
 * 极简状态与实时 Monet 色卡预览界面。
 */
class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val palette = MonetPalette.from(this)
        val density = resources.displayMetrics.density
        fun dp(v: Int): Int = (v * density).toInt()

        val root = ScrollView(this).apply {
            setBackgroundColor(palette.bgLight)
        }

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(28), dp(20), dp(28))
        }

        val title = TextView(this).apply {
            text = "DoubaoIme Monet (LSPosed)"
            textSize = 22f
            setTextColor(palette.textLight)
        }
        container.addView(title)

        val info = TextView(this).apply {
            text = buildString {
                append("\n作用包名: com.bytedance.android.doubaoime\n")
                append("工作方式: 运行时读取系统动态 Monet 调色板并通过 ResourcesLoader 挂载，不改包名与官方签名\n")
                append("系统 API 级别: ${Build.VERSION.SDK_INT}\n\n")
                append("启用步骤:\n")
                append("1. 在 LSPosed 管理器中启用本模块\n")
                append("2. 作用域勾选 豆包输入法\n")
                append("3. 强行停止豆包输入法后重新调出键盘即可生效")
            }
            textSize = 14f
            setTextColor(palette.textLight)
            setPadding(0, dp(8), 0, dp(16))
        }
        container.addView(info)

        fun addSwatchSection(sectionTitle: String, items: List<Pair<String, Int>>) {
            val header = TextView(this).apply {
                text = sectionTitle
                textSize = 15f
                setTextColor(palette.primaryLight)
                setPadding(0, dp(12), 0, dp(6))
            }
            container.addView(header)

            for ((label, color) in items) {
                val row = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding(0, dp(5), 0, dp(5))
                }
                val box = View(this).apply {
                    background = GradientDrawable().apply {
                        setColor(color)
                        cornerRadius = dp(6).toFloat()
                        setStroke(1, 0x33000000)
                    }
                }
                val text = TextView(this).apply {
                    text = "  $label  (${MonetPalette.toHex8(color)})"
                    textSize = 13f
                    setTextColor(palette.textLight)
                }
                row.addView(box, LinearLayout.LayoutParams(dp(32), dp(22)))
                row.addView(text)
                container.addView(row)
            }
        }

        addSwatchSection(
            "浅色模式实时 Monet 色卡",
            listOf(
                "键盘底色 (default_bk)" to palette.bgLight,
                "字母按键 (keybutton_bk)" to palette.keyLight,
                "功能按键 (keybutton_func_bk)" to palette.funcLight,
                "主操作键 (theme_color)" to palette.actionLight,
                "强调文字 (primary)" to palette.primaryLight
            )
        )

        addSwatchSection(
            "深色模式实时 Monet 色卡",
            listOf(
                "键盘底色 (default_bk)" to palette.bgDark,
                "字母按键 (keybutton_bk)" to palette.keyDark,
                "功能按键 (keybutton_func_bk)" to palette.funcDark,
                "主操作键 (theme_color)" to palette.actionDark,
                "强调文字 (primary)" to palette.primaryDark
            )
        )

        root.addView(container)
        setContentView(root)
    }
}
