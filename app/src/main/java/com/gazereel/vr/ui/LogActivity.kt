package com.gazereel.vr.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.gazereel.vr.R
import com.gazereel.vr.core.PoseTrace
import com.gazereel.vr.data.CrashLog
import com.gazereel.vr.data.RunLog

/**
 * 稿 R「运行日志」。
 *
 * 2.7.1-alpha11：整页按 `docs/design/phone-ui.html` 的 R 重排。之前是自写的一段
 * 等宽文本 + 四个文字按钮全塞进顶栏，和稿不是一回事：
 *
 * - 顶栏就是全站 `.nav`（高 64、左右 20、标题 26px），右侧只留「清空」一个文字动作；
 * - 正文三块：机型卡（两行）、性能框（`性能 · 最近 4 条`）、全部日志框；
 * - 「复制 / 界面快照」下沉到 `.foot` 底栏，两枚等宽 56 高按钮（ghost + 主按钮）。
 *
 * 语义没变：日志本体仍是等宽、行尾不折行（横向可拖），整段仍可长按选中复制。
 */
class LogActivity : AppCompatActivity() {

    private lateinit var body: TextView

    /** 正序原文，供「复制」用；屏幕上显示的是 [body] 里的倒序版本。 */
    private var rawLog: String = ""
    private lateinit var perf: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        // V2.5：日志页也跟着主题走，否则从琥珀主题点进日志会突然变青。
        ThemeStore.apply(this)
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(grColor(R.attr.gr_bg))
            fitsSystemWindows = true
        }

        // ── 顶栏（稿 `.nav{height:64px;padding:0 20px}`，标题 26px，右侧只有「清空」）
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(20), 0, dp(20), 0)
        }
        bar.addView(ImageButton(this).apply {
            setImageResource(R.drawable.ic_setup_back)
            setPadding(dp(12), dp(12), dp(12), dp(12))
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            contentDescription = getString(R.string.settings_back)
            background = ripple(null)
            setOnClickListener { finish() }
        }, LinearLayout.LayoutParams(dp(48), dp(48)))
        bar.addView(TextView(this).apply {
            text = getString(R.string.log_title)
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(grColor(R.attr.gr_text))
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { marginStart = dp(10) })
        bar.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f))
        // 稿 `.nav .v.a{font-size:13px;color:accent}`，可点区仍给满 48。
        bar.addView(TextView(this).apply {
            text = getString(R.string.log_clear)
            textSize = 13f
            setTextColor(grColor(R.attr.gr_accent))
            gravity = Gravity.CENTER
            minHeight = dp(48)
            minWidth = dp(48)
            setPadding(dp(10), 0, dp(10), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener {
                RunLog.clear(this@LogActivity)
                CrashLog.clear(this@LogActivity)
                refresh()
            }
        })
        root.addView(bar)
        root.addView(divider())

        // ── 正文：`.body.pad{padding:10px 20px 0}`
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(10), dp(20), 0)
        }
        column.addView(deviceCard())
        perf = monoTextView().apply {
            text = "（暂无性能记录。进入 VR 播放一段后返回查看）"
        }
        column.addView(logBox(getString(R.string.log_perf_hd), perf, grow = false))
        body = monoTextView().apply { setTextIsSelectable(true) }
        column.addView(logBox(getString(R.string.log_all_hd), body, grow = true))
        root.addView(column, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
        ))

        // ── 底栏（稿 `.foot{padding:12px 20px 22px;border-top:1px solid var(--line)}`）
        root.addView(divider())
        root.addView(LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER
            setPadding(dp(20), dp(12), dp(20), dp(22))
            addView(footButton(getString(R.string.log_copy), primary = false) { copyToClipboard() })
            addView(footButton(getString(R.string.log_snapshot), primary = true) { showSnapshot() })
        })

        setContentView(root)
        refresh()
    }

    private fun refresh() {
        val run = RunLog.read(this)
        val crash = CrashLog.read(this)
        // 2.6.0-rc5：性能行原来混在几千行 [fmt] 探测里，要翻到底才看得到，等于没做。
        // 现在把 [perf] 单独提到框里，完整日志里就不再重复贴一遍。
        val perfLines = run.lineSequence().filter { it.contains("[perf]") }.toList()
        val rest = run.lineSequence().filterNot { it.contains("[perf]") }

        // 稿 R 的性能框固定「最近 4 条」。
        perf.text = if (perfLines.isEmpty()) {
            "（暂无性能记录。进入 VR 播放一段后返回查看）"
        } else {
            perfLines.takeLast(4).joinToString("\n")
        }

        // 2.7.3：屏幕上一律**最新在上**。日志文件是 append 写的，末尾才是刚发生的事；
        // 原来原样从上往下摆，标题还写「倒着看更省事」——打开第一眼是十几小时前的旧记录，
        // 最新一条要滑到框底才看得见，跟排障要的东西正好反过来。复制仍取正序原文。
        val head = buildString {
            appendLine("— 姿态诊断（V2.24 第 0 步 · 只读）—")
            append(PoseTrace.summary())
            appendLine()
            appendLine("— 上次崩溃 —")
            appendLine(crash?.takeIf { it.isNotBlank() } ?: "（无记录）")
            appendLine()
            appendLine("— 运行日志（最新在上）—")
        }
        val tail = rest.joinToString("\n").trim()
        rawLog = head + if (tail.isNotEmpty()) tail else "（暂无记录。进入 VR 后返回查看）"
        body.text = head + if (tail.isNotEmpty()) {
            tail.lineSequence().filter { it.isNotBlank() }.toList().asReversed().joinToString("\n")
        } else {
            "（暂无记录。进入 VR 后返回查看）"
        }
    }

    /**
     * V2.50 / 01：不戴眼镜看 VR 界面。
     *
     * 用**真实的绘制代码**把九个屏画出来拼成一张长图。改版式之后点一下就能看到结果，
     * 不用再「装机 → 戴镜 → 觉得不对 → 再猜」。同时写一份 PNG 到私有目录备查。
     */
    private fun showSnapshot() {
        val bmp = runCatching { UiSnapshot.build(this) }.getOrNull()
        if (bmp == null) {
            android.widget.Toast.makeText(this, "快照生成失败，看运行日志", android.widget.Toast.LENGTH_LONG).show()
            return
        }
        UiSnapshot.save(this, bmp)

        val image = android.widget.ImageView(this).apply {
            setImageBitmap(bmp)
            adjustViewBounds = true
            scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
        }
        val scroll = ScrollView(this).apply {
            setPadding(dp(8), dp(8), dp(8), dp(8))
            addView(image)
        }
        val dialog = androidx.appcompat.app.AlertDialog
            .Builder(this, ThemeStore.dialogStyleOf(this))
            .setTitle(R.string.log_snapshot)
            .setMessage(R.string.log_snapshot_hint)
            .setView(scroll)
            .setPositiveButton(R.string.log_back, null)
            .create()
        // Material 弹层默认给紫按钮，和四支强调色都不合；显示后按当前强调色染。
        dialog.setOnShowListener {
            dialog.getButton(androidx.appcompat.app.AlertDialog.BUTTON_POSITIVE)
                ?.setTextColor(grColor(R.attr.gr_accent))
        }
        dialog.show()
    }

    private fun copyToClipboard() {
        // 复制取**正序原文**：屏幕上为了先看最新做了倒序，发出去的文本还得是时间顺序。
        val text = rawLog.ifBlank { body.text?.toString().orEmpty() }
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("GazeReel 运行日志", text))
        android.widget.Toast.makeText(this, R.string.log_copied, android.widget.Toast.LENGTH_SHORT).show()
    }

    // ── 稿 R 的零件 ────────────────────────────────────────────────

    /** 机型卡：`.grp{margin-top:4px}` + 两行 `.r{min-height:56px;padding:0 16px}`。 */
    private fun deviceCard(): LinearLayout {
        val model = "${Build.MANUFACTURER} ${Build.MODEL}".trim()
        val android = "Android ${Build.VERSION.RELEASE}"
        val abi = Build.SUPPORTED_ABIS.joinToString(", ")
        val metrics = resources.displayMetrics
        val res = "${metrics.widthPixels} × ${metrics.heightPixels}"

        return LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                cornerRadius = dp(16).toFloat()
                setColor(grColor(R.attr.gr_card))
                setStroke(dp(1).coerceAtLeast(1), grColor(R.attr.gr_border))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(4) }
            addView(kvRow(model, android))
            addView(divider())
            addView(kvRow("$abi · $res", versionName()))
        }
    }

    private fun kvRow(key: String, value: String): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(56)
            setPadding(dp(16), 0, dp(16), 0)
            addView(TextView(this@LogActivity).apply {
                text = key
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(grColor(R.attr.gr_text))
            }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(TextView(this@LogActivity).apply {
                text = value
                textSize = 12f
                setTextColor(grColor(R.attr.gr_muted))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginStart = dp(10) })
        }

    /**
     * `.logbox{background:var(--logbg);border:1px solid var(--line);border-radius:14px;padding:12px 14px}`
     *
     * grow=true 的那只吃掉剩余高度（稿里写死 238px，那是 640 稿面；真机 914dp 高，
     * 钉死会留一大片空白，改为撑满，里面自己滚）。
     */
    private fun logBox(title: String, content: TextView, grow: Boolean): LinearLayout =
        LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = GradientDrawable().apply {
                cornerRadius = dp(14).toFloat()
                setColor(grColor(R.attr.gr_field))
                setStroke(dp(1).coerceAtLeast(1), grColor(R.attr.gr_border))
            }
            addView(TextView(this@LogActivity).apply {
                text = title
                textSize = 11.5f
                letterSpacing = 0.08f
                // 「比正文弱一档」原来靠把 muted 往页底混 30% 做出来：深色下刚好，
                // 浅色下 muted 往浅底混 30% 直接掉到 2.67:1（浅色唯独这两处看不清）。
                // 混 12% 是同一档视觉重量，实测仍有 3.5:1。
                setTextColor(blend(grColor(R.attr.gr_muted), grColor(R.attr.gr_bg), 0.12f))
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = dp(8) })

            // 稿 `.ln`：2.7.3 起折行（见 [monoTextView]），不再横向滚动。
            val contentLp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT
            )
            if (grow) {
                minimumHeight = dp(238)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
                ).apply { topMargin = dp(10) }
                addView(ScrollView(this@LogActivity).apply { addView(content, contentLp) },
                    LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f
                    ))
            } else {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
                addView(content, contentLp)
            }
        }

    /** 稿 `.mono{font-size:11px;line-height:18px}`。 */
    private fun monoTextView(): TextView = TextView(this).apply {
        textSize = 11f
        typeface = Typeface.MONOSPACE
        // `.mono` 比框题亮一档（#9FB4CB vs #6F849D），按主题两色插值，换琥珀/靛蓝也成立。
        setTextColor(blend(grColor(R.attr.gr_muted), grColor(R.attr.gr_text), 0.30f))
        // 2.7.3：**日志行必须能读全**。原来照稿 `.ln{white-space:nowrap}` 做成横滑，
        // 竖屏里右边一律被裁掉、连省略号都没有——排障时最要紧的后半句正好看不见
        //（`[update] 存到 下载/GazeReel`、`https://github.com/…`、`sha=…` 全被切）。
        // 现在自动折行；URL 和路径没有空格，只能按字符断，所以直接 SIMPLE + 不连字符。
        setHorizontallyScrolling(false)
        breakStrategy = android.text.Layout.BREAK_STRATEGY_SIMPLE
        hyphenationFrequency = android.text.Layout.HYPHENATION_FREQUENCY_NONE
        applyCssLineHeight(18f)
    }

    /** 底栏按钮：`.btn{height:56px;border-radius:14px}`，ghost 只描边。 */
    private fun footButton(label: String, primary: Boolean, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = label
            textSize = 16f
            setTypeface(typeface, Typeface.BOLD)
            gravity = Gravity.CENTER
            isClickable = true
            isFocusable = true
            setTextColor(grColor(if (primary) R.attr.gr_deep else R.attr.gr_text))
            setPadding(dp(34), 0, dp(34), 0)
            background = ripple(GradientDrawable().apply {
                cornerRadius = dp(28).toFloat()
                if (primary) {
                    setColor(grColor(R.attr.gr_accent))
                } else {
                    setColor(Color.TRANSPARENT)
                    setStroke(dp(1).coerceAtLeast(1), grColor(R.attr.gr_border))
                }
            })
            // 按内容宽、居中排：`.foot{justify-content:center}` + `.foot .btn{flex:none}`。
            minWidth = dp(104)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(56)
            ).apply { marginStart = if (primary) dp(10) else 0 }
            setOnClickListener { onClick() }
        }

    /** 稿的 1px 线：密度 2.625 下按 ceil(density) 取整，避免 1px 画成 0.38dp 的虚边。 */
    private fun divider(): View = View(this).apply {
        setBackgroundColor(grColor(R.attr.gr_divider))
        val thick = Math.ceil(resources.displayMetrics.density.toDouble()).toInt()
        // 稿的行高是 border-box：`.r{min-height:56px;border-top:1px}` 的 1px 边线算在
        // 56 里面。负上边距让线压在交界处，行高不再每道线长 1.1（log 卡 1 一直 +1.1）。
        layoutParams = LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            thick
        ).apply { topMargin = -thick }
    }

    private fun ripple(content: GradientDrawable?): android.graphics.drawable.Drawable =
        RippleDrawable(ColorStateList.valueOf(0x33FFFFFF), content, null)

    /**
     * 按稿的 CSS 行高定行距：Android 的 `setLineSpacing(0, 倍率)` 乘的是字体自带行高，
     * 稿的 `line-height` 乘的是 fontSize，两者不等价。
     */
    private fun TextView.applyCssLineHeight(dp: Float) {
        val fm = paint.fontMetrics
        setLineSpacing(dp * resources.displayMetrics.density - (fm.descent - fm.ascent + fm.leading), 1f)
        includeFontPadding = false
    }

    private fun versionName(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName
    }.getOrNull().orEmpty().ifEmpty { "?" }

    /**
     * 与 SetupActivity 的取整口径保持一致（`toInt()` 截断）。
     *
     * 2.625 密度下 20dp=52.5px、12dp=31.5px，无论截断还是四舍五入都只能落在整像素，
     * 单处必然差 0.2~0.4dp，这是「稿是矢量、机侧是整像素」的物理下限，不是残差。
     * 两个口径对九屏的实测误差等价（截断 卡宽 +0.4 / 四舍五入 −0.4），但混用会让同一张卡
     * 在日志页和设置页之间横向错 1px，所以这里跟着设置页走截断。
     * 判据门槛见 output/shots/check_R.py：超过 0.5dp 才算红。
     */
    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    /** 两色线性插值：t=0 取 a，t=1 取 b。 */
    private fun blend(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt()
    )

    private fun grColor(attr: Int): Int {
        val tv = TypedValue()
        if (!theme.resolveAttribute(attr, tv, true)) return Color.WHITE
        return if (tv.resourceId != 0) {
            androidx.core.content.ContextCompat.getColor(this, tv.resourceId)
        } else {
            tv.data
        }
    }
}
