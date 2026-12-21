package com.gazereel.vr.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Typeface
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import com.gazereel.vr.R
import com.gazereel.vr.core.PoseTrace
import com.gazereel.vr.data.CrashLog
import com.gazereel.vr.data.RunLog

/**
 * V2.7.4 测试版：一页能直接截图的运行日志。
 *
 * 用户不需要连电脑、不需要懂 adb——进 VR 出了问题，回到这一页截图发我，
 * 上面有时间、阶段、播放器状态和异常类型。三件事比任何描述都准：
 * 崩在哪一步、打开的是哪个文件、最后一帧之前发生了什么。
 */
class LogActivity : AppCompatActivity() {

    private lateinit var body: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        // V2.5：日志页也跟着主题走，否则从琥珀主题点进日志会突然变青。
        ThemeStore.apply(this)
        super.onCreate(savedInstanceState)

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(grColor(R.attr.gr_bg))
            fitsSystemWindows = true
        }

        // ── 顶栏：返回 / 复制 / 清空 ──────────────────────────────────
        // 稿 R 的顶栏就是全站那条 `.nav`：高 64、左起 20、标题 26px。
        // 原来是 17sp + 上下 18/10 内距（实测标题盒 24.8，比稿矮一档半）。
        val bar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(20), 0, dp(12), 0)
        }
        bar.addView(
            TextView(this).apply {
                text = getString(R.string.log_title)
                textSize = 26f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(grColor(R.attr.gr_text))
            },
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        )
        bar.addView(action(R.string.log_copy) { copyToClipboard() })
        bar.addView(action(R.string.log_snapshot) { showSnapshot() })
        bar.addView(action(R.string.log_clear) {
            RunLog.clear(this)
            CrashLog.clear(this)
            refresh()
        })
        bar.addView(action(R.string.log_back) { finish() })
        root.addView(bar)

        root.addView(
            TextView(this).apply {
                text = getString(R.string.log_hint)
                textSize = 11f
                setPadding(dp(20), 0, dp(20), dp(10))
                setTextColor(grColor(R.attr.gr_muted))
            }
        )

        body = TextView(this).apply {
            textSize = 11f
            typeface = Typeface.MONOSPACE
            setTextColor(grColor(R.attr.gr_text))
            setTextIsSelectable(true)
            setPadding(dp(20), dp(4), dp(20), dp(40))
            setLineSpacing(0f, 1.15f)
        }
        val scroll = ScrollView(this).apply {
            isFillViewport = true
            addView(body)
        }
        root.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f))

        setContentView(root)
        refresh()
    }

    private fun refresh() {
        val run = RunLog.read(this)
        val crash = CrashLog.read(this)
        // 2.6.0-rc5：性能行原来混在几千行 [fmt] 探测里，要翻到底才看得到，等于没做。
        // 现在把 [perf] 单独提到最前，完整日志里就不再重复贴一遍。
        val perf = run.lineSequence().filter { it.contains("[perf]") }.toList()
        val rest = run.lineSequence().filterNot { it.contains("[perf]") }
        body.text = buildString {
            appendLine(RunLog.deviceHeader())
            appendLine("— 性能（最近 4 条 · 每 5 秒一条：fps / 帧均 / 重绘代价 / 准星帧数）—")
            if (perf.isEmpty()) {
                appendLine("（暂无性能记录。进入 VR 播放一段后返回查看）")
            } else {
                perf.takeLast(4).forEach { appendLine(it) }
            }
            appendLine()
            appendLine("— 姿态诊断（V2.24 第 0 步 · 只读）—")
            append(PoseTrace.summary())
            appendLine()
            appendLine("— 上次崩溃 —")
            appendLine(crash?.takeIf { it.isNotBlank() } ?: "（无记录）")
            appendLine()
            appendLine("— 运行日志（新 → 旧顺序倒着看更省事）—")
            val tail = rest.joinToString("\n").trim()
            append(if (tail.isNotEmpty()) tail else "（暂无记录。进入 VR 后返回查看）")
        }
    }

    /**
     * V2.50 / 01：不戴眼镜看 VR 界面。
     *
     * 用**真实的绘制代码**把五个屏画出来拼成一张长图。改版式之后点一下就能看到结果，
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
        val text = body.text?.toString().orEmpty()
        val manager = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
        manager.setPrimaryClip(ClipData.newPlainText("GazeReel 运行日志", text))
        body.text = text // 保持内容不变，只给一条反馈
        android.widget.Toast.makeText(this, R.string.log_copied, android.widget.Toast.LENGTH_SHORT).show()
    }

    /**
     * 2026-12-03 / F4：顶栏这四个动作原来只有 35dp 高（复制/清空/返回 53×35、
     * 界面快照 79×35），低于 48dp 的可点下限，戴完纸盒回来手抖就点不中。
     * 现在统一 48×48：左右 padding 收到 10dp（文字宽度不变多少），
     * 上下不再靠 padding 撑，改用 minHeight + 居中。
     */
    private fun action(labelRes: Int, onClick: () -> Unit): TextView =
        TextView(this).apply {
            text = getString(labelRes)
            textSize = 13f
            setTextColor(grColor(R.attr.gr_accent))
            setPadding(dp(10), 0, dp(10), 0)
            gravity = Gravity.CENTER
            minWidth = dp(48)
            minHeight = dp(48)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()
}
