package com.gazereel.vr.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.PixelFormat
import android.graphics.drawable.ColorDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.graphics.Typeface
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.text.Spannable
import android.text.SpannableString
import android.text.StaticLayout
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.LinearLayout
import android.widget.EditText
import android.widget.ScrollView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.core.content.pm.PackageInfoCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.switchmaterial.SwitchMaterial
import com.gazereel.vr.R
import com.gazereel.vr.core.FisheyePreset
import com.gazereel.vr.core.SourceType
import com.gazereel.vr.data.BrowseState
import com.gazereel.vr.data.CrashLog
import com.gazereel.vr.data.CredentialStore
import com.gazereel.vr.data.DlnaScanner
import com.gazereel.vr.data.FolderBrowser
import com.gazereel.vr.data.FolderChoice
import com.gazereel.vr.data.LanScan
import com.gazereel.vr.data.LanSmbScanner
import com.gazereel.vr.data.MediaIndexer
import com.gazereel.vr.data.RunLog
import com.gazereel.vr.data.SmbCredentials
import com.gazereel.vr.data.SmbSessionPool
import com.gazereel.vr.data.SourceAddress
import com.gazereel.vr.data.parseUncFull
import com.gazereel.vr.data.db.AppDatabase
import com.gazereel.vr.data.db.SourceEntity
import com.gazereel.vr.data.decodeCredentials
import com.gazereel.vr.data.encodeCredentials
import com.gazereel.vr.databinding.ActivitySetupBinding
import com.gazereel.vr.databinding.DialogAddSourceBinding
import com.gazereel.vr.databinding.DialogEditSourceBinding
import com.gazereel.vr.databinding.DialogFolderBinding
import com.gazereel.vr.databinding.DialogSettingsBinding
import com.gazereel.vr.databinding.DialogUpdateSourceBinding
import com.gazereel.vr.databinding.ItemFolderBinding
import com.gazereel.vr.databinding.ItemScanStripBinding
import com.gazereel.vr.databinding.ItemSourceBinding
import com.gazereel.vr.input.SettingsRepository
import com.gazereel.vr.update.CheckOutcome
import com.gazereel.vr.update.Refusal
import com.gazereel.vr.update.Reasons
import com.gazereel.vr.update.UpdateClient
import com.gazereel.vr.update.UpdateGate
import com.gazereel.vr.update.UpdateInstaller
import com.gazereel.vr.update.UpdateManifest
import com.gazereel.vr.update.UpdateMirrors
import com.gazereel.vr.update.UpdateNotify
import com.gazereel.vr.update.UpdateSource
import com.gazereel.vr.update.UpdateSources
import com.gazereel.vr.update.UpdateStore
import java.io.File
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gazereel.vr.render.Environment
import kotlin.math.abs

/**
 * 戴镜前的唯一入口。
 *
 * V2.7 的判断：产品是给人用的，不是把协议矩阵摊开给用户做选择题。
 * 第一屏只留两个动作——「手机里的视频」「同一 Wi-Fi 下的设备」，都不需要输入：
 * 前者走系统视频索引（一次授权，点一下收进来），后者自动发现局域网里的媒体服务器。
 * 只有自动发现不到时，才展开「手动填地址」作为兜底；协议头、斜杠、共享名、
 * 文件夹名一律由程序补齐或由用户点选，不让用户回忆语法。
 *
 * 已添加的片库可以改名、换账号、换文件夹、重扫、删除，不需要为了改一个目录重加一遍。
 */


/** 开关整块（轨道 + 圆钮）自绘。稿：`.sw{46×27}`、`.sw::after{21×21, inset 3}`、
 *  `.sw.off{background:#33445C}` / `.sw.off::after{left:3px}`。
 *
 *  为什么不交给 SwitchCompat 自己摆：它把轨道 drawable 拉到控件宽（实测 53.3dp，
 *  thumbOffset 又是 private 改不动），圆钮位置也随之偏。这里**忽略 bounds 宽度**，
 *  永远右对齐画一张 46×27 的胶囊，圆钮按勾选态在 3dp 内缩位之间补间——
 *  控件盒子还是多宽都无所谓，画出来的就是稿的像素值。 */
private class SwitchPill(
    private val host: android.widget.CompoundButton,
    private val trackOn: Int,
    private val trackOff: Int,
    private val knobOn: Int,
    private val knobOff: Int,
    private val d: Float
) : Drawable() {
    private val trackW = (46 * d).toInt()
    private val trackH = (27 * d).toInt()
    private val knobD = (21 * d).toInt()
    private val inset = (3 * d).toInt()
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val rect = android.graphics.RectF()
    private var t = if (host.isChecked) 1f else 0f
    private var anim: android.animation.ValueAnimator? = null

    override fun isStateful(): Boolean = true

    override fun onStateChange(state: IntArray): Boolean {
        val target = if (host.isChecked) 1f else 0f
        if (target == t) return false
        anim?.cancel()
        anim = android.animation.ValueAnimator.ofFloat(t, target).apply {
            duration = 140
            addUpdateListener {
                t = it.animatedValue as Float
                invalidateSelf()
            }
            start()
        }
        return true
    }

    override fun draw(canvas: Canvas) {
        if (bounds.width() <= 0) return
        val right = bounds.right.toFloat()
        val cy = bounds.exactCenterY()
        rect.set(right - trackW, cy - trackH / 2f, right, cy + trackH / 2f)
        paint.color = blend(trackOff, trackOn, t)
        canvas.drawRoundRect(rect, trackH / 2f, trackH / 2f, paint)
        paint.color = blend(knobOff, knobOn, t)
        val travel = trackW - knobD - inset * 2
        val cx = rect.left + inset + knobD / 2f + travel * t
        canvas.drawCircle(cx, cy, knobD / 2f, paint)
    }

    private fun blend(a: Int, b: Int, f: Float): Int {
        val ar = (a shr 16) and 0xFF
        val ag = (a shr 8) and 0xFF
        val ab = a and 0xFF
        val aa = (a shr 24) and 0xFF
        val br = (b shr 16) and 0xFF
        val bg = (b shr 8) and 0xFF
        val bb = b and 0xFF
        val ba = (b shr 24) and 0xFF
        fun mix(x: Int, y: Int) = (x + (y - x) * f).toInt()
        return (mix(aa, ba) shl 24) or (mix(ar, br) shl 16) or
            (mix(ag, bg) shl 8) or mix(ab, bb)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = trackW
    override fun getIntrinsicHeight(): Int = trackH
}

/** 稿 .sw::after：27×27 的钮位里画 21 的实心圆，四周留 3dp——这样轨道 46×27 时
 *  圆钮左右各内缩 3dp，正好是稿的 inset；直接给 21×21 会被 SwitchCompat 拉成 21×27 的椭圆。 */
private class SwitchDot(
    private val color: Int,
    private val sizePx: Int,
    private val padPx: Int
) : Drawable() {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

    override fun draw(canvas: Canvas) {
        paint.color = color
        val r = (minOf(bounds.width(), bounds.height()) - padPx * 2) / 2f
        if (r <= 0f) return
        canvas.drawCircle(bounds.exactCenterX(), bounds.exactCenterY(), r, paint)
    }

    override fun setAlpha(alpha: Int) { paint.alpha = alpha }
    override fun setColorFilter(cf: ColorFilter?) { paint.colorFilter = cf }
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    override fun getIntrinsicWidth(): Int = sizePx
    override fun getIntrinsicHeight(): Int = sizePx
}

class SetupActivity : AppCompatActivity() {

    companion object {
        /**
         * 已在代码里按稿排好的字（`row()` 的行名 / 读数 / 箭头、关于页品牌行）。
         * `styleSettingsPages` 的「按原字号改排」只处理从 XML 抬过来的旧控件，
         * 遇到这些就跳过——否则 16/700 的行名会被当成旧读数压成 12。
         */
        private const val TAG_TYPED = "typed"

        /** 设置页说明行的标记：布局里 `android:tag="note"`，`foldNotes` 靠它认人。 */
        private const val NOTE_TAG = "note"

        /** 步进钮长按起跑前的等待（毫秒）。短了会误触发连发，长了像没反应。 */
        private const val STEP_HOLD_DELAY_MS = 420L

        /** 长按连发每步间隔：约 11 步/秒，读数看得清又不用一直点。 */
        private const val STEP_HOLD_INTERVAL_MS = 90L

        /** 可点件的纵向最小高度：控件尺寸不动，靠父容器转发补到 48dp（见 padTouchHeight）。 */
        private const val STEP_TOUCH_HEIGHT_DP = 48

        /** 已点开的说明行（按全文记）：换页/换主题重建后还是展开态，不让用户再点一次。 */
        private val expandedNotes = mutableSetOf<String>()

        /** 通知权限只主动问一次，拒绝后不再每次冷启动都弹。 */
        private const val KEY_NOTIF_ASKED = "notif_permission_asked"

        /**
         * 2.7.3-alpha3：用户把这些片库删光的痕迹。
         *
         * VR 侧为了「首装直接进 VR 也能看片」会自动补一条「手机里的视频」（见
         * `VrActivity` 的零片源兜底）。可用户**主动删掉最后一片库**之后，一进 VR
         * 片库就自己回来了：手机上凭空多出一行，VR 里也永远显示「未发现影片」而不是
         * 「还没有片库」。删除被悄悄撤销，是实打实的错。
         *
         * 所以删除到 0 时记一笔，补建前必须问过这笔账。
         */
        private const val KEY_SOURCES_EMPTIED = "sources_emptied"

        /** 2.4.0：从「已更新」通知进来时带这个标记，只用来在日志里对一次账。 */
        const val EXTRA_UPDATED = "just_updated"

        /** 2.4.0-alpha2：26–28 上把安装包放进公共「下载」目录用的存储权限。 */
        private const val REQUEST_LEGACY_STORAGE = 61

        /** 2.4.0-alpha3：从「待安装」通知进来时带这个标记，落地即重新提交安装。 */
        const val EXTRA_INSTALL_NOW = "install_now"

        /**
         * 打开中的设置弹层。
         *
         * 2.7.0-rc6 起换主题**不再重建 Activity**：颜色是 `?attr` 在 inflate 时解析的，
         * 重建必然走「窗口销毁 → 新窗口首帧」，中间那一帧只剩底页，用户看到就是闪一下。
         * 现在的做法是就地 `setTheme` + 重新 inflate 本页 + 重开弹层，全程同一个窗口。
         */
        /** 外观在 `buildSettingsNav` 的 groups 里排第一。 */
        private const val SETTINGS_PAGE_APPEARANCE = 0
    private const val SETTINGS_PAGE_UPDATE = 5
    private const val SETTINGS_PAGE_ABOUT = 6

        /**
         * 2.9.10：跟随系统亮度时「App 亮度」滑块的压暗系数。
         *
         * 只压不隐藏：滑块位置仍要能看出「关掉跟随会从哪一档开始」，藏起来等于把起点也一起藏了。
         */
        private const val DISABLED_ALPHA = 0.38f
    }

    private enum class Status { IDLE, BUSY, OK, ERR }

    /**
     * 2.4.0：更新条的状态机。一行控件走完四段，不在中途换按钮——
     * 用户不需要理解「先点到检查、再点到下载、再点到安装」，只需要点同一个地方。
     */
    /**
     * OLDER / OLDER_SAVED 是「这条线的最新版比本机旧」的两步：
     * OLDER 可以点「下载」把包取到「下载/GazeReel」，OLDERS_SAVED 是取到了，
     * 剩下的路只有「卸载本应用 → 手动装那份包」——系统不给覆盖降级，这是唯一出口。
     */
    private enum class UpdateState {
        IDLE, CHECKING, AVAILABLE, OLDER, OLDER_SAVED, DOWNLOADING, READY, INSTALLING, LATEST, ERROR
    }

    private lateinit var binding: ActivitySetupBinding
    /** 当前打开的设置弹层：换主题时就地重开，不重建 Activity。 */
    private var settingsDialog: AlertDialog? = null
    /**
     * 2.9.11：设置页开着期间订阅系统音量变化的那个监听器。
     *
     * 存成字段是为了在弹层收掉时注销 —— 弹层是就地重开的（换主题会再建一个），
     * 每个都留一个 ContentObserver 会越积越多，页面关了还在回调。
     */
    private var settingsVolumeWatch: com.gazereel.vr.player.SystemVolume? = null

    /**
     * 2.10.6：设置页「亮度跟随环境光」那行值文本的刷新器。
     *
     * 用户点了那行会离开 App 去系统页授权，回来必须由 `onResume` 立刻改写「已允许」，
     * 否则他看到的还是「去允许」，会以为白点了一次。对话框关掉时置空。
     */
    private var settingsRenderLumAuto: (() -> Unit)? = null
    private val pool = SmbSessionPool()
    private lateinit var credentials: CredentialStore
    private lateinit var indexer: MediaIndexer
    private lateinit var browser: FolderBrowser
    private lateinit var database: AppDatabase

    /** 2.4.0：更新通道。 */
    private lateinit var updateSource: UpdateSource
    private var updateState = UpdateState.IDLE
    private var offeredUpdate: UpdateManifest? = null
    private var updateDetailText = ""
    private var updateChipText = ""
    private var updatePercent = -1
    private var updateJob: Job? = null

    /**
     * 3.0.2 / 稿 W：下载进度**长在原来那行里**，不弹新窗口。
     *
     * 之前下载中整页只换了 chip 与一行字（「下载中 62% / 33.4 MB」），
     * 用户看到的是一个百分比在跳，既不知道还剩多少字节，也不知道这条会不会停。
     * 稿 W 把「已下 / 总量 + 百分比 + 轨道」摆成同一行，并把主句改成「正在下载 X」。
     */
    private var updateDoneBytes = 0L
    private var updateTotalBytes = 0L
    private var settingsUpdateTitle: TextView? = null
    private var settingsUpdateProgress: LinearLayout? = null
    private var settingsUpdateProgressLeft: TextView? = null
    private var settingsUpdateProgressRight: TextView? = null
    private var settingsUpdateProgressFill: View? = null
    private var settingsUpdateProgressRest: View? = null

    /** 3.0.2：镜像行的展开/收起。稿 AA 要「一条命令拍展开态」，而这个动作挂在局部闭包里。 */
    private var updateMirrorToggle: (() -> Unit)? = null

    /** 设置›关于里那行更新状态；设置关掉后置空，避免往已经拆掉的视图里写。 */
    private var settingsUpdateDetail: TextView? = null
    private var settingsUpdateChip: TextView? = null

    /**
     * 2.8.7：设置页里所有「点开看全」的说明行。
     *
     * 以前靠 `tag == NOTE_TAG` 反查，可 `foldNote` 第一件事就是把 tag 清掉——
     * 翻页时的整页重判（[settleNotes]）其实一条说明都扫不到，全靠各条自己的
     * global-layout 回调；横屏里那条回调常常一次都不再来（宽度一直是 0 的时刻就判完了）。
     * 身份改由这份名单持有，判定不再依赖 tag。
     */
    private var settingsNotes = mutableListOf<TextView>()

    /** 2.8.7：设置窗口当前停在哪一组（-1 = 目录页）。转屏后要原样开回来。 */
    private var settingsOpenPage: Int = -1

    /**
     * 2.4.0-alpha3：待安装的那份包。**真相在 prefs 里**（见 `restorePending`），
     * 这个字段只是把刚读到的那份攥在手上，免得每次点击都去读一次磁盘。
     */
    private var pending: UpdateSource.Pending? = null

    /** 当前片库列表的镜像，用来判断「手机里的视频」是不是已经加过。 */
    private var currentSources: List<SourceEntity> = emptyList()

    /**
     * 3.0.2 / 稿 C：首页那条 52dp 状态条的真相源。
     *
     * 之前重扫是个黑盒 —— 点完只有一句「正在重新扫描…」和压灰，几千个文件的 NAS
     * 要等十几秒，用户分不清是卡住了还是在走。现在扫的哪一条、到第几个、能不能停，
     * 都摆在这条上；对应卡片也跟着变色（稿 C「用户不必去状态条里找是哪一条」）。
     */
    private var homeScanJob: Job? = null
    private var homeScanSourceId: Long = 0L
    private var homeScanDone = 0
    private var homeScanTotal = 0
    private var homeScanTouchedAt = 0L

    /**
     * 3.0.6（TODO-21）：首页重扫串行队列——多片源点「重新扫描」不再静默吞掉（稿 C 仍只画一条状态条），
     * 正在扫的走状态条、排队的卡片副行显示「正在准备」；停止时清空队列并复位顶部状态。
     */
    private class HomeScanTask(val source: SourceEntity, val forceRefresh: Boolean)
    private val homeScanQueue = java.util.ArrayDeque<HomeScanTask>()
    private val homeScanPendingIds = mutableSetOf<Long>()
    private var homeScanGen = 0
    private val homePosterRunningIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    /**
     * 3.0.2 / 稿 D：连不上的那一台，原因只留一句（「192.168.1.10 无响应」）。
     * 完整报错进 RunLog，不铺在首页 —— 首页只回答「现在能不能看」和「点哪里能再试」。
     * 不落库：重扫成功、删除该库、或退出这一页时清掉，免得下次打开还挂着旧错。
     */
    private val homeSourceFailures = LinkedHashMap<Long, String>()

    /**
     * 3.0.2：`home:scanning` 验收通道用的开关。
     *
     * 扫描进行时那一条平时只有真扫一台 NAS 才出现（几秒就没了，抓不住）；
     * 有了这个开关，状态条 + 卡片同步变色可以被一条命令拍下来。
     */
    private var homeScanPreviewing = false

    /** 用户拒绝过一次之后，再点就直接把他送到系统设置，而不是反复弹同一个框。 */
    private var permissionDenied = false

    /** V2.18：横竖屏切换会换掉整套 view，状态条的内容要能重画回去。 */
    private var lastStatus: StatusLine? = null

    /**
     * V2.45：加片库表单搬到独立对话框后，activity 布局里不再有 shareType / shareAddress…
     * 这里持有当前那一层视图；旋转时先记下内容、关掉、重绑之后再原样开回来。
     */
    private var addBinding: DialogAddSourceBinding? = null
    private var addDialog: AlertDialog? = null

    /**
     * 横屏「手动输入地址」改成了两栏（协议竖排在左栏），卡片下面那句补充说明在 363dp 的
     * 可视高里挤不下——占位提示已经说了同一件事，横屏就不画它。syncFormForType 每切一次
     * 协议都会重设可见性，所以这个开关得留在字段上，不能只在建页时设一次。
     */
    private var addFormLandscape = false

    /** V2.45：配置页显示「扫到几个视频」，不是含糊的「几个片源」。 */
    private var mediaCounts: Map<Long, Int> = emptyMap()

    /**
     * V2.45：对话框关掉之后 saveNew 才真正入库，那时 addBinding 已为 null，
     * 所以「不扫描子文件夹」要在点连接的当下就记下来，不能事后再去读视图。
     */
    private var pendingRecursive = true

    /**
     * 2.8.2：「画面与环境」三档视图（2D / 球面 / 鱼眼）在手机端重建后的卡栈。
     *
     * XML 里那三个 LinearLayout 是 GONE 的分组，重建时被整组跳过、连视图都不在树上，
     * 页签点了内容不换。重建时为每档单独起一个纵向容器，这里存住它，页签只切可见性。
     * 换页/重建都要清空，否则会指着上一页已经 detach 的容器。
     */
    private val phoneTabWraps = arrayOfNulls<LinearLayout>(3)

    /** 3.0.4（TODO-19）：补海报专用图片权限请求——拒绝只退回抽帧，不走「重新添加本地片源」那条路。 */
    private var askedImageForPoster = false
    private var posterRefreshRunning = false

    private val posterImagePermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        val ok = result.values.any { it }
        RunLog.append(
            "poster",
            if (ok) "图片权限已授予，继续补封面" else "图片权限未授予：poster.jpg 读不到，本地 2D 片退回抽帧封面"
        )
        refreshStalePosters()
    }

    private val mediaPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        // 2.5.5-alpha6：**视频与图片一起要**。视频是播放的门槛；图片是刮削封面的门槛 ——
        // 只要视频权限时，MediaStore.Images 查不到同目录的 poster.jpg，
        // 片库永远只有生成封面（用户连着几轮问的「读不出海报」）。
        // 图片被拒不算失败：封面退回生成图，播放不受影响。
        val granted = result[mediaPermissionName()] == true
        if (granted) {
            permissionDenied = false
            addLocalVideos()
        } else {
            permissionDenied = true
            // V2.46 / P0：原来这一句只有 4 个参数，action 为 null，
            // applyStatus 会把状态条的点击监听置空；可 strings.xml 偏偏写着
            // 「点这里重新授权」——文案承诺了一个根本不能点的控件。
            renderStatus(
                Status.ERR,
                getString(R.string.setup_permission_title),
                getString(R.string.setup_permission_detail),
                getString(R.string.setup_permission_action),
                action = { requestMediaPermission() }
            )
        }
    }

    /** V2.46 / P0：通知权限在戴镜前申请，不再塞进沉浸全屏的 VrActivity。 */
    private val notificationPermission = registerForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        RunLog.append("perm", "通知权限 ${if (granted) "已授权" else "被拒绝"}")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        // V2.5：主题必须在 inflate 之前套上。rc6 起换主题不再重建 Activity：改走 swapTheme 就地换内容。
        ThemeStore.apply(this)
        super.onCreate(savedInstanceState)
        // 换主题要重建 Activity；窗口底色先铺成本主题的纸色，
        // 否则重建那一帧会露出系统默认白，观感就是「闪一下」。
        window.setBackgroundDrawable(
            android.graphics.drawable.ColorDrawable(grColor(R.attr.gr_bg))
        )
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)
        database = AppDatabase.get(this)
        credentials = CredentialStore(this)
        indexer = MediaIndexer(this, database, pool, credentials)
        browser = FolderBrowser(indexer, pool)
        // 2.4.0：必须在 bindViews 之前——那里面会按它渲染一次更新条。
        updateSource = UpdateSource(this)

        bindViews()

        renderStatus(
            Status.IDLE,
            "选择上方任一入口，无需填写",
            "手机里的视频，或者同一 Wi-Fi 下的设备。",
            "未添加"
        )
        showLastCrash()
        lifecycleScope.launch {
            database.sourceDao().observeAll().collect { renderSources(it) }
        }
        // V2.45：视频数独立一条流，扫描 / 重扫后立刻反映到片库标题与每张卡片，
        // 不用用户手动刷新，也不用把整张 media_item 表读进内存。
        lifecycleScope.launch {
            database.mediaDao().observeCountsBySource().collect { rows ->
                mediaCounts = rows.associate { it.sourceId to it.videoCount }
                renderSources(currentSources)
            }
        }
        refreshStalePosters()
        // V2.46 / P0：Android 13+ 的通知权限必须在戴镜前问完。
        // 原来放在 VrActivity.boot()，那时手机已在纸盒里、屏幕是沉浸全屏。
        requestNotificationPermissionIfNeeded()
        // 2.4.0：更新条默认只报当前版本，不主动联网。
        // 配置页每打开一次就发一个请求，既费电，也让「点一下才检查」这个承诺不成立。
        if (intent?.getBooleanExtra(EXTRA_UPDATED, false) == true) {
            RunLog.append("update", "从「已更新」通知进入 v${currentVersion()}")
            setUpdate(UpdateState.IDLE, getString(R.string.setup_update_detail_updated, currentVersion()))
        } else {
            setUpdate(UpdateState.IDLE, idleUpdateDetail())
        }
        // 2.4.0-alpha3：把「已经下好、还没装成」的包摆回界面。
        // 这一步必须无条件跑：进程被杀、手机重启、用户点过取消，都靠它把入口找回来。
        restorePending()
        debugOpenPage(intent?.getStringExtra("page"))
        if (intent?.getBooleanExtra(EXTRA_INSTALL_NOW, false) == true) {
            pending?.let { lifecycleScope.launch { installApk(it) } }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // singleTop + CLEAR_TOP 时不会重建 Activity，这里补一次渲染，
        // 否则从通知点回来看到的还是「可更新到 x」——那个 x 已经装上了。
        if (intent.getBooleanExtra(EXTRA_UPDATED, false)) {
            offeredUpdate = null
            setUpdate(UpdateState.IDLE, getString(R.string.setup_update_detail_updated, currentVersion()))
        }
        if (intent.getBooleanExtra(EXTRA_INSTALL_NOW, false)) {
            pending?.let { lifecycleScope.launch { installApk(it) } }
        }
    }

    override fun onResume() {
        super.onResume()
        // V2.46 / P0：从系统设置里打开权限再返回，界面要立刻自己恢复，
        // 不能让用户「再点一下卡片」才知道授权生效了。
        if (permissionDenied && hasMediaPermission()) {
            permissionDenied = false
            addLocalVideos()
        }
        if (::updateSource.isInitialized) restorePending()
        // 2.10.6：从系统「修改系统设置」页授权回来，这行值要立刻变成「已允许」。
        settingsRenderLumAuto?.invoke()
        renderSources(currentSources)
        // 3.0.4：进 VR 会打断补封面；回到手机配置页（从 VR 回来）接着补剩余的，不等下一次冷启动。
        refreshStalePosters()
    }

    /**
     * V2.19：封面换代后必须主动补一次，不能等用户重扫。
     *
     * 真机反馈「封面没换」。查下来：`PosterRepository` 换了生成规则（文件名带 `g2`），
     * 旧路径自然全部失效，但**重生成只挂在 `scan()` 后面**——用户不重新扫描，
     * 库里那批「一个 V」的旧封面就永远躺在手机上。
     *
     * 这里在配置页启动时补一次：串行、跑在 IO、只处理「路径不是当前代号」的条目，
     * 已经换好的下次直接跳过。进 VR 时 Activity 暂停，协程随 lifecycleScope 取消，
     * 不会在戴镜后继续抽帧抢 CPU。
     */
    private fun refreshStalePosters() {
        if (posterRefreshRunning) return
        val imagePerm = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_IMAGES
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        val hasImagePerm = ContextCompat.checkSelfPermission(this, imagePerm) ==
            PackageManager.PERMISSION_GRANTED
        posterRefreshRunning = true
        lifecycleScope.launch {
            try {
                val sources = withContext(Dispatchers.IO) { database.sourceDao().all() }
                if (sources.isEmpty()) return@launch
                val hasLocal = sources.any { it.type == SourceType.LOCAL.name }
                if (hasLocal && !hasImagePerm) {
                    RunLog.append("poster", "图片读取权限未授予：同目录 poster.jpg 读不到，本地片先走抽帧")
                    if (!askedImageForPoster) {
                        askedImageForPoster = true
                        // 请求弹框期间可能触发 onResume；先放掉标志，结果回来或 onResume 都会再续跑。
                        posterRefreshRunning = false
                        posterImagePermission.launch(arrayOf(imagePerm))
                        return@launch
                    }
                }
                RunLog.append("poster", "开始补封面 · ${sources.size} 个片源")
                var total = 0
                for (source in sources) {
                    // 点「进入 VR」之后立刻停手：抽帧是重活，不能和播放抢 CPU。
                    total += runCatching {
                        withContext(Dispatchers.IO) {
                            indexer.refreshPosters(source.id) {
                                lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                            }
                        }
                    }.getOrDefault(0)
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) break
                }
                RunLog.append("poster", "补封面完成 · 共 $total 张")
            } finally {
                posterRefreshRunning = false
            }
        }
    }

    override fun onDestroy() {
        // V2.18：退出配置页也把会话还回去，不然它和 VR 各留一条。
        // V2.28：改到后台，close() 现在与 SMB 调用共用一把锁。
        // 先取局部引用，别让这个短线程一直抓着 Activity。
        val closing = pool
        Thread { runCatching { closing.close() } }.start()
        super.onDestroy()
    }

    /**
     * V2.18：横屏真的重排，而不是被拉伸。
     *
     * 上一版在 manifest 里加了 `configChanges="orientation|screenSize"`，本意是
     * 「旋转时不重建，正在填的表单别丢」。但 `setContentView` 只在 onCreate 里调过一次，
     * 旋转时 Activity 不重建 → **仍是竖屏那套 layout 被横向拉宽**，用户看到的就是
     * 「完全没有重排，就只是简单拉伸了一下」。
     *
     * 正确做法：方向变化时自己重新 inflate 一套（横屏会用 layout-land），
     * 再把视图绑一遍、按当前数据重画一次。表单里的文字按 id 搬过去，不丢输入。
     */
    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        // V2.45：手动表单现在是一层独立对话框。旋转时先记下内容、关掉，
        // 重绑之后再原样开回来；否则旧视图会挂在被替换掉的 activity 布局上。
        val keptForm = if (addDialog?.isShowing == true) captureAddFormState() else null
        dismissAddDialog()

        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)
        bindViews()

        // 状态条也要重画：它不在 renderSources 里，漏了就是一片空白。
        lastStatus?.let { applyStatus(it) }
        renderSources(currentSources)
        // 2.8.7：转屏时设置窗口会留在旧方向的版式上——横屏那套「左栏导航 + 右栏内容」
        // 被挤进 411dp 宽，竖屏目录页也变成两栏缩水版，两行字一列，读不成句。
        // 窗口自己不销毁（好在不会闪），只按新方向把内容重排一遍，停在哪组还回哪组。
        settingsDialog?.takeIf { it.isShowing }?.let {
            showSettings(settingsOpenPage, reuse = it)
        }
        keptForm?.let { showAddSourceDialog(it) }
    }

    /**
     * 2.7.0-rc4：系统条让位。
     *
     * targetSdk 35 起窗口强制 edge-to-edge，内容默认一直画到状态栏、导航条下面。
     * 竖屏只丢顶部几十像素；**横屏是右侧整整一条**被导航条压住，右栏控件就贴着
     * 屏幕边缘、一点间距都没有。这里把 systemBars + 刘海换算成根布局的额外内边距，
     * 布局 XML 里原有的 20dp 内边距照旧（是叠加，不是覆盖）。
     */
    private fun applySystemBarInsets(root: View) {
        val base = intArrayOf(
            root.paddingLeft,
            root.paddingTop,
            root.paddingRight,
            root.paddingBottom
        )
        root.setOnApplyWindowInsetsListener { v, insets ->
            val bars = systemBarInsets(insets)
            v.setPadding(
                base[0] + bars[0],
                base[1] + bars[1],
                base[2] + bars[2],
                base[3] + bars[3]
            )
            insets
        }
        // 窗口按旧尺寸排过一遍了，监听器挂上后要主动再求一次，否则回调不会来。
        root.requestApplyInsets()
    }

    /** 系统条与刘海的四边像素（左、上、右、下）。 */
    private fun systemBarInsets(insets: WindowInsets): IntArray =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val bars = insets.getInsets(
                WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
            )
            intArrayOf(bars.left, bars.top, bars.right, bars.bottom)
        } else {
            @Suppress("DEPRECATION")
            intArrayOf(
                insets.systemWindowInsetLeft,
                insets.systemWindowInsetTop,
                insets.systemWindowInsetRight,
                insets.systemWindowInsetBottom
            )
        }

    /**
     * 视图绑定集中在这里，因为 [onConfigurationChanged] 换了一整套 view 之后
     * 必须重新绑一遍——漏掉任何一个，横屏下那个按钮就是死的。
     */
    private fun bindViews() {
        paintCards(binding.root)
        // 2.7.1：首页只留「片库」。本机视频 / 局域网设备 / 手动输入地址 三个动作
        // 全部收进「＋ 添加片库」——它们是动作，不是已经存在的库，不该在列表里冒充一条。
        binding.sourceAdd.setOnClickListener { showAddPicker() }
        binding.sourceAdd.post { styleSourcePill(currentSources.isEmpty()) }
        binding.enterVrButton.setOnClickListener {
            // 2.7.0 正式版：按钮只承担「进入 VR」这一件事——文字恒为「进入 VR」，
            // 不写「尚未添加片库」也不置灰（空库状态页内已经写着，用户不瞎）。
            // 空库时点它仍然去带路，仍然不会带着用户戴镜后再被赶回来。
            if (currentSources.isEmpty()) {
                guideToEntries()
                return@setOnClickListener
            }
            startActivity(Intent(this, VrActivity::class.java))
        }
        // 2.7.0-rc4：顶栏不再有日志入口。日志是诊断，不是日常动作，
        // 唯一入口留在 设置 › 关于与更新（见 buildSettingsNav 里的那一行）。
        // V2.34 / B13 补齐：戴镜前的设置。瞳距是戴镜前就该定好的参数，
        // V2.45 起入口挪到顶栏 48dp 图标，不再藏在底部主按钮下面。
        binding.settingsEntry.setOnClickListener { showSettings() }
        // 2.7.0 正式版：首屏不再有「更新 / 检查」整行。更新是维护动作，
        // 唯一入口留在 设置 › 关于与更新（那里同一行还能长按切更新源）。
        renderUpdate()
    }

    // ------------------------------------------------------------ 更新通道（2.4.0）

    /**
     * 一行走完四段。更新源内置，点一下就查，不再先弹输入框问地址。
     *
     * 2.5.0：以前这里的第一句是「源是空的就弹框要地址」。
     * 那是把分发这件事的成本转嫁给用户——点「更新」还被要求填一个 URL，
     * 等于告诉用户「这功能没配好」。现在空只意味着「用内置源」，
     * 手填降级成长按里的高级项。
     */
    private fun onUpdateTap() {
        when (updateState) {
            // 3.0.2 / 稿 W：下载中那颗 chip 是「暂停」，点它是停下这一次下载。
            // 之前这里把 DOWNLOADING 归到「什么都不做」，chip 上却写着「下载中」——
            // 一颗看得见、点得着、没反应的按钮，比没按钮更让人以为是卡了。
            UpdateState.DOWNLOADING -> cancelDownload()
            UpdateState.CHECKING, UpdateState.INSTALLING -> Unit
            // 2.4.0-alpha3：已下好就只差装。不再检查、不再下载，直接把那个包再交一次系统安装。
            UpdateState.READY -> pending?.let { lifecycleScope.launch { installApk(it) } } ?: checkUpdate()
            UpdateState.AVAILABLE, UpdateState.OLDER -> offeredUpdate?.let { beginUpdate(it) } ?: checkUpdate()
            else -> checkUpdate()
        }
    }

    /**
     * 稿 W 的进度行（独立一支，为了让它就是「一个容器」而不是状态卡里的一段）：
     * `.r{min-height:64px;display:block}` + 一行 12px 的「已下 / 总量」和右侧百分比
     * + 下面一条 6px 轨道；上下留白照稿（上 6 / 下 12）。
     *
     * 提取成函数不只是整洁：`check_settings_rhythm` 的 R2 按「容器」判上下留白，
     * 内联写在状态卡里时，前一行那颗「下载」胶囊会被算成这个容器的胶囊，
     * 于是稿里本来就上小下大的这条被判成红。判据量的是装配方式，那就按装配单位写。
     */
    private fun buildUpdateProgressRow(): LinearLayout {
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = dp(64)
            setPadding(dp(16), dp(6), dp(16), dp(12))
            visibility = View.GONE
            settingsUpdateProgress = this
        }
        val line = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
        }
        line.addView(TextView(this).apply {
            textSize = 12f
            setTextColor(grColor(R.attr.gr_muted))
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            settingsUpdateProgressLeft = this
        })
        line.addView(TextView(this).apply {
            textSize = 12f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(grColor(R.attr.gr_accent))
            settingsUpdateProgressRight = this
        })
        row.addView(line)
        // 轨道：底一条 muted 15%，填充是强调色；两段用 weight 分宽，
        // 下载中每来一帧只改 weight，不重量宽度。
        val track = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            background = GradientDrawable().apply {
                cornerRadius = dp(6) / 2f
                setColor((grColor(R.attr.gr_muted) and 0x00FFFFFF) or (0x26 shl 24))
            }
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(6)
            ).apply { topMargin = dp(10) }
            clipToOutline = true
        }
        track.addView(View(this).apply {
            background = GradientDrawable().apply {
                cornerRadius = dp(6) / 2f
                setColor(grColor(R.attr.gr_accent))
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 0.01f)
            settingsUpdateProgressFill = this
        })
        track.addView(View(this).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 100f)
            settingsUpdateProgressRest = this
        })
        row.addView(track)
        return row
    }

    /**
     * 稿 W 的「暂停」：停这一次下载，回到可再点的「下载」态。
     *
     * 已写入的部分由下载器自己清理（`client.download` 的临时文件在 finally 里删），
     * 这里只负责界面与状态归位——不谎报「已下载一半」，下次点是重新下。
     */
    private fun cancelDownload() {
        val job = updateJob ?: return
        RunLog.append("update", "用户暂停下载")
        job.cancel()
        updateJob = null
        updatePercent = -1
        updateDoneBytes = 0L
        updateTotalBytes = 0L
        setUpdate(
            UpdateState.AVAILABLE,
            offeredUpdate?.let {
                getString(
                    R.string.setup_update_detail_available,
                    currentVersion(),
                    it.versionName,
                    megabytes(it.sizeBytes)
                )
            } ?: getString(R.string.setup_update_detail_checking)
        )
    }

    private fun checkUpdate() {
        val client = UpdateClient(this)
        setUpdate(UpdateState.CHECKING, getString(R.string.setup_update_detail_checking))
        updateJob = lifecycleScope.launch {
            val outcome = withContext(Dispatchers.IO) { client.check() }
            when (outcome) {
                is CheckOutcome.Available -> {
                    offeredUpdate = outcome.manifest
                    RunLog.append("update", "发现新版 ${outcome.manifest.versionName} · ${outcome.manifest.sizeBytes}B")
                    // 这一版比本机旧：装不了（系统不给覆盖降级），但包可以取到本地。
                    // 判定必须排在「待安装」之前——否则上次下过的更旧包会被报成
                    // 「待安装」，点下去必然 INSTALL_FAILED_VERSION_DOWNGRADE。
                    val back = outcome.manifest.versionCode < installedVersionCode()
                    val saved = pending?.takeIf {
                        it.versionCode == outcome.manifest.versionCode && File(it.file).isFile
                    }
                    when {
                        back && saved != null -> setUpdate(
                            UpdateState.OLDER_SAVED,
                            getString(
                                R.string.setup_update_detail_older_saved,
                                saved.versionName,
                                saved.display ?: File(saved.file).parent.orEmpty()
                            )
                        )

                        back -> setUpdate(
                            UpdateState.OLDER,
                            getString(
                                R.string.setup_update_detail_older,
                                outcome.manifest.versionName,
                                megabytes(outcome.manifest.sizeBytes)
                            )
                        )

                        // 这个版本已经在盘上了（上次装到一半、或点了取消）：直接报「待安装」，
                        // 不要再让用户以为要重新下一次。
                        saved != null -> setUpdate(
                            UpdateState.READY,
                            getString(
                                R.string.setup_update_detail_ready,
                                saved.versionName,
                                megabytes(File(saved.file).length())
                            )
                        )

                        else -> setUpdate(
                            UpdateState.AVAILABLE,
                            getString(
                                R.string.setup_update_detail_available,
                                currentVersion(),
                                outcome.manifest.versionName,
                                megabytes(outcome.manifest.sizeBytes)
                            )
                        )
                    }
                }

                is CheckOutcome.UpToDate -> {
                    offeredUpdate = null
                    // 2.7.4：把「这条线」写进结果里。两档各查各的以后，
                    // 「已是最新」到底指哪一档必须看得见——测试版线和正式版线是两份事实。
                    val line = UpdateSources.labelOf(
                        updateSource.channelOrDefault(UpdateGate.channelOf(currentVersion()))
                    )
                    setUpdate(
                        UpdateState.LATEST,
                        getString(
                            R.string.setup_update_detail_latest,
                            line,
                            clockLabel(updateSource.lastCheckedAt)
                        )
                    )
                }

                is CheckOutcome.Failed -> {
                    offeredUpdate = null
                    RunLog.append("update", "检查失败 ${outcome.reason} · ${outcome.detail}")
                    setUpdate(
                        UpdateState.ERROR,
                        getString(R.string.setup_update_detail_error, reasonText(outcome.reason))
                    )
                }
            }
        }
    }

    /**
     * 下载 → 对包 → 交系统安装器。
     *
     * 顺序不能反：先要「安装未知应用」的授权，没有它后面的每一步都是白做——
     * 系统会在 commit 那一步静默拒绝，用户只看到「点了没反应」。
     *
     * 26–28 上还要一次存储权限，否则包只能落在应用私有目录里，公共「下载」目录看不见。
     * 这一步是**非阻断**的：不给也能装（只是没有手动安装的副本），所以先要一次，
     * 用户拒了就直接往下走，不拿它卡流程。
     */
    private fun beginUpdate(manifest: UpdateManifest) {
        if (!canRequestPackageInstalls()) {
            RunLog.append("update", "缺「安装未知应用」授权，先送系统设置")
            setUpdate(UpdateState.ERROR, getString(R.string.setup_update_need_permission))
            runCatching {
                startActivity(
                    Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:$packageName"))
                )
            }
            return
        }

        // 已经下过同一个版本：直接进安装，不再重下一次 16 MB（用户常在确认框上点取消）。
        // 例外是那份包比本机旧——那条路只能存着，不能提交（系统会拒降级）。
        val saved = pending?.takeIf { it.versionCode == manifest.versionCode && File(it.file).isFile }
        if (saved != null) {
            if (manifest.versionCode < installedVersionCode()) {
                setUpdate(
                    UpdateState.OLDER_SAVED,
                    getString(
                        R.string.setup_update_detail_older_saved,
                        saved.versionName,
                        saved.display ?: File(saved.file).parent.orEmpty()
                    )
                )
                return
            }
            RunLog.append("update", "复用已下载的 ${File(saved.file).name}")
            lifecycleScope.launch { installApk(saved) }
            return
        }

        askLegacyStorage()

        val client = UpdateClient(this)
        updatePercent = -1
        setUpdate(
            UpdateState.DOWNLOADING,
            getString(R.string.setup_update_detail_downloading, "0%", megabytes(manifest.sizeBytes))
        )
        updateJob = lifecycleScope.launch {
            val downloaded = try {
                withContext(Dispatchers.IO) {
                    client.download(manifest) { done, total -> publishProgress(manifest, done, total) }
                }
            } catch (refusal: Refusal) {
                refuse(manifest.versionName, refusal.reason)
                return@launch
            } catch (error: Exception) {
                refuse(manifest.versionName, Reasons.NETWORK)
                return@launch
            }

            if (!downloaded.placed.ok) {
                RunLog.append("update", "公共目录未写入 · ${downloaded.placed.note.orEmpty()}")
            }
            // 先落盘、再落记录、再发通知：任何一步之后进程被杀，「待安装」都还在。
            val record = UpdateSource.Pending(
                versionName = manifest.versionName,
                versionCode = manifest.versionCode,
                file = downloaded.apk.absolutePath,
                sha256 = manifest.sha256,
                uri = downloaded.placed.uri?.toString(),
                display = downloaded.placed.path
            )
            updateSource.pending = record
            pending = record
            // 更旧的包不往下走安装：系统一定拒（INSTALL_FAILED_VERSION_DOWNGRADE）。
            // 交代清楚去哪儿拿、先做什么，比丢一颗装不上的按钮强。
            if (manifest.versionCode < installedVersionCode()) {
                RunLog.append("update", "已存 ${record.versionName}（比本机旧）· 待卸载后手动安装")
                setUpdate(
                    UpdateState.OLDER_SAVED,
                    getString(
                        R.string.setup_update_detail_older_saved,
                        record.versionName,
                        record.display ?: downloaded.apk.parent.orEmpty()
                    )
                )
                UpdateNotify.cancelPending(this@SetupActivity)
                return@launch
            }
            setUpdate(
                UpdateState.READY,
                getString(
                    R.string.setup_update_detail_ready,
                    record.versionName,
                    megabytes(downloaded.apk.length())
                )
            )
            UpdateNotify.showPending(this@SetupActivity, record.versionName, record.display)
            installApk(record)
        }
    }

    /**
     * 对包（三核）→ 建会话 → 提交。
     *
     * 参数是一个**持久化记录**而不是内存里的对象：用户点取消、切走、进程被杀之后，
     * 再点这一行走的也是同一条路，验的还是同一份磁盘文件。
     */
    private suspend fun installApk(record: UpdateSource.Pending) {
        val apk = File(record.file)
        if (!apk.isFile) {
            RunLog.append("update", "待安装的包不在了 · ${record.file}")
            updateSource.clearPending()
            pending = null
            UpdateNotify.cancelPending(this@SetupActivity)
            setUpdate(UpdateState.IDLE, idleUpdateDetail())
            return
        }
        setUpdate(
            UpdateState.INSTALLING,
            if (record.display != null) {
                getString(R.string.setup_update_detail_installing_saved, record.display)
            } else {
                getString(R.string.setup_update_detail_installing)
            }
        )
        val rejected = withContext(Dispatchers.IO) {
            UpdateInstaller.verify(this@SetupActivity, apk, record.versionCode, record.versionName)
        }
        if (rejected != null) {
            refuse(record.versionName, rejected)
            return
        }
        val session = try {
            withContext(Dispatchers.IO) {
                UpdateInstaller.install(this@SetupActivity, apk, record.versionCode)
            }
        } catch (refusal: Refusal) {
            refuse(record.versionName, refusal.reason)
            return
        }
        RunLog.append("update", "已提交安装 ${record.versionName} · session=$session")
    }

    /**
     * 2.4.0-alpha3：把「已经下好、还没装成」的包摆回界面。
     *
     * 这一步要处理三种「入口丢了」的情况，全部靠磁盘上的记录和包里的事实判断，
     * 不依赖内存里残留了什么：
     * 1) 进程被杀 / 手机重启 → 记录还在，文件还在 → 恢复成待安装；
     * 2) 用户装了（或从别处装了）→ 当前 versionCode 已 ≥ 记录 → 记录作废、通知撤掉；
     * 3) 文件被清理 → 记录作废，回到「点一下检查」，不装作有包可装。
     */
    private fun restorePending() {
        // 正在检查或下载时不要进来插一脚：那两段有自己的进度文案，
        // 被一条「待安装」覆盖掉会让人以为下载中断了。
        if (updateState == UpdateState.CHECKING || updateState == UpdateState.DOWNLOADING) return
        val saved = updateSource.pending
        if (saved == null) {
            pending = null
            if (updateState == UpdateState.INSTALLING) setUpdate(UpdateState.IDLE, idleUpdateDetail())
            return
        }
        val file = File(saved.file)
        // 2.7.1 正式版：这里原来写 ≥，因为「装上的版本只会更高」。
        // 允许回退之后这句话就不成立了——待安装的包可能比本机旧，
        // 用 ≥ 会把刚要装的那份降级包当成「已经装上了」直接删掉记录。
        // 只有「装上的正好就是这一版」才算处理完。
        if (!file.isFile || installedVersionCode() == saved.versionCode) {
            updateSource.clearPending()
            UpdateNotify.cancelPending(this)
            pending = null
            if (updateState == UpdateState.INSTALLING || updateState == UpdateState.READY) {
                setUpdate(UpdateState.IDLE, idleUpdateDetail())
            }
            return
        }
        pending = saved
        if (updateState != UpdateState.INSTALLING) {
            offeredUpdate = null
            // 待安装的包比本机旧：不能再报「待安装」（点下去必失败），
            // 报「已存 + 先卸载」，跟下载完那一刻的文案是同一句。
            if (saved.versionCode < installedVersionCode()) {
                setUpdate(
                    UpdateState.OLDER_SAVED,
                    getString(
                        R.string.setup_update_detail_older_saved,
                        saved.versionName,
                        saved.display ?: file.parent.orEmpty()
                    )
                )
                UpdateNotify.cancelPending(this)
                return
            }
            setUpdate(
                UpdateState.READY,
                getString(R.string.setup_update_detail_ready, saved.versionName, megabytes(file.length()))
            )
        }
        // 通知也补一次：它可能被系统清过（通知记录不属于「重要数据」）。
        UpdateNotify.showPending(this, saved.versionName, saved.display)
    }

    private fun installedVersionCode(): Long = runCatching {
        PackageInfoCompat.getLongVersionCode(packageManager.getPackageInfo(packageName, 0))
    }.getOrDefault(0L)

    /**
     * 26–28 的公共目录写入要 `WRITE_EXTERNAL_STORAGE`。29+ 不需要，直接放过。
     * 只问一次、拒了就不再纠缠：这条权限只影响「下载」里那份副本，不影响安装。
     */
    private fun askLegacyStorage() {
        if (!UpdateStore.needsLegacyPermission()) return
        val granted = ContextCompat.checkSelfPermission(
            this, Manifest.permission.WRITE_EXTERNAL_STORAGE
        ) == PackageManager.PERMISSION_GRANTED
        if (granted) return
        runCatching {
            ActivityCompat.requestPermissions(
                this, arrayOf(Manifest.permission.WRITE_EXTERNAL_STORAGE), REQUEST_LEGACY_STORAGE
            )
        }
    }

    private fun publishProgress(manifest: UpdateManifest, done: Long, total: Long) {
        val percent = if (total > 0) ((done * 100) / total).toInt().coerceIn(0, 100) else -1
        // 3.0.2 / 稿 W：进度行要的是「已下 / 总量」，字节数与百分比一起记，
        // 界面不必自己从百分比反推（反推出来的 20.8 MB 和真值差一截）。
        updateDoneBytes = done
        updateTotalBytes = if (total > 0L) total else manifest.sizeBytes
        // 5% 一档就够：每 64KB 刷一次文本，界面会被刷到发烫且看不出区别。
        if (updatePercent >= 0 && percent >= 0 && percent / 5 == updatePercent / 5) return
        updatePercent = percent
        runOnUiThread {
            if (updateState != UpdateState.DOWNLOADING) return@runOnUiThread
            setUpdate(
                UpdateState.DOWNLOADING,
                getString(
                    R.string.setup_update_detail_downloading,
                    if (percent >= 0) "$percent%" else "…",
                    megabytes(manifest.sizeBytes)
                )
            )
        }
    }

    private fun refuse(versionName: String, reason: String) {
        RunLog.append("update", "$versionName 未安装 · $reason")
        setUpdate(UpdateState.ERROR, getString(R.string.setup_update_detail_error, reasonText(reason)))
    }

    private fun setUpdate(state: UpdateState, detail: String, chip: String? = null) {
        updateState = state
        updateDetailText = detail
        updateChipText = chip ?: when (state) {
            UpdateState.IDLE -> getString(R.string.setup_update_chip_idle)
            UpdateState.CHECKING -> getString(R.string.setup_update_chip_checking)
            UpdateState.AVAILABLE -> getString(R.string.setup_update_chip_available)
            // 更旧的线：给「下载」——包取到本地是这个方向上唯一能做成的事，
            // 剩下的卸载重装写在同一行的状态文案里。
            UpdateState.OLDER -> getString(R.string.setup_update_chip_available)
            UpdateState.OLDER_SAVED -> getString(R.string.setup_update_chip_idle)
            UpdateState.READY -> getString(R.string.setup_update_chip_ready)
            UpdateState.DOWNLOADING -> getString(R.string.setup_update_chip_downloading)
            UpdateState.INSTALLING -> getString(R.string.setup_update_chip_installing)
            UpdateState.LATEST -> getString(R.string.setup_update_chip_latest)
            UpdateState.ERROR -> getString(R.string.setup_update_chip_error)
        }
        renderUpdate()
    }

    /**
     * 2.7.3：目录页「更新」行右值。
     *
     * 以前这里直接读到 `updateChipText`——那是更新页那颗 chip 的**按钮文案**（检查 / 下载），
     * 于是目录页出现「更新 › 检查」，一个动词被摆在「值」的位置，还和白值语义的行尾 ›
     * 撞车（同一行里既说「点我有动作」又说「当前是检查」）。读值只报状态。
     */
    private fun updateReadout(): String = when (updateState) {
        UpdateState.IDLE -> getString(R.string.settings_update_readout_unchecked)
        UpdateState.CHECKING -> getString(R.string.settings_update_readout_checking)
        UpdateState.LATEST -> getString(R.string.settings_update_readout_latest)
        UpdateState.AVAILABLE, UpdateState.OLDER -> offeredUpdate?.versionName
            ?.let { getString(R.string.settings_update_readout_available, it) }
            ?: getString(R.string.settings_update_readout_older)
        UpdateState.DOWNLOADING -> if (updatePercent >= 0) {
            getString(R.string.settings_update_readout_downloading, updatePercent)
        } else {
            getString(R.string.settings_update_readout_checking)
        }
        UpdateState.READY -> getString(R.string.settings_update_readout_ready)
        UpdateState.INSTALLING -> getString(R.string.settings_update_readout_installing)
        UpdateState.OLDER_SAVED -> getString(R.string.settings_update_readout_older)
        UpdateState.ERROR -> getString(R.string.settings_update_readout_error)
    }

    private fun renderUpdate() {        // 更新页现在留在原地刷新：状态行右侧的 chip 与下面那行说明一起变，
        // 不再靠「关掉再进来」把新状态带出来。
        settingsUpdateChip?.text = updateChipText
        // 稿 W：下载中主句换成「正在下载 X」，其余状态它还是「检查更新」——
        // 同一个位置不写两件事，动词跟着状态走。
        settingsUpdateTitle?.text = updateRowTitle()
        // 2.7.0 正式版：首屏那一行已撤掉，状态只在 设置 › 关于与更新 里显示一份，
        // 不做「弹窗里是新的、设置里还是上次」的两套。
        settingsUpdateDetail?.text = updateDetailText
        // 目录页开着的时候状态也会变（在更新页点了检查再退回来），那一格读数是旧的。
        // 这里跟着一起改，不用退出设置再进来。
        settingsUpdateReadout?.text = updateReadout()
        renderUpdateProgress()
    }

    /** 稿 W 的主句：只有下载中改口，别的状态都还是在问「有没有新版」。 */
    private fun updateRowTitle(): String {
        val name = offeredUpdate?.versionName
        return if (updateState == UpdateState.DOWNLOADING && name != null) {
            getString(R.string.setup_update_row_downloading, name)
        } else {
            getString(R.string.setup_update_check_row)
        }
    }

    /**
     * 稿 W 的那条进度行：左「已下 / 总量」，右「62%」，下面一条 6dp 轨道。
     *
     * 只在下载中显示。别的状态把它收起——留一条空的 64dp 会把状态卡撑高，
     * 稿 V/X 的卡高本来就是按内容定的。
     */
    private fun renderUpdateProgress() {
        val row = settingsUpdateProgress ?: return
        val downloading = updateState == UpdateState.DOWNLOADING
        if (!downloading) {
            if (row.visibility != View.GONE) row.visibility = View.GONE
            return
        }
        if (row.visibility != View.VISIBLE) row.visibility = View.VISIBLE
        val total = if (updateTotalBytes > 0L) updateTotalBytes else offeredUpdate?.sizeBytes ?: 0L
        val percent = when {
            updatePercent >= 0 -> updatePercent
            total > 0L && updateDoneBytes > 0L -> ((updateDoneBytes * 100) / total).toInt().coerceIn(0, 100)
            else -> 0
        }
        settingsUpdateProgressLeft?.text = if (total > 0L) {
            getString(
                R.string.setup_update_progress_bytes,
                megabytes(updateDoneBytes.coerceAtLeast(0L)),
                megabytes(total)
            )
        } else {
            getString(R.string.setup_update_progress_bytes, "0.0 MB", "—")
        }
        settingsUpdateProgressRight?.text = getString(R.string.setup_update_progress_percent, percent)
        val fill = settingsUpdateProgressFill ?: return
        val rest = settingsUpdateProgressRest ?: return
        fill.layoutParams = (fill.layoutParams as LinearLayout.LayoutParams).apply {
            weight = percent.toFloat().coerceAtLeast(0.01f)
        }
        rest.layoutParams = (rest.layoutParams as LinearLayout.LayoutParams).apply {
            weight = (100 - percent).toFloat().coerceAtLeast(0f)
        }
        fill.requestLayout()
        rest.requestLayout()
    }

    /** 设置目录页「更新」行右侧那个读数，见 [setUpdate]。 */
    private var settingsUpdateReadout: TextView? = null

    private fun idleUpdateDetail(): String =
        if (updateSource.usingDefault) {
            getString(
                R.string.setup_update_detail_idle,
                currentVersion(),
                UpdateSources.labelOf(updateSource.channelOrDefault(UpdateGate.channelOf(currentVersion())))
            )
        } else {
            getString(R.string.setup_update_detail_custom_source, currentVersion())
        }

    private fun currentVersion(): String = runCatching {
        packageManager.getPackageInfo(packageName, 0).versionName
    }.getOrNull().orEmpty().ifEmpty { "?" }

    private fun canRequestPackageInstalls(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || packageManager.canRequestPackageInstalls()

    private fun megabytes(bytes: Long): String =
        String.format(Locale.US, "%.1f MB", bytes / (1024.0 * 1024.0))

    private fun clockLabel(at: Long): String =
        if (at <= 0L) "尚未检查" else SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(at))

    /** 原因码翻成人话。码本身进日志，界面只说「为什么装不了」。 */
    private fun reasonText(reason: String): String = when (reason) {
        Reasons.NO_SOURCE -> "还没设置更新源"
        Reasons.HTTP_STATUS -> "更新源返回了错误"
        Reasons.NETWORK -> "更新源连接失败"
        Reasons.BAD_JSON -> "清单格式不对"
        Reasons.BAD_URL -> "清单里的下载地址不对"
        Reasons.BAD_SHA256 -> "清单里的摘要不合法"
        Reasons.CHANNEL -> "这是另一个通道的版本"
        Reasons.MIN_SDK -> "这个版本要求更高的 Android"
        Reasons.DOWNGRADE_UNSUPPORTED -> "系统不允许覆盖安装更早的版本，要回退得先卸载；安装包已放进「下载/GazeReel」"
        Reasons.SIZE -> "包大小对不上"
        Reasons.SHA256 -> "包内容校验失败"
        Reasons.SIGNER -> "签名与当前安装不一致，覆盖不了"
        Reasons.ARCHIVE_VERSION -> "包里的版本号与清单不一致"
        Reasons.ARCHIVE_UNREADABLE -> "读不出这个包的版本信息"
        Reasons.INSTALL -> "系统安装器没接住这个包"
        else -> reason
    }

    /**
     * 上次进 VR 失败过，就把原因直接摆回第一屏。
     * 用户不需要连电脑、不需要懂 adb，点一下就能把内容发出来。
     *
     * alpha39 起官方 SDK 是唯一底座，没有兼容模式可切，
     * 所以这里只保留「看详情 / 清空记录」，不再给一个点了没反应的恢复按钮。
     */
    private fun showLastCrash() {
        // alpha41：native 崩溃（SIGABRT/SIGSEGV）杀进程时，Java 异常日志根本来不及写。
        // 一并展示系统的 ApplicationExitInfo + tombstone 摘要，以及启动阶段标记。
        val native = CrashLog.nativeExit(this)
        val java = CrashLog.read(this)
        if (native == null && java == null) return
        val marker = CrashLog.bootMarker(this)
        val detail = buildString {
            native?.let { appendLine(it); appendLine() }
            marker?.let {
                appendLine("上次启动停在 stage=${it.stage}（mode=${it.mode}）")
                appendLine()
            }
            java?.let { appendLine("--- Java 异常记录 ---"); append(it) }
        }.trim()
        val head = if (native != null) {
            "native 崩溃 · 详情含 tombstone"
        } else {
            CrashLog.headline(java) ?: "未记录原因"
        }
        val showDetail: () -> Unit = {
            showThemed(
                AlertDialog.Builder(this, ThemeStore.dialogStyleOf(this))
                    .setTitle("上次进入 VR 的失败记录")
                    .setMessage(detail.take(8000))
                    .setNegativeButton("关闭", null)
                    .setNeutralButton("清空记录") { _, _ ->
                        CrashLog.clear(this)
                        CrashLog.clearBootMarker(this)
                        renderStatus(
                            Status.IDLE,
                            "选择上方任一入口，无需填写",
                            "手机里的视频，或者同一 Wi-Fi 下的设备。",
                            "未添加"
                        )
                    }
            )
        }
        renderStatus(Status.ERR, "上次进入 VR 失败", head, "查看详情", showDetail)
    }

    // ------------------------------------------------------------ 权限

    private fun mediaPermissionName(): String =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_VIDEO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }

    /**
     * 2.5.5-alpha6：一次要两个权限。
     *
     * `READ_MEDIA_IMAGES` 是刮削封面的门槛：`PosterRepository` 现在走 MediaStore.Images
     * 按目录查 `poster.jpg` / `folder.jpg` / `.nfo` 指的图，没有这个权限查出来是空的，
     * 片库就只能显示生成封面。视频权限仍然是播放门槛，图片权限被拒只是少封面。
     */
    private fun mediaPermissionNames(): Array<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            arrayOf(
                Manifest.permission.READ_MEDIA_VIDEO,
                Manifest.permission.READ_MEDIA_IMAGES
            )
        } else {
            arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        }

    private fun hasMediaPermission(): Boolean =
        ContextCompat.checkSelfPermission(this, mediaPermissionName()) ==
            PackageManager.PERMISSION_GRANTED

    /**
     * V2.46 / P0：读视频权限的唯一入口。
     *
     * 原来点卡片直接弹系统框、一个字解释都没有；拒绝后「再点一次」是静默跳到
     * 系统设置页，用户不知道该打开哪一项。现在区分三种情况：
     * 首次 = 先说用途再请求；拒绝过 = 给「去授权 / 稍后」对话框；
     * 勾了「不再询问」= 明说要去系统设置，并直接送到应用详情页。
     */
    private fun requestMediaPermission() {
        val name = mediaPermissionName()
        if (ContextCompat.checkSelfPermission(this, name) == PackageManager.PERMISSION_GRANTED) {
            permissionDenied = false
            addLocalVideos()
            return
        }
        val rationale = ActivityCompat.shouldShowRequestPermissionRationale(this, name)
        val goToSettings = permissionDenied && !rationale
        if (!rationale && !permissionDenied) {
            mediaPermission.launch(mediaPermissionNames())
            return
        }
        // 稿 S：底部大卡片（标题 + 用途 + 稍后/去授权），不再用居中系统小框。
        val sheet = layoutInflater.inflate(R.layout.sheet_permission, null)
        sheet.findViewById<TextView>(R.id.permTitle).text = getString(R.string.setup_permission_title)
        sheet.findViewById<TextView>(R.id.permDetail).text = getString(
            if (goToSettings) R.string.setup_permission_settings else R.string.setup_permission_rationale
        )
        val card = sheet.findViewById<View>(R.id.permCard)
        card.background = android.graphics.drawable.GradientDrawable().apply {
            val r = 20f * resources.displayMetrics.density
            cornerRadii = floatArrayOf(r, r, r, r, r, r, r, r)
            setColor(grColor(R.attr.gr_card))
        }
        val sheetDialog = AlertDialog.Builder(this, ThemeStore.pageStyleOf(this))
            .setView(sheet)
            .create()
        sheetDialog.window?.setBackgroundDrawable(ColorDrawable(android.graphics.Color.TRANSPARENT))
        sheetDialog.setOnShowListener {
            sheetDialog.window?.apply {
                setGravity(android.view.Gravity.BOTTOM)
                val lp = attributes
                lp.width = WindowManager.LayoutParams.MATCH_PARENT
                lp.height = WindowManager.LayoutParams.WRAP_CONTENT
                attributes = lp
            }
        }
        sheet.findViewById<View>(R.id.permLater).setOnClickListener { sheetDialog.dismiss() }
        sheet.findViewById<View>(R.id.permGo).setOnClickListener {
            sheetDialog.dismiss()
            if (goToSettings) openAppSettings()
            else mediaPermission.launch(mediaPermissionNames())
        }
        sheetDialog.show()
    }

    /**
     * 文本弹层统一出法。
     * Material 的弹层主题不继承本主题的 `colorPrimary`，按钮默认是品牌外的紫色
     * （「不用 / 继续」「删除」都是紫字）；这里在显示后按当前强调色重新染，
     * 否定的次要按钮用 muted，避免一眼看到第五种颜色。
     */
    private fun showThemed(builder: AlertDialog.Builder): AlertDialog {
        val dialog = builder.create()
        dialog.setOnShowListener {
            val accent = grColor(R.attr.gr_accent)
            val muted = grColor(R.attr.gr_muted)
            dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.setTextColor(accent)
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE)?.setTextColor(muted)
            dialog.getButton(AlertDialog.BUTTON_NEUTRAL)?.setTextColor(muted)
        }
        dialog.show()
        return dialog
    }

    /** V2.46 / P0：戴镜前问通知权限，只问一次，拒绝也不再反复打扰。 */
    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) return
        val prefs = getSharedPreferences("gazereel", MODE_PRIVATE)
        if (prefs.getBoolean(KEY_NOTIF_ASKED, false)) return
        prefs.edit().putBoolean(KEY_NOTIF_ASKED, true).apply()
        showThemed(
            AlertDialog.Builder(this, ThemeStore.dialogStyleOf(this))
                .setTitle(R.string.setup_notify_title)
                .setMessage(R.string.setup_notify_rationale)
                .setNegativeButton(R.string.setup_notify_later, null)
                .setPositiveButton(R.string.setup_notify_ok) { _, _ ->
                    notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                }
        )
    }

    private fun openAppSettings() {
        startActivity(
            Intent(
                Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                Uri.fromParts("package", packageName, null)
            )
        )
    }

    // -------------------------------------------------- 一键：手机里的视频

    /**
     * 零输入入口。已经加过就只重扫，不会在片库里堆出第二个「手机里的视频」。
     */
    private fun addLocalVideos() {
        if (!hasMediaPermission()) {
            requestMediaPermission()
            return
        }
        val existing = currentSources.firstOrNull { it.type == SourceType.LOCAL.name }
        if (existing != null) {
            rescan(existing)
            return
        }
        setBusy(true, "正在读取本机视频…")
        lifecycleScope.launch {
            val entity = withContext(Dispatchers.IO) {
                val created = SourceEntity(
                    type = SourceType.LOCAL.name,
                    address = "",
                    displayName = getString(R.string.setup_local_title)
                )
                val id = database.sourceDao().upsert(created)
                markSourcesEmptied(false)
                created.copy(id = id)
            }
            setBusy(false)
            hideTopStatusNow()
            // 3.0.6 / 稿 C：本机片源首次扫描也走同一条 52dp scanStrip，不再只画顶部 statusBar。
            enqueueHomeScan(entity, forceRefresh = false)
        }
    }

    // -------------------------------------------------- 局域网设备

    /**
     * 局域网设备页：**一处实现，两种入口**。
     *
     * 入口一：添加片库 →「局域网设备」，在同层宿主里就地展开（标题直接换成「局域网设备」，
     * 先显示查找中，再换成设备列表或空态）。
     * 入口二：`-e page "lan"` / `lan:mock` 的调试直达。
     *
     * 2.7.4 之前这里是「先关掉入口弹层、扫描 4 秒后再另开一页」：那 4 秒人站在首页，
     * 只有一小条状态在转，回来时又凭空多一页——用户的原话是「跳回首页、扫完才显示、
     * 体验非常割裂」。
     */
    private fun mountLanPage(
        host: SheetHost,
        onBack: () -> Unit,
        initial: LanScan?,
        mockScanning: Boolean = false
    ) {
        val root = layoutInflater.inflate(R.layout.dialog_lan_devices, null)
        host.setContent(root)
        val list = root.findViewById<LinearLayout>(R.id.lanList)
        val status = root.findViewById<TextView>(R.id.lanStatus)
        val rescan = root.findViewById<View>(R.id.lanRescan)
        // 2.7.10 横屏：与「选择文件夹」同一条口径——动作收进顶栏，底部那条 90px 的
        // 按钮行整块还给列表。实拍横屏 5 台设备时，第五行正好被这条按钮行切断半行。
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        (root as? ViewGroup)?.let { column ->
            mountPageHeader(
                column,
                getString(R.string.setup_lan_title),
                action = if (land) getString(R.string.setup_rescan) else null,
                onAction = if (land) ({ rescan.performClick() }) else null,
                onBack = onBack
            )
        }
        if (land) root.findViewById<View>(R.id.lanActions)?.visibility = View.GONE
        // 重新扫描可以被连点，也可以被「停止」打断：只认最后发起的那一轮。
        var round = 0
        var scanJob: Job? = null
        var latest = LanScan()

        /**
         * 一行的三种形态：
         * - `actionText = null`：设备行，右侧用布局里的「连接」；
         * - `actionText = ""`：行可点但右侧不摆按钮（空态出口「改用手动输入地址」）；
         * - `actionText = "停止"`：扫描首行的停止位，点它**不关页**（[closeOnTap] = false）。
         */
        fun addRow(
            title: String,
            sub: String,
            actionText: String? = null,
            closeOnTap: Boolean = true,
            tap: (() -> Unit)? = null
        ): View {
            val row = layoutInflater.inflate(R.layout.item_lan_row, list, false)
            paintCards(row)
            row.findViewById<TextView>(R.id.lanRowTitle).text = title
            row.findViewById<TextView>(R.id.lanRowSub).text = sub
            val connect = row.findViewById<TextView>(R.id.lanRowConnect)
            if (actionText != null) connect.text = actionText
            // 没有东西可连的行留着「连接」就是一个点了不动的假按钮。
            if (actionText == "") connect.visibility = View.GONE
            if (tap != null) {
                row.setOnClickListener { if (closeOnTap) host.dismiss(); tap() }
                // 右侧动作位是本行的可点区域：点它和点整行同一件事。
                connect.setOnClickListener { if (closeOnTap) host.dismiss(); tap() }
            }
            list.addView(row)
            return row
        }

        fun paintDevices(scan: LanScan, showEmpty: Boolean = true) {
            scan.servers.forEach { server ->
                addRow(server.label, "媒体服务器 · 直接加入", tap = { addDlnaServer(server) })
            }
            scan.smbLabels().forEachIndexed { index, label ->
                val device = scan.smbHosts[index]
                addRow(label, "选中共享文件夹，需要账号", tap = { openSmbHost(device) })
            }
            // 扫描途中总数还是 0 只是「还没扫到」，不是「这个网里没有」：这时候摆空态和出口
            // 等于提前替用户下结论，还会多出一个此刻点不出东西的「连接」。
            if (scan.total > 0 || !showEmpty) return
            // V2.15：只开 SMB 的 NAS 不会被 DLNA 广播回；有响应但没开共享要单独说，
            // 否则「局域网里有两台 NAS」和「这个 Wi-Fi 下没发现设备」同时成立。
            if (scan.responders > 0) {
                addRow(
                    "这个 Wi-Fi 下有 ${scan.responders} 台设备，但都没开共享",
                    "在设备上开启媒体服务器或 SMB 共享后再扫；也可以手动填地址",
                    actionText = ""
                )
            } else {
                addRow("当前 Wi-Fi 下未发现设备", "设备需开启媒体共享或 SMB 共享", actionText = "")
            }
            // 扫不到不等于没路：出口就摆在同一页，不用退出去再点一遍「手动输入地址」。
            addRow(
                "改用手动输入地址",
                "知道 IP、共享名或直链时直接填",
                actionText = "",
                tap = { showAddSourceDialog() }
            )
        }

        fun paintDone(scan: LanScan, stopped: Boolean) {
            list.removeAllViews()
            status.visibility = View.VISIBLE
            status.text = when {
                scan.total > 0 -> "已发现 ${scan.total} 台"
                stopped -> "已停止"
                else -> "未发现设备"
            }
            // 「被我喊停」不等于「这个网里没有」：这时候摆「当前 Wi-Fi 下未发现设备」，
            // 页头写「已停止」、卡里写「未发现设备」，两句话互相打脸。
            if (stopped && scan.total == 0) {
                addRow("已停止扫描", "想找设备就再扫一次", actionText = "")
                addRow(
                    "改用手动输入地址",
                    "知道 IP、共享名或直链时直接填",
                    actionText = "",
                    tap = { showAddSourceDialog() }
                )
            } else {
                paintDevices(scan)
            }
            gridifyLandscape(list)
        }

        fun stopScan() {
            // 让在途结果失效，但**不清空已经上屏的设备**：停止不该退回成空白。
            round++
            scanJob?.cancel()
            scanJob = null
            setActionEnabled(rescan, true)
            paintDone(latest, stopped = true)
        }

        /** 扫描中：首行是稿 F 的「正在扫描 · 已发现 N 台 · 停止」，设备随到随加。 */
        fun paintScanning(scan: LanScan) {
            list.removeAllViews()
            // 稿 F 的页头只有标题，状态就压在首行卡里，页头再写一句「正在扫描…」是重复。
            status.visibility = View.GONE
            addRow(
                "正在扫描",
                if (scan.total == 0) "还没发现设备" else "已发现 ${scan.total} 台",
                actionText = "停止",
                closeOnTap = false,
                tap = { stopScan() }
            )
            paintDevices(scan, showEmpty = false)
            gridifyLandscape(list)
        }

        fun startScan() {
            val mine = ++round
            scanJob?.cancel()
            latest = LanScan()
            setActionEnabled(rescan, false)
            paintScanning(latest)
            scanJob = lifecycleScope.launch {
                try {
                    indexer.lanScanStreaming { snap ->
                        withContext(Dispatchers.Main.immediate) {
                            if (mine != round) return@withContext
                            latest = snap
                            paintScanning(snap)
                        }
                    }
                    withContext(Dispatchers.Main.immediate) {
                        if (mine != round) return@withContext
                        setActionEnabled(rescan, true)
                        paintDone(latest, stopped = false)
                    }
                } catch (_: CancellationException) {
                    // 用户点了「停止」：结果已经在 stopScan 里画好了。
                }
            }
        }

        rescan.setOnClickListener { startScan() }
        if (initial != null) {
            if (mockScanning) {
                // 只画版式，不真扫：重新扫描这时按下去等于把这一屏换成真机结果，故压灰。
                setActionEnabled(rescan, false)
                paintScanning(initial)
            } else {
                setActionEnabled(rescan, true)
                paintDone(initial, stopped = false)
            }
        } else {
            startScan()
        }
    }

    /** 调试直达：独立开一张局域网页（不进「添加片库」那一层）。 */
    private fun showLanPageStandalone(initial: LanScan?, mockScanning: Boolean = false) {
        val host = SheetHost()
        mountLanPage(host, onBack = { host.dismiss() }, initial = initial, mockScanning = mockScanning)
        host.show()
    }

    /** 戳出来的假扫描结果，只给调试入口用（真机结果一律来自 MediaIndexer）。 */
    private fun mockLanScan() = LanScan(
        servers = listOf(
            DlnaScanner.Server("客厅电视", "http://192.168.1.11:49152/ctl"),
            DlnaScanner.Server("书房投影", "http://192.168.1.12:49152/ctl")
        ),
        smbHosts = listOf(
            LanSmbScanner.Host("192.168.1.10", "客厅 NAS"),
            LanSmbScanner.Host("192.168.1.20", "书房 Mac mini"),
            LanSmbScanner.Host("192.168.1.30", "工作室主机")
        ),
        responders = 5
    )
    private fun addDlnaServer(server: DlnaScanner.Server) {
        setBusy(true, "正在加入「${server.label}」…")
        lifecycleScope.launch {
            val entity = withContext(Dispatchers.IO) {
                val created = SourceEntity(
                    type = SourceType.DLNA.name,
                    address = server.controlUrl,
                    displayName = server.label
                )
                val id = database.sourceDao().upsert(created)
                markSourcesEmptied(false)
                created.copy(id = id)
            }
            setBusy(false)
            hideTopStatusNow()
            // 3.0.6 / 稿 C：加入后的首次扫描统一走列表里的那一条 52dp 状态条。
            enqueueHomeScan(entity, forceRefresh = false)
        }
    }

    /**
     * 点一台只开了共享的设备。地址已经探到了，账号还是用户自己的东西：
     * 先用空账号试一次（不少 NAS 开着访客访问），进得去就直接选文件夹；
     * 进不去就把 IP 和类型替用户填好，只让他补账号密码。
     */
    private fun openSmbHost(host: LanSmbScanner.Host) {
        setBusy(true, "正在连「${host.label}」…")
        lifecycleScope.launch {
            // V2.17：这台设备之前配过，就直接用记下的账号，不再走一遍空账号试探。
            val known = credentialsForHost(host.address)
            val guest = known ?: SmbCredentials("", "")
            val opened = withContext(Dispatchers.IO) {
                runCatching { browser.root(SourceType.SMB, host.address, guest) }
            }
            setBusy(false)
            opened.getOrNull()?.let { state ->
                showFolderDialog(state, guest) { chosen ->
                    // 自动发现进来的路径没有「不扫子文件夹」选项，保持默认递归。
                    saveNew(SourceType.SMB, chosen, guest.user, guest.password, true)
                }
                return@launch
            }
            if (known != null) {
                prefillManual(SourceType.SMB, host.address)
                renderStatus(
                    Status.ERR,
                    "「${host.label}」这次没连上",
                    "用的是上次记下的账号。检查设备是否在线，或者点「编辑」改一下账号密码。",
                    "需检查"
                )
                return@launch
            }
            prefillManual(SourceType.SMB, host.address)
            // V2.18：两条死路都写清楚，并且给一条**不用记语法**的出路。
            // 共享名不是「机器的语法」——用户在 NAS 管理界面里就叫它「影片」，
            // 这里只让他补这一个看得见的名字，分隔符由程序补。
            renderStatus(
                Status.ERR,
                "「${host.label}」未能进入共享列表",
                "要么它要账号密码，要么它不允许程序枚举共享（Windows 常见）。" +
                    "补充账号后重试；仍无法连接时，地址写作「${host.address}/共享名」" +
                    "——共享名在设备的管理界面里能看到。",
                "待补信息"
            )
        }
    }

    /**
     * V2.17：同一台设备已经配过片库，就不该再让用户输一次 IP 和账号。
     * 返回这台设备记下的账号；没配过、或者本来就是访客访问，返回 null。
     */
    private fun credentialsForHost(rawHost: String): SmbCredentials? {
        val host = rawHost.trim().trimStart('\\')
        if (host.isBlank()) return null
        val existing = currentSources.firstOrNull {
            it.type == SourceType.SMB.name && it.credentialRef.isNotBlank() &&
                parseUncFull(it.address).first.equals(host, true)
        } ?: return null
        val known = decodeCredentials(credentials.get(existing.credentialRef))
        if (known.user.isBlank()) return null
        return known
    }

    /** 地址一填、设备一认出来，就把记下的账号补进表单，用户只剩「连接」这一下。 */
    private fun prefillKnownCredentials() {
        val form = addBinding ?: return
        if (form.shareUser.text.isNotBlank() || form.sharePass.text.isNotEmpty()) return
        val type = sourceTypeAt(form.shareType.selectedItemPosition) ?: return
        if (type != SourceType.SMB) return
        val normalized = SourceAddress.normalize(type, form.shareAddress.text.toString())
        val host = parseUncFull(normalized).first
        val known = credentialsForHost(host) ?: return
        form.shareUser.setText(known.user)
        form.sharePass.setText(known.password)
    }

    /** 把类型和地址替用户填好并开对话框——他只需要补自己知道的那部分。 */
    private fun prefillManual(type: SourceType, address: String) {
        val position = when (type) {
            SourceType.SMB -> 0
            SourceType.WEBDAV -> 1
            SourceType.HTTP -> 2
            SourceType.DLNA -> 3
            else -> 0
        }
        showAddSourceDialog(AddFormState(position, address, "", "", false))
        addBinding?.shareUser?.requestFocus()
    }

    // ------------------------------------------------------- 加片库对话框

    /** V2.45：旋转时把表单内容整体搬过去，不丢已经填了一半的 IP / 账号。 */
    private data class AddFormState(
        val typePosition: Int,
        val address: String,
        val user: String,
        val pass: String,
        val noSubfolders: Boolean
    )

    private fun captureAddFormState(): AddFormState {
        val form = addBinding ?: return AddFormState(0, "", "", "", false)
        return AddFormState(
            form.shareType.selectedItemPosition,
            form.shareAddress.text?.toString().orEmpty(),
            form.shareUser.text?.toString().orEmpty(),
            form.sharePass.text?.toString().orEmpty(),
            form.scanNoSubfolders.isChecked
        )
    }

    private fun dismissAddDialog() {
        runCatching { addDialog?.dismiss() }
        addDialog = null
        addBinding = null
    }

    /**
     * V2.45：加片库 = 一层对话框，不再把表单折进首屏。
     * 两个入口（「＋ 加片库」与「找不到设备？手动填地址」）开的是同一层；
     * 选设备失败时 prefillManual 也走这里，顺手替用户填好类型和地址。
     */
    /**
     * 2026-12-03 / E6 + B1：空库时点「先加一个片库」或「＋ 加片库」，都不该弹框、
     * 也不该往页里插一张同名卡——用户要的是「那我该点哪儿」。
     * 这里做三件事：滚回入口区、把两张入口卡各脉冲一下、顶部状态条换成一句话。
     * 零副作用：不发权限、不联网、不写存储，纯粹带路。
     */
    private fun guideToEntries() {
        binding.setupScroll?.smoothScrollTo(0, 0)
        // 用 OK 而不是 IDLE：`applyStatus` 对 IDLE 直接把状态条设成 GONE，
        // 那样这句提示根本不会出现，点了还是像什么都没发生。
        renderStatus(
            Status.OK,
            "尚未添加片库",
            "点「＋ 添加片库」：本机视频 / 局域网设备 / 手动输入地址，任选一个。",
            "待添加"
        )
        binding.sourceAdd?.let { pulseCard(it) }
    }

    /** 轻微的放大再收回，用来指明「就是这两张」。不做无限循环，避免一直抢注意力。 */
    private fun pulseCard(view: View) {
        view.animate().cancel()
        view.animate()
            .scaleX(1.03f).scaleY(1.03f)
            .setDuration(110)
            .withEndAction {
                view.animate().scaleX(1f).scaleY(1f).setDuration(170).start()
            }
            .start()
    }

    /**
     * 整页弹层的**内容宿主**：换内容不换窗口。
     *
     * 2.7.4 之前「添加片库 → 局域网设备」是「先关掉入口弹层、扫完再另开一页」：
     * 中间那 4 秒人站在首页，只有一小条状态在转，回来时又凭空多出一页。
     * 有了宿主，点进去就是同一层换内容——标题立刻变成「局域网设备」，
     * 查找中、设备列表、空态、重新扫描全在这一层里走完，屏幕不空、不闪。
     */
    private inner class SheetHost {
        val frame = FrameLayout(this@SetupActivity)
        val dialog: AlertDialog = pageDialog(frame)

        fun setContent(view: View) {
            frame.removeAllViews()
            frame.addView(
                view,
                FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            )
            paintCards(view)
            fitLandscapeSheet(view)
        }

        fun show() = dialog.show()
        fun dismiss() = dialog.dismiss()
    }

    /**
     * 添加片库：三个入口同屏，选完**在同一层里展开**各自流程。
     * 稿 E 的口径——首页不再摆两张入口卡，片库列表里也不给「本机视频」留一行。
     */
    private fun showAddPicker() {
        val host = SheetHost()

        fun showPicker() {
            val view = layoutInflater.inflate(R.layout.dialog_add_picker, null)
            host.setContent(view)
            view.findViewById<View>(R.id.pickLocal).setOnClickListener {
                host.dismiss()
                addLocalVideos()
            }
            // 局域网设备不再关窗重开：就地换成设备页，扫描在这个页里等，
            // 返回箭头回到这三张入口，不是回到首页。
            view.findViewById<View>(R.id.pickLan).setOnClickListener {
                mountLanPage(host, onBack = { showPicker() }, initial = null)
            }
            view.findViewById<View>(R.id.pickManual).setOnClickListener {
                // 同一类毛病：先关窗再开新窗，中间那一帧人站在首页上（LAN 那条是 4 秒，
                // 这条是一帧，观感一样是「闪回首页」）。新页先起来，旧窗随后收。
                showAddSourceDialog()
                host.dismiss()
            }
            (view as? ViewGroup)?.let { column ->
                mountPageHeader(column, getString(R.string.setup_add_picker_title)) { host.dismiss() }
                tileLandscapePicker(view)
            }
        }

        host.show()
        showPicker()
    }

    /**
     * 「＋ 添加片库」胶囊：宽度由内容决定（不为了凑长度拉开成通栏），
     * 空库实心、有库描边，圆角恒为高度一半。
     * 用代码画而不是 `?attr/gr_*` 形状 drawable——后者在进程内换档后会被缓存成旧档那份。
     */
    /**
     * 弹层的灰底次按钮：圆角 = 高度一半，底色 `gr_raised`、描边 `gr_border`、文字 `gr_text`。
     * 不用 `?attr/gr_*` 形状 drawable——那样换档后会被缓存成旧档那份（深色档看见浅色胶囊）。
     */
    /**
     * 卡面统一由代码画。
     *
     * 根因：`?attr/gr_*` 形状 drawable 在 Resources 里只解析一次，进程内换档（深/浅）后
     * 再 inflate 会取回旧档那份——深色档看到浅白卡面就是这么来的，`updateConfiguration`
     * 在 API 35 上也是空操作。所以颜色不能在 drawable 里定，只能在 inflate 之后现画。
     *
     * 同时：带 ripple foreground 的圆角容器一律 `clipToOutline = true`，
     * 否则按下高亮是直角矩形，从圆角边上溢出来。
     */
    /**
     * 强调色做底的时候，字该黑还是该白，按底色亮度算，不按档位写死。
     * 浅色档的强调色会被压暗，同一个 `gr_deep` 就不再够对比（实测约 3:1）。
     */
    private fun onAccentColor(): Int {
        val c = grColor(R.attr.gr_accent)
        val r = (c shr 16 and 0xFF) / 255.0
        val g = (c shr 8 and 0xFF) / 255.0
        val b = (c and 0xFF) / 255.0
        fun lin(v: Double) = if (v <= 0.03928) v / 12.92 else Math.pow((v + 0.055) / 1.055, 2.4)
        val l = 0.2126 * lin(r) + 0.7152 * lin(g) + 0.0722 * lin(b)
        // 白字对亮底的对比 = 1.05 / (L + 0.05)；深字(#0B1422, L≈0.008)对亮底 ≈ (L+0.05)/0.058
        val withWhite = 1.05 / (l + 0.05)
        val withDark = (l + 0.05) / 0.058
        return if (withWhite >= withDark) 0xFFFFFFFF.toInt() else grColor(R.attr.gr_deep)
    }

    private fun paintCards(root: View) {
        val tag = root.tag as? String
        if (tag == "onaccent") {
            (root as? TextView)?.setTextColor(onAccentColor())
        }
        if (tag != null && tag != "onaccent") {
            val spec = when (tag) {
                "c16" -> CardSpec(16, R.attr.gr_card, R.attr.gr_border, 16, 16)
                // c16g 是「一整卡的容器」：只给白底、16 圆角，左右上下内距交给卡里的行。
                // 2.7.8 之前这里有 16dp 内距，行里又各写了 16dp，叠成 52dp（页 20 + 卡 16 + 行 16），
                // 而稿里 `.grp` 本来就无内距、由 `.itm` 的 16px 承担 —— 弹层内容整体比稿深一层，
                // 卡外的页级说明落在 20dp 就显得比标题凸出。实机 dump 量过：标题首笔 52dp，说明 21dp。
                // 描边同稿 `.grp{border:1px solid var(--brd)}`：浅色下白卡压浅灰底只差 1.03:1，
                // 不给描边，卡片边界只能靠分隔线猜。
                "c16g" -> CardSpec(16, R.attr.gr_card, R.attr.gr_border, 0, 0)
                "c12s" -> CardSpec(12, R.attr.gr_surface, R.attr.gr_border, 12, 6)
                "c10" -> CardSpec(10, R.attr.gr_field, R.attr.gr_border, 12, 10)
                "c12c" -> CardSpec(12, R.attr.gr_chip_fill, R.attr.gr_chip_edge, 10, 4)
                "c12i" -> CardSpec(12, R.attr.gr_icon_tile, R.attr.gr_icon_edge, 0, 0)
                "c12t" -> CardSpec(12, R.attr.gr_card, R.attr.gr_border, 14, 8)
                else -> null
            }
            if (spec != null) {
                val density = resources.displayMetrics.density
                val shape = GradientDrawable()
                shape.cornerRadius = spec.radius * density
                shape.setColor(grColor(spec.fill))
                if (spec.stroke != 0) {
                    shape.setStroke((1f * density).toInt(), grColor(spec.stroke))
                }
                if (spec.padH > 0 || spec.padV > 0) {
                    shape.setPadding(
                        (spec.padH * density).toInt(),
                        (spec.padV * density).toInt(),
                        (spec.padH * density).toInt(),
                        (spec.padV * density).toInt()
                    )
                }
                root.background = shape
                root.clipToOutline = true
            }
        }
        if (root is ViewGroup) {
            for (index in 0 until root.childCount) paintCards(root.getChildAt(index))
        }
    }

    private class CardSpec(
        val radius: Int,
        val fill: Int,
        val stroke: Int,
        val padH: Int,
        val padV: Int
    )

    private fun styleSecondary(button: View) {
        val shape = GradientDrawable()
        shape.cornerRadius = button.layoutParams.height / 2f
        shape.setColor(grColor(R.attr.gr_field))
        shape.setStroke((1f * resources.displayMetrics.density).toInt(), grColor(R.attr.gr_border))
        button.background = shape
    }

    private fun styleSourcePill(empty: Boolean) {
        val pill = binding.sourceAdd ?: return
        val shape = GradientDrawable()
        shape.cornerRadius = pill.height / 2f
        if (empty) {
            shape.setColor(grColor(R.attr.gr_accent))
            pill.setTextColor(onAccentColor())
        } else {
            shape.setColor(0x00000000)
            shape.setStroke((1.2f * resources.displayMetrics.density).toInt(), grColor(R.attr.gr_accent))
            pill.setTextColor(grColor(R.attr.gr_accent))
        }
        pill.background = shape
    }

    private fun showAddSourceDialog(state: AddFormState? = null) {
        dismissAddDialog()
        addFormLandscape = false
        val form = DialogAddSourceBinding.inflate(layoutInflater)
        paintCards(form.root)
        val dialog = pageDialog(form.root)
        styleSecondary(form.addSourceCancel)
        addBinding = form
        addDialog = dialog
        // 2.7.0 正式版：顶栏挂在**页根**上，不挂在滚动内容里——
        // 原来挂在内层 column 上，标题和返回跟着内容一起滚走，滚到一半就没有出口了。
        (form.root as? ViewGroup)?.let { column ->
            mountPageHeader(column, getString(R.string.setup_add_source_title)) { dismissAddDialog() }
            fitLandscapeSheet(form.root)
        }

        // 2.7.0 正式版：协议改成四段胶囊（稿 `.seg`）。Spinner 仍是唯一的状态容器，
        // `selectedItemPosition` 与选择监听一行都不用改——这里只把它的选中值画出来，
        // 并把胶囊的点击转成 setSelection。
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val segLabels = resources.getStringArray(R.array.share_types_short)
        val segCells = segLabels.mapIndexed { index, label ->
            TextView(this).apply {
                text = label
                textSize = 14f
                setTypeface(typeface, Typeface.BOLD)
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, dp(48), 1f)
                    .apply { marginEnd = if (index == segLabels.lastIndex) 0 else dp(8) }
                isClickable = true
                isFocusable = true
                setOnClickListener { form.shareType.setSelection(index) }
            }.also { form.shareSeg.addView(it) }
        }
        // 横屏（411dp 高）先把这张卡改成两栏：竖屏那套「协议一行 + 地址 + 账号」竖着叠要 380dp，
        // 可视区只有 209dp，地址卡片必然被 1dp 线切成两半、账号整块躲到格子外面。
        // 横屏左栏协议竖排、右栏字段——和设置页横屏「左栏导航 + 右栏内容」同一套语言；
        // 再把两栏的内边距、胶囊高度按横屏收一档，整页（顶栏 + 卡 + 按钮）压进 363dp 的可视高。
        if (resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE) {
            addFormLandscape = true
            val cardHost = form.shareSeg.parent as? LinearLayout
            if (cardHost != null && cardHost.childCount > 2) {
                form.shareSeg.setPadding(0, 0, 0, 0)
                form.shareSeg.orientation = LinearLayout.VERTICAL
                // 胶囊 36dp、间距 4dp（竖屏是 48dp）：四段竖排占 156dp 而不是 170dp，
                // 省下来的高度留给卡片底边与页脚之间的空隙。
                for (i in 0 until form.shareSeg.childCount) {
                    val cell = form.shareSeg.getChildAt(i)
                    if (cell.layoutParams is LinearLayout.LayoutParams) {
                        cell.layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, dp(36)
                        ).apply { bottomMargin = if (i == form.shareSeg.childCount - 1) 0 else dp(4) }
                    }
                }
                val leftColumn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    // 横屏用满宽度之后卡片约 866dp：左栏给 200dp（四段协议竖排刚好一行一个），
                    // 右栏吃剩下的宽度，地址不再被挤成一小条。
                    layoutParams = LinearLayout.LayoutParams(
                        dp(200), LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                val rightColumn = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                    )
                }
                cardHost.removeView(form.shareSeg)
                form.shareSeg.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
                leftColumn.addView(form.shareSeg)
                while (cardHost.childCount > 0) {
                    val child = cardHost.getChildAt(0)
                    cardHost.removeViewAt(0)
                    rightColumn.addView(child)
                }
                // 原来夹在协议行和地址之间那条 1dp 线会跑到右栏最顶上，看着像无主的分隔线，收掉。
                for (i in 0 until rightColumn.childCount) {
                    val child = rightColumn.getChildAt(i)
                    if (child is LinearLayout) break
                    if (child.javaClass == View::class.java) child.visibility = View.GONE
                }
                val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                row.addView(leftColumn)
                row.addView(rightColumn)
                cardHost.addView(row)
                // 卡片底边与页脚分隔线原来只隔 2dp（实测 5px），两条边贴在一起像被切断。
                // 加 margin 不管用：卡片在 ScrollView 里、内容本来就比视口高 28px，
                // 多出来的外边距只会让内容滚得更长，卡片照旧压在线上。
                // 真正的解法是把整页收回视口：胶囊 38→36dp（上面那轮）、卡顶距 12→8dp、
                // 滚动内容底部留白 16→0，省下的高度才落到卡片与页脚之间。
                cardHost.setPadding(dp(6), dp(6), dp(6), dp(6))
                (cardHost.layoutParams as? ViewGroup.MarginLayoutParams)?.let { lp ->
                    lp.topMargin = dp(8)
                    cardHost.layoutParams = lp
                }
                ((form.root as? LinearLayout)?.getChildAt(0) as? ScrollView)?.let { scroll ->
                    (scroll.getChildAt(0) as? LinearLayout)?.let { content ->
                        content.setPadding(
                            content.paddingLeft, content.paddingTop, content.paddingRight, 0
                        )
                    }
                }
                // 卡片内的上下留白按横屏收一档：竖屏那套 16dp 在这里正好把账号行顶出可视区。
                for (block in listOf(form.addressBlock, form.addAccountBlock)) {
                    block.setPadding(block.paddingLeft, dp(4), block.paddingRight, dp(4))
                }
                // 「不扫描子文件夹」原本是卡片外面单独一张卡。横屏可视高只有 209dp，它整张会躲到
                // 格子外面；塞进右栏又把卡顶高 23dp，照样切。底部按钮条右边本来就空着半行，
                // 把它放进那条：卡片高度回到 191dp，开关含义一个字没动，也不用滚。
                val optionsCard = form.scanNoSubfolders.parent as? LinearLayout
                val rootColumn = form.root as? LinearLayout
                var footerRow: LinearLayout? = null
                if (rootColumn != null) {
                    for (i in 0 until rootColumn.childCount) {
                        val child = rootColumn.getChildAt(i)
                        if (child is LinearLayout && child.findViewById<View>(R.id.scanButton) != null) {
                            footerRow = child
                        }
                    }
                }
                if (optionsCard != null && footerRow != null) {
                    optionsCard.removeView(form.scanNoSubfolders)
                    // SwitchMaterial 是「文字 + 轨道」一体画的：宽度给死，文字和 46dp 轨道才排得开；
                    // WRAP 会把轨道挤到文字边上、滑块和轨道错位。
                    form.scanNoSubfolders.layoutParams = LinearLayout.LayoutParams(
                        dp(210), dp(48)
                    )
                    form.scanNoSubfolders.setPadding(0, 0, 0, 0)
                    dressSwitchPill(form.scanNoSubfolders)
                    footerRow.gravity = android.view.Gravity.CENTER_VERTICAL
                    footerRow.addView(form.scanNoSubfolders, 0)
                    footerRow.addView(View(this).apply {
                        layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
                    }, 1)
                    optionsCard.visibility = View.GONE
                }
            }
        }
        fun paintSeg() {
            val on = form.shareType.selectedItemPosition
            segCells.forEachIndexed { index, cell ->
                // 稿 L286：`.btn,.addrow,.navpill,.seg .s{border-radius:999px}` ——
                // `.seg .s` 的 11px（L162）被这一条覆盖，所以四屏的分段都是**胶囊**。
                // 代码里原来照 L162 写成 11dp，和画面与环境页那颗胶囊两种形态并存。
                paintSegment(cell, index == on, dp(21))
            }
        }

        state?.let {
            form.shareType.setSelection(it.typePosition)
            form.shareAddress.setText(it.address)
            form.shareUser.setText(it.user)
            form.sharePass.setText(it.pass)
            form.scanNoSubfolders.isChecked = it.noSubfolders
        }

        form.shareType.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(
                parent: AdapterView<*>?, view: View?, position: Int, id: Long
            ) {
                syncFormForType()
                paintSeg()
            }

            override fun onNothingSelected(parent: AdapterView<*>?) = Unit
        }
        form.scanButton.setOnClickListener { connectAndBrowse() }
        form.addSourceCancel.setOnClickListener { dismissAddDialog() }
        dialog.setOnDismissListener {
            // 返回键 / 点外面收掉对话框也走这里，只清引用，状态条内容不动。
            addBinding = null
            addDialog = null
        }
        syncFormForType()
        paintSeg()
        // 开关跟主题走（`styleSettingsPages` 里同一套），这里是同一支开关的独立入口。
        form.scanNoSubfolders.thumbTintList = switchThumbTint()
        form.scanNoSubfolders.trackTintList = switchTrackTint()
        dialog.show()
    }

    // ---------------------------------------------------------------- 表单

    /** 与 arrays.xml 的 share_types 顺序一一对应；FTP 与本地视频都不在这里。 */
    private fun sourceTypeAt(position: Int): SourceType? = when (position) {
        0 -> SourceType.SMB
        1 -> SourceType.WEBDAV
        2 -> SourceType.HTTP
        3 -> SourceType.DLNA
        else -> null
    }

    /** 类型一变，输入框该不该出现、提示写什么都跟着变。DLNA 不需要地址也不需要账号。 */
    private fun syncFormForType() {
        val form = addBinding ?: return
        val type = sourceTypeAt(form.shareType.selectedItemPosition)
        val needsAddress = type != SourceType.DLNA && type != SourceType.LOCAL
        form.addressBlock.visibility = if (needsAddress) View.VISIBLE else View.GONE
        form.addressHelp.visibility = if (needsAddress && !addFormLandscape) View.VISIBLE else View.GONE
        form.addAccountLabel.visibility = if (needsAddress) View.VISIBLE else View.GONE
        form.addAccountBlock.visibility = if (needsAddress) View.VISIBLE else View.GONE
        form.shareAddress.hint = SourceAddress.hint(type)
        form.addressHelp.text = SourceAddress.help(type)
    }

    // V2.5：空闲/就绪跟随主题，扫描中（琥珀）与错误（红）是状态语义，跨主题固定。
    private fun statusColor(status: Status): Int = when (status) {
        Status.IDLE -> grColor(R.attr.gr_muted)
        Status.BUSY -> grColor(R.attr.gr_busy)
        Status.OK -> grColor(R.attr.gr_accent)
        Status.ERR -> grColor(R.attr.gr_err)
    }

    /**
     * 四态共用同一块区域：颜色、圆点、chip 一起变，位置永远不动。
     *
     * V2.18：最后画的那一条要记下来。横竖屏切换会换掉整套 view，
     * 不记的话旋转之后状态条就是一片空白——真机反馈「转横屏之后内容会消失，
     * 切回竖屏也不正常」就是这么来的。
     * V2.45：空闲时整块隐藏；点击动作也随状态一起记住，旋转后照样能点开崩溃详情。
     */
    private fun renderStatus(
        status: Status,
        title: String,
        detail: String,
        chip: String,
        action: (() -> Unit)? = null
    ) {
        lastStatus = StatusLine(status, title, detail, chip, action)
        applyStatus(lastStatus!!)
    }

    private fun applyStatus(line: StatusLine) {
        val color = statusColor(line.status)
        binding.statusDot.background?.mutate()?.setTint(color)
        binding.statusChip.background?.mutate()?.setTint(color)
        binding.statusChip.setTextColor(color)
        binding.statusTitle.text = line.title
        binding.statusDetail.text = line.detail
        binding.statusChip.text = line.chip
        binding.statusBar.visibility =
            if (line.status == Status.IDLE) View.GONE else View.VISIBLE
        // 3.0.6 / 稿 C、D：列表里已经画了扫描条或失败条时，顶部 statusBar 不重复亮第二条。
        if (line.status != Status.IDLE && hasListStatusStrip()) {
            binding.statusBar.visibility = View.GONE
        }
        binding.statusBar.setOnClickListener(
            if (line.action != null) View.OnClickListener { line.action?.invoke() } else null
        )
        // 加片库对话框开着时，状态条在它背后。忙 / 出错必须就地写一份，
        // 否则用户只会看到一个灰掉的按钮，不知道发生了什么。
        addBinding?.let { form ->
            val inDialog = line.status == Status.BUSY || line.status == Status.ERR
            form.addSourceNote.visibility = if (inDialog) View.VISIBLE else View.GONE
            form.addSourceNote.text = if (inDialog) "${line.title} · ${line.detail}" else ""
            form.addSourceNote.setTextColor(color)
        }
    }

    private data class StatusLine(
        val status: Status,
        val title: String,
        val detail: String,
        val chip: String,
        val action: (() -> Unit)? = null
    )

    private fun setBusy(busy: Boolean, detail: String = "") {
        addBinding?.scanButton?.isEnabled = !busy
        if (busy) {
            addBinding?.scanButton?.text = getString(R.string.setup_scan_busy)
            renderStatus(Status.BUSY, "正在处理…", detail, "进行中")
        } else {
            addBinding?.scanButton?.text = getString(R.string.setup_scan)
        }
    }

    // ------------------------------------------------------------ 添加片库

    private fun connectAndBrowse() {
        val form = addBinding ?: return
        val type = sourceTypeAt(form.shareType.selectedItemPosition)
        if (type == null) {
            renderStatus(Status.ERR, "先选一种设备", "从上面的列表里挑一个。", "未选")
            return
        }
        prefillKnownCredentials()
        val raw = form.shareAddress.text.toString().trim()
        val user = form.shareUser.text.toString().trim()
        val pass = form.sharePass.text.toString()
        // 对话框在选完文件夹时就关掉了，递归范围要在这一刻记下来。
        pendingRecursive = !form.scanNoSubfolders.isChecked
        val creds = SmbCredentials(user, pass)
        setBusy(true, "正在连接 ${raw.ifBlank { "这台设备" }}…")

        lifecycleScope.launch {
            try {
                val state = browser.root(type, raw, creds)
                // 选文件夹是另一层对话框：先把加片库这层收掉，别叠两层。
                dismissAddDialog()
                renderStatus(
                    Status.OK,
                    "已连上，选一个文件夹",
                    "在列表里点进目录，然后按「就用这一层」。",
                    "选文件夹"
                )
                showFolderDialog(state, creds) { chosen ->
                    saveNew(type, chosen, user, pass, pendingRecursive)
                }
            } catch (error: Exception) {
                renderStatus(
                    Status.ERR,
                    "没连上",
                    error.message ?: "检查 IP、Wi-Fi 和账号密码；也可以直接粘贴完整地址。",
                    "需检查"
                )
            } finally {
                setBusy(false)
            }
        }
    }

    private fun saveNew(
        type: SourceType,
        state: BrowseState,
        user: String,
        pass: String,
        recursive: Boolean
    ) {
        setBusy(true, "正在保存「${state.displayName}」…")
        lifecycleScope.launch {
            val entity = withContext(Dispatchers.IO) {
                // alpha35 / 数据层：`source` 表没有唯一约束，按 type + address + recursive 判重，零迁移风险。
                val duplicate = currentSources.firstOrNull {
                    it.type == type.name && it.address == state.address &&
                        it.recursive == recursive
                }
                if (duplicate != null) {
                    val refreshed = duplicate.copy(displayName = state.displayName)
                    if (refreshed != duplicate) database.sourceDao().update(refreshed)
                    return@withContext refreshed
                }
                // V2.17：同一台设备上再开一个文件夹时，不必再造一份凭证。
                val reusable = currentSources.firstOrNull {
                    it.type == type.name && it.credentialRef.isNotBlank() &&
                        parseUncFull(it.address).first ==
                        parseUncFull(state.address).first &&
                        decodeCredentials(credentials.get(it.credentialRef)).let { known ->
                            known.user == user && known.password == pass
                        }
                }?.credentialRef.orEmpty()
                val alias = when {
                    reusable.isNotBlank() -> reusable
                    user.isNotBlank() || pass.isNotEmpty() -> credentials.put(
                        "src_${type.name.lowercase()}_${System.currentTimeMillis()}",
                        encodeCredentials(user, pass)
                    )
                    else -> ""
                }
                val created = SourceEntity(
                    type = type.name,
                    address = state.address,
                    displayName = state.displayName,
                    credentialRef = alias,
                    recursive = recursive
                )
                val id = database.sourceDao().upsert(created)
                markSourcesEmptied(false)
                created.copy(id = id)
            }
            setBusy(false)
            hideTopStatusNow()
            // 3.0.6 / 稿 C：首次扫描交给首页统一队列，只画一条 52dp 状态条；进度与卡片变色同 rescan。
            enqueueHomeScan(entity, forceRefresh = false)
        }
    }

    // -------------------------------------------------------------- 选文件夹

    /** 深色对话框：自定义视图自带背景，不依赖系统按钮栏配色。 */
    /**
     * V2.34 / B13 补齐：戴镜前的设置，目前只有瞳距一项。
     *
     * 为什么补在平面层：`VrSettings.ipdHalfMm` 已经是全工程唯一真相源（0.5mm 整数），
     * VR 内那条「边看边调」是为「看着画面调」设计的补救路径；但瞳距本身是戴镜前
     * 就该定好的参数——手机屏能看见、能拖、不用摸着侧键猜。
     *
     * 写盘走 `SettingsRepository.update()`（它顺带完成 `ipd_mm` → `ipd_half_mm` 迁移）；
     * `VrActivity.onCreate` 每次都新建一份 repository，所以这里改完直接进 VR 就生效，
     * 不需要重启，也不存在两套缓存。
     */
    /**
     * 2.7.0：设置从「一个长弹窗」改成「目录 + 分组」。
     *
     * 为什么分页而不是继续加长：一千多行的单页设置里，找「亮度」要滑三次，
     * 而每一组本来就是一个心智对象（外观、画面、界面、手势、播放）。
     *
     * 实现上按**控件本身**认组：每组认一个起始控件，视图原地搬进分组容器，
     * id 一个都没变，所以原来那几百行接线不用跟着改——
     * 换布局最怕的是「改一处、错五处」，这条路把改动面压在一处。
     */
    /** 设置导航的控制面：`open(分组序号)` 进子页，`back()` 处理系统返回键。 */
    private class SettingsNav(val open: (Int) -> Unit, val back: () -> Boolean)

    /**
     * 2.7.0-rc4：强调色卡片清单。
     *
     * 稿 `phone-ui.html` 的 `.theme`：一行 64dp、26dp 色块、名称 15sp/600、右侧 20dp 勾；
     * 选中态是「描边 + 勾」两件事，不只靠颜色（四张卡并排时颜色差异<看不出选中）。
     *
     * 上一版这块是「一排三枚按钮」，布局后来改成卡片容器 `themeCards`，Kotlin 没跟上，
     * 于是卡片区永远是空的；点任何东西都不会换主题。卡是按 `ThemeStore.ids` 生成的，
     * 加一支强调色不用改布局。
     */
    /**
     * 2.7.0-rc6：强调色改成**一行色标**。
     *
     * 上一版是四行卡片（64dp × 4），一屏里四行只为选一支笔，占掉大半屏；
     * 色标一行就能看全四支，选中态靠**环 + 勾**表达，不依赖颜色深浅。
     * 名字放在圆点下面（11sp）：色标本身是色相，名字只作确认。
     */
    /** 开关的圆点：开 = 强调色，关 = muted。见 `styleSettingsPages` 里的说明。 */
    private fun switchThumbTint(): ColorStateList = ColorStateList(
        arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
        intArrayOf(grColor(R.attr.gr_accent), grColor(R.attr.gr_muted))
    )

    /** 开关的轨道：开 = 强调色 35%，关 = 边框色。 */
    private fun switchTrackTint(): ColorStateList {
        val accent = grColor(R.attr.gr_accent)
        return ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf((accent and 0x00FFFFFF) or (0x59 shl 24), grColor(R.attr.gr_border))
        )
    }

    /**
     * 当前强调色的名字。目录页「外观」那一行的读数和外观页的色标名同一份映射。
     */
    private fun accentName(): String = getString(
        when (ThemeStore.of(this)) {
            ThemeStore.CYAN -> R.string.settings_theme_cyan
            ThemeStore.AMBER -> R.string.settings_theme_amber
            ThemeStore.INDIGO -> R.string.settings_theme_indigo
            else -> R.string.settings_theme_vision
        }
    )

    private fun buildThemeSwatches(view: DialogSettingsBinding, dialog: AlertDialog) {
        val labelOf = { id: String ->
            getString(
                when (id) {
                    ThemeStore.CYAN -> R.string.settings_theme_cyan
                    ThemeStore.AMBER -> R.string.settings_theme_amber
                    ThemeStore.INDIGO -> R.string.settings_theme_indigo
                    else -> R.string.settings_theme_vision
                }
            )
        }
        val density = resources.displayMetrics.density
        fun dp(value: Int): Int = (value * density).toInt()
        val row = view.themeCards
        row.removeAllViews()
        row.orientation = LinearLayout.HORIZONTAL
        val current = ThemeStore.of(this)

        ThemeStore.ids.forEach { id ->
            val on = id == current
            val swatch = ThemeStore.accentColorOf(this, id)
            val cell = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    1f
                )
                isClickable = true
                isFocusable = true
                // 稿 `.swt` 自己没有上下内距：那 14/6 属于 `.swtr` 行（见 dialog_settings.xml）。
                setPadding(0, 0, 0, 0)
                // 2.8.5：色环 52dp 但整格可点是 42dp 高，纵向补到 48dp。
                padTouchHeight(this)
            }
            // 环：选中 2dp 强调色，未选 1dp 描边。环本身不填色，色块才是颜色。
            val ring = android.widget.FrameLayout(this).apply {
                layoutParams = LinearLayout.LayoutParams(dp(52), dp(52))
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(Color.TRANSPARENT)
                    setStroke(
                        dp(if (on) 2 else 1).coerceAtLeast(1),
                        grColor(if (on) R.attr.gr_accent else R.attr.gr_border)
                    )
                }
            }
            ring.addView(View(this).apply {
                background = GradientDrawable().apply {
                    shape = GradientDrawable.OVAL
                    setColor(swatch)
                }
                layoutParams = android.widget.FrameLayout.LayoutParams(
                    dp(38),
                    dp(38),
                    android.view.Gravity.CENTER
                )
            })
            if (on) {
                // 勾压在色块上：亮色块（暗场的中性白、浅底的琥珀）用深色勾，其余用白勾。
                // 2.7.6：**自绘折线**，不再放「✓」字符。字体里没有 U+2713 时它画出来是空白，
                // 选中态就只剩环粗细这点差别（浅色主题下 2dp 与 1dp 肉眼分不出），
                // 实测像素：选中块的矩形里一个白像素都没有。
                val ink = if (isLightColor(swatch)) 0xFF101B28.toInt() else Color.WHITE
                ring.addView(object : View(this) {
                    val stroke = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                        style = android.graphics.Paint.Style.STROKE
                        strokeWidth = (2.5f * density)
                        strokeCap = android.graphics.Paint.Cap.ROUND
                        strokeJoin = android.graphics.Paint.Join.ROUND
                        color = ink
                    }

                    override fun onDraw(canvas: android.graphics.Canvas) {
                        val w = width.toFloat()
                        val h = height.toFloat()
                        val path = android.graphics.Path().apply {
                            moveTo(w * 0.30f, h * 0.52f)
                            lineTo(w * 0.44f, h * 0.66f)
                            lineTo(w * 0.71f, h * 0.36f)
                        }
                        canvas.drawPath(path, stroke)
                    }

                    init {
                        layoutParams = android.widget.FrameLayout.LayoutParams(
                            dp(38),
                            dp(38),
                            android.view.Gravity.CENTER
                        )
                    }
                })
            }
            cell.addView(ring)
            cell.addView(TextView(this).apply {
                text = labelOf(id)
                // 自己声明档位（12sp 常规 muted），不进 XML 那套按字号分类：分类会把它抬到
                // 13sp，行盒就不再是稿面的 14.4，整块高出 1.8。
                tag = TAG_TYPED
                textSize = 12f
                includeFontPadding = false
                applyCssLineHeight(14.4f)
                setTextColor(grColor(if (on) R.attr.gr_accent else R.attr.gr_muted))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(11) }
            })
            cell.setOnClickListener {
                if (ThemeStore.of(this) == id) return@setOnClickListener
                ThemeStore.set(this, id)
                RunLog.append("ui", "强调色 → ${labelOf(id)}")
                swapTheme(SETTINGS_PAGE_APPEARANCE)
            }
            row.addView(cell)
        }
    }

    /** 相对亮度：决定压在上面的勾用白还是用深色。 */
    private fun isLightColor(color: Int): Boolean {
        val r = ((color shr 16) and 0xFF) / 255f
        val g = ((color shr 8) and 0xFF) / 255f
        val b = (color and 0xFF) / 255f
        return 0.299f * r + 0.587f * g + 0.114f * b > 0.62f
    }

    /**
     * 换主题的统一出口：窗口不销毁，只换内容。
     *
     * 颜色是 `?attr` 在 inflate 时解析的，所以换主题必须重新 inflate；但从 rc3 到 rc5
     * 一直用 `recreate` 重建，实测 tap 之后有 7–9 帧（≈230–300ms）屏幕上只剩底页，
     * 中间还夹着 `WindowLeaked`（弹层 DecorView 没被收走）。根因不在「重建慢」，而在
     * 「弹层是一个独立窗口，重建一定先把它拆了」。
     *
     * 这一版不再拆窗：`setTheme` 之后重新 inflate 本页内容（在后面，用户看不见），
     * 再把**同一个**设置窗口的内容换成新主题的稿面。窗口自始至终存在，
     * 屏幕上任何一帧都有内容。
     */
    private fun swapTheme(page: Int) {
        val dialog = settingsDialog
        // 外观的颜色都从这里重新解析。
        ThemeStore.apply(this)
        // 主题属性的 drawable（bg_grp / bg_setup_box …）在 Resources 里只解析一次，
        // 换档后 setBackgroundResource 拿回来的还是上一档那份（实机：浅色→深色，整页白卡）。
        // 先让 Resources 丢掉缓存，再按新主题重新 inflate。
        @Suppress("DEPRECATION")
        resources.updateConfiguration(resources.configuration, resources.displayMetrics)
        window?.setBackgroundDrawable(ColorDrawable(grColor(R.attr.gr_bg)))
        binding = ActivitySetupBinding.inflate(layoutInflater)
        setContentView(binding.root)
        applySystemBarInsets(binding.root)
        bindViews()
        // 重新 bind 之后这些内容不会自己回来：按最后一份状态重画。
        lastStatus?.let { applyStatus(it) }
        renderSources(currentSources)
        setUpdate(updateState, updateDetailText)
        if (dialog != null) showSettings(page, reuse = dialog)
    }
    /**
     * 2.7.0 正式版：设置子页的「容器 + 排印」只在这一处定义。
     *
     * 上一版每个子页各写各的：有的控件包在卡里、有的直接躺在页面上；行名 13sp、
     * 读数 15/16sp——读数比行名还大，层级是颠倒的。这一版收成一套：
     *   一类一卡（卡 = 抬升面 + 1dp 边 + 16 圆角，行间只留 1dp 分隔线）
     *   行名 16/700 · 读数与说明 12 · 步进值 13/700 · 分段与输入 13
     * 判定靠**改写前**记下的原字号与原字重：改完就分不清「这是行名还是读数」了。
     */
    /**
     * 按稿的 CSS 行高给 TextView 定行距。
     *
     * Android 的 `setLineSpacing(0, 1.55f)` 乘的是**字体自带行高**（12sp ≈ 14.1dp），得到
     * 约 21.8dp；稿的 `line-height:1.55` 乘的是 fontSize，得到 18.6dp。差 3.2dp 一行，
     * 两行就 6.4、四行就 12.8——「说明总比稿高」这一族（外观卡 1、关于卡）的根因就在这里。
     * 这里按 CSS 口径反算附加行距：extra = 目标行高 − 字体行高，倍率固定 1。
     */
    private fun TextView.applyCssLineHeight(dp: Float) {
        // 2026-12-21：稿的 line-height 是「行盒 = fontSize × 倍率」，与行数无关。
        // Android 的 setLineSpacing 是「在字身之上额外加」，首行盒与后续行还不一样高，
        // 一个 extra 补不平 1/2/3/4 行（about −1.6、uiop −1.4、upd +1.8 的残差全出自这里）。
        // 改用 LineHeightSpan：直接把每一行的 ascent/descent 撑到「目标行高」，
        // 行数由谁决定都一样，N 行恒等于 N × 目标行高。
        val linePx = Math.round(dp * resources.displayMetrics.density).toInt()
        val src = text ?: return
        includeFontPadding = false
        setLineSpacing(0f, 1f)
        minimumHeight = 0
        text = android.text.SpannableStringBuilder(src).apply {
            setSpan(
                CssLineHeightSpan(linePx), 0, length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
    }

    /** 把单行行盒钉成 [linePx]：字身高度不够就等分补到 ascent / descent 上。 */
    private class CssLineHeightSpan(private val linePx: Int) :
        android.text.style.LineHeightSpan {
        override fun chooseHeight(
            text: CharSequence, start: Int, end: Int, spanstartv: Int, v: Int,
            fm: android.graphics.Paint.FontMetricsInt
        ) {
            val origin = fm.descent - fm.ascent
            val extra = linePx - origin
            if (extra <= 0) return
            fm.ascent -= (extra + 1) / 2
            fm.descent += extra / 2
        }
    }

    private fun styleSettingsPages(pageBoxes: List<LinearLayout>, titles: List<String>) {
        val density = resources.displayMetrics.density
        val scaled = resources.displayMetrics.scaledDensity
        fun px(value: Int): Int = (value * density).toInt()

        fun walk(node: View, action: (View) -> Unit) {
            action(node)
            if (node is ViewGroup) for (i in 0 until node.childCount) walk(node.getChildAt(i), action)
        }

        // 三档卡栈只在「画面与环境」这一页重建；进来先把旧引用清掉。
        // 必须是「整轮重建前清一次」——放在每页开头会把前面页刚建好的栈清空
        // （env 是第 2 页，后面 3~6 页每页都来清一次，等于全清）。
        phoneTabWraps.indices.forEach { phoneTabWraps[it] = null }
        pageBoxes.forEachIndexed { pageIndex, box ->
            val pageTitle = titles.getOrNull(pageIndex).orEmpty()
            val orig = HashMap<View, Float>()
            val origBold = HashMap<View, Boolean>()
            walk(box) { v ->
                if (v is TextView) {
                    orig[v] = v.textSize / scaled
                    origBold[v] = v.typeface?.isBold == true
                }
            }
            // 「强调色」这类页内小标题稿里没有：卡里的内容自己就说清楚了。
            walk(box) { v ->
                if (v is TextView && v.text?.toString() == getString(R.string.settings_theme_title)) {
                    v.visibility = View.GONE
                }
            }
            val kids = (0 until box.childCount).map { box.getChildAt(it) }
            box.removeAllViews()
            // 稿 `.body{padding:6px 20px 0}` + `.body.pad{padding-top:10px}`：
            // 页级左右内距 20、卡内行内距 16（`.itm{padding:9px 16px 12px}`），
            // 所以卡宽 = 412 − 40 = 372、卡左沿 x=20。外层容器横向不给内距。
            // 稿 `.body{padding:6px 20px 0}` 被 `.body.pad{padding-top:10px}` 覆盖成 10，
            // 第一张 `.grp` 自带 `margin-top:12px`，所以卡 1 顶 = 分隔线 + 22。
            box.setPadding(px(20), px(10), px(20), px(24))

            var card: LinearLayout? = null
            var rows = 0
            // 卡挂在哪：默认是页盒；重建视图三档时临时指向那一档的栈。
            var cardsParent: ViewGroup = box
            // 三档栈自己带 12dp 上间距（=稿 `.grp + .grp{margin-top:12px}`），
            // 栈里的**第一张**卡不能再带一次，否则卡高与卡间距都会多出这 12
            // （env 屏实测 卡2 高 +11.8、卡1↔卡2 间距 −12）。
            var skipCardTop = false
            fun startCard() {
                val top = if (skipCardTop) 0 else px(12)
                skipCardTop = false
                val next = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    background = cardBackground()
                    clipToOutline = true
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { topMargin = top }
                }
                cardsParent.addView(next)
                card = next
                rows = 0
            }
            fun addRow(node: View, noteAfter: Boolean = false) {
                if (card == null) startCard()
                // 瞳距卡（XML 里自带卡片背景的那块）本身是一张卡：不能当普通行塞进上一张卡，
                // 否则它的上边距会被清零、还会被插一条 1dp 分隔线，两卡就糊成一条。
                val ownCard = node.id == R.id.ipdCard
                // 线要不要占 1dp，取决于这一行在稿里是「定高」还是「被内容撑开」：
                //   定高（`.r{min-height:56px}`，border-box）—— 那条 1px 边线算在 56/64 里，
                //     线必须压在交界处，否则每行多 1.1（env +5.2、show 卡 2 −5.7 的镜像）；
                //   被内容撑开（`.itm{padding:9px 16px 12px}`、滑轨行）—— 边线加在盒子外面，
                //     线就得真占 1dp，否则整行矮 1.1（uiop 卡 1、show 卡 1 的滑轨行）。
                val itmPage = pageTitle == getString(R.string.settings_page_ui)
                var hasTrack = false
                walk(node) { v ->
                    if (v is android.widget.SeekBar || v is com.google.android.material.slider.Slider) {
                        hasTrack = true
                    }
                }
                if (rows > 0 && !ownCard) {
                    card!!.addView(dividerLineFor(overlap = !(itmPage || hasTrack)))
                }
                // 稿里瞳距是**独立的第二张卡**（两个 `.grp` 之间 12px）：它必须挂在页盒上，
                // 不能塞进上一张卡里当子节点，否则两卡间距只有 9、卡 1 的圆角还会压在它背后。
                // 强调色那一行自带 `.swtrow{margin-top:8px}`，这里不能清零。
                val keepTop = node.id == R.id.themeCards
                (node.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                    if (ownCard) px(12) else if (keepTop) px(8) else 0
                if (node is LinearLayout) {
                    // 强调色那一行不是 `.itm`：稿 `.swtr{padding:14px 16px 6px}`。
                    if (node.id == R.id.themeCards) {
                        node.setPadding(px(16), px(14), px(16), px(6))
                    } else {
                    // 稿 `.itm{padding:9px 16px 12px}`：那 12px 下内距在说明**下面**。
                    // 行后紧跟说明时把下内距挪给说明，否则说明会被顶低 11px。
                    node.setPadding(px(16), px(9), px(16), if (noteAfter) 0 else px(12))
                    // 稿 `.ir{min-height:46px}` 是**行内那一层**的高度，`.itm` 的 9/12 上下内距
                    // 在它外面：行整高 67。minimumHeight 含 padding，所以要 46+9+12。
                    // 之前按 68 撑（差 1）、后来误按 46 撑（矮 21），两次都错在这层关系上。
                    // 稿的 46 是 `.itm > .ir` 这一层的高度，行整体 = 9+46+12 = 67；
                    // 说明接在后面时下内距归说明，即 9+46 = 55。minimumHeight 含 padding，所以直接给整高。
                    val want = px(if (noteAfter) 55 else 67)
                    if (node.minimumHeight < want) node.minimumHeight = want
                    }
                }
                if (ownCard) {
                    // 瞳距卡自带的那段说明走不到 addNote（它在 XML 里、整卡只当一行挂上来）：
                    // 稿 `.itm .note{margin-top:7px;line-height:19px;padding:0 16px 14px}`，
                    // 原来 XML 是 paddingTop 6 + lineSpacingExtra 3、没有下内距，
                    // 实测 43.4（稿 52），整卡因此矮 8.6（alpha13 实测 −16.9 里的一块）。
                    walk(node) { v ->
                        if (v is TextView && v.text?.toString() == getString(R.string.settings_ipd_note)) {
                            // 先把字号定到稿的 12px，行距才是按 12 量的。
                            v.textSize = 12f
                            // 这段说明挂在 `.itm` 里，而 `.itm` 自己已经给了 16 左右内距；
                            // 再补 16 就成 32，实测左缘落在 139px、与同卡标题的 96px 差 43px
                            // （16dp × 2.63）。同页别的说明走 addNote 挂在卡层、自带 16，
                            // 两边都对齐 96。这里只留底部 14（稿 `.itm .note` 的下内距）。
                            v.setPadding(0, 0, 0, px(14))
                            v.applyCssLineHeight(19f)
                            (v.layoutParams as? LinearLayout.LayoutParams)?.topMargin = px(7)
                        }
                    }
                    box.addView(node)
                    card = null
                    rows = 0
                } else {
                    card!!.addView(node)
                    rows++
                }
            }
            fun addNote(
                node: TextView,
                midCard: Boolean = false,
                insideItem: Boolean = false,
                topDp: Int? = null,
                // 稿里说明的行距分两档：.grp .note 是 13px×1.55 = 20.15，
                // .itm .note 是 19。绝大多数说明走 19，只有强调色卡那条按 20.15。
                lineDp: Float = 19f
            ) {
                if (card == null) startCard()
                // 稿的说明有两种挂法，下内距不一样：
                //   `.grp .note{padding:0 16px 14px}` —— 直接挂在卡上，收尾只留 14；
                //   `.itm .note` 挂在 `界面与操作` 的条目里，条目自己还有 `padding-bottom:12`
                //   —— 所以那一页的说明下面要 14 + 12 = 26。
                // 夹在两行之间还没收尾的说明（midCard）改用 `.grp .note` 的 10（稿 Q 卡 3）。
                // insideItem 必须**压过** midCard：稿 P 的说明夹在条目之间，但它的 12 下内距
                // 属于条目、不属于「未收尾」，按 midCard 取 10 会少 16（alpha13 实测 −14.4）。
                node.setPadding(
                    px(16), 0, px(16),
                    px(if (insideItem) 26 else if (midCard) 10 else 14)
                )
                // 稿 `.itm .note{line-height:19px}`：按 CSS 口径反算附加行距。
                node.applyCssLineHeight(lineDp)
                // 稿 `.grp .note{padding-top:2px}`、`.itm .note{margin-top:7px}`、
                // 强调色那一段的说明紧贴 `.swtr` 的 6 下内距（无上间距）。
                (node.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                    px(topDp ?: if (insideItem) 7 else 2)
                card!!.addView(node)
            }
            fun addSection(node: TextView) {
                startCard()
                node.setPadding(px(16), px(14), px(16), px(2))
                card!!.addView(node)
            }

            fun isNote(child: View): Boolean {
                if (child !is TextView) return false
                // XML 里有些说明是 visibility=gone 的旧文案，字号仍是 11sp：
                // 不排除掉就会把上一行判成「后面有说明」，该行的 12px 下内距被抹掉、行高掉 12。
                if (child.visibility != View.VISIBLE) return false
                // 空白的 11sp 占位 TextView 也会命中字号判据，会把上一行误判成「后面有说明」，
                // 下内距被抹成 0、行高掉 12。必须有实文才算说明。
                if (child.text.isNullOrBlank()) return false
                if (child.text?.toString() == pageTitle) return false
                return (orig[child] ?: 99f) <= 11.6f
            }
            // 2.8.2：正文重建改成可递归的 emit —— 视图三档（2D / 球面 / 鱼眼）要各自
            // 建成一个独立的卡栈，页签只切这几个栈的可见性。
            // 老做法按「行组」把 2D 那四行摊进卡里，另外两档在 XML 里是 GONE，被下面
            // 第一条 `visibility != VISIBLE` 整组跳过：视图根本不在树上，页签点得动、
            // 内容却不换（实机 1080×2400：点「球面」仍是 2D 的 场景/形状/张角/尺寸）。
            var emit: (View, Boolean, Int, Boolean) -> Unit = { _, _, _, _ -> }
            fun emitRange(list: List<View>) {
                list.forEachIndexed { index, child ->
                    emit(
                        child,
                        list.getOrNull(index + 1)?.let { isNote(it) } == true,
                        list.getOrNull(index - 1)?.id ?: View.NO_ID,
                        index < list.lastIndex
                    )
                }
            }
            emit = { child, noteAfter, prevId, hasNext ->
                val size = orig[child] ?: 0f
                val bold = origBold[child] == true
                // 稿上「一类一卡」：XML 里那个占位 View 只负责断卡，自己不成行。
                val bareView = child is View && child !is ViewGroup && child !is TextView
                when {
                    // 三档视图各自一栈：**必须排在最前面**，因为球面/鱼眼两组在 XML 里是
                    // GONE，掉进下面第一条就会被整组跳过（这正是 2.8.1 及以前的病根）。
                    // 卡仍按同一套 startCard 建，只是挂在那一档的栈里。
                    // 先摘干净再逐个 emit —— 移动视图时父层会顺手把它从原容器里删掉，
                    // 边遍历边移除会漏项。
                    child is LinearLayout && (
                        child.id == R.id.viewGroup2d ||
                            child.id == R.id.viewGroupSphere ||
                            child.id == R.id.viewGroupFish
                        ) -> {
                        val slot = when (child.id) {
                            R.id.viewGroup2d -> 0
                            R.id.viewGroupSphere -> 1
                            else -> 2
                        }
                        val wrap = LinearLayout(this@SetupActivity).apply {
                            orientation = LinearLayout.VERTICAL
                            // 12dp 上间距记在**栈**上，不落在栈里的第一张卡上：
                            // 栈本身没有背景，量卡高/卡间距时它不会被当成一张卡而多数一次 12。
                            layoutParams = LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT,
                                LinearLayout.LayoutParams.WRAP_CONTENT
                            ).apply { topMargin = px(12) }
                        }
                        box.addView(wrap)
                        val outer = cardsParent
                        cardsParent = wrap
                        card = null
                        rows = 0
                        skipCardTop = true
                        val inner = (0 until child.childCount).map { child.getChildAt(it) }
                        child.removeAllViews()
                        emitRange(inner)
                        card = null
                        rows = 0
                        cardsParent = outer
                        wrap.visibility = if (slot == 0) View.VISIBLE else View.GONE
                        phoneTabWraps[slot] = wrap
                    }
                    // 隐藏的旧控件不参与重建：既不占行、也不影响上一行的下内距。
                    child.visibility != View.VISIBLE -> Unit
                    child is View && child.id == R.id.cardBreak -> startCard()
                    // XML 里的 1dp 分隔线、顶部留白都是装饰：稿的行距由卡内分隔线统一给，
                    // 这些裸 View 塞进行里只会变成一条空白行。
                    bareView -> Unit
                    // 顶栏已经写着这一页的名字，页内不再重复一遍。
                    child is TextView && child.text?.toString() == pageTitle -> Unit
                    child is TextView && size <= 11.6f -> addNote(
                        child,
                        midCard = hasNext,
                        // 稿里说明挂在 `.itm` 里的只有「界面与操作」这一页（P）：它的
                        // 说明下面还有条目的 12px 下内距，收尾要 26 而不是 14。
                        insideItem = pageTitle == getString(R.string.settings_page_ui),
                        // 强调色卡：说明紧贴 `.swtr` 的 6 下内距，稿里没有上间距。
                        topDp = if (prevId == R.id.themeCards) 0 else null,
                        lineDp = if (prevId == R.id.themeCards) 20.15f else 19f
                    )
                    child is TextView && size <= 12.6f -> addSection(child)
                    child is TextView && size <= 14.6f && bold -> addSection(child)
                    // 多行并成一块的分组（env 卡 1 的 场景/银幕形状/张角/画面尺寸）：稿是
                    // 四个 `.r`、每行自带 `border-top:1px`；机侧原来整块当一个子容器塞进
                    // 卡里，四行之间一条线都没有、行高也不吃 −1 的边线（alpha13 实测 +1.8）。
                    child is LinearLayout && child.id != R.id.ipdCard &&
                        child.id != R.id.themeCards &&
                        child.childCount >= 2 &&
                        (0 until child.childCount).all { child.getChildAt(it) is LinearLayout } -> {
                        val inner = (0 until child.childCount).map { child.getChildAt(it) }
                        child.removeAllViews()
                        // 这些是稿里的 `.r` 行（min-height 56/64），不是 `.itm` 条目：
                        // 不能套 addRow 的 67 撑高，只让出边线那 1dp。
                        inner.forEach { r ->
                            if (card == null) startCard()
                            if (rows > 0) {
                                // `.r` 行：线压在交界处，行高 56/64 里已含它。
                                card!!.addView(dividerLineFor(overlap = true))
                            }
                            (r.layoutParams as? LinearLayout.LayoutParams)?.topMargin = 0
                            // 稿 `.grp .segr{padding:12px 16px}`：段选那一行上下各 12，不是 0。
                            // 少了这 12 的上下内距，画面与环境卡 1 就比稿矮 3.4（页签 42 撑不出 56）。
                            val segRow = r.findViewById<View>(R.id.viewTab2d) != null
                            r.setPadding(px(16), if (segRow) px(12) else 0, px(16), if (segRow) px(12) else 0)
                            card!!.addView(r)
                            rows++
                        }
                    }
                    else -> addRow(child, noteAfter)
                }
            }
            emitRange(kids)
            if (card == null) startCard()

            // ── 排印 ────────────────────────────────────────────────
            walk(box) { v ->
                if (v !is TextView) return@walk
                val size = orig[v] ?: return@walk
                // 品牌行自带 16/700，不参与这套改排（16sp 粗体会被当成旧读数压成 12）。
                if (v.tag == TAG_TYPED) return@walk
                // 头部动作那三行是 SwitchMaterial 自带的文字：它也是行名，
                // 走同一套 16/700 + 左右 16 内距（之前是 13sp 常规、文字贴卡边）。
                if (v is SwitchMaterial) {
                    v.textSize = 17f
                    v.setTypeface(v.typeface, Typeface.BOLD)
                    v.setTextColor(grColor(R.attr.gr_text))
                    v.setPadding(px(16), 0, px(16), 0)
                    if (v.minimumHeight < px(56)) v.minimumHeight = px(56)
                    return@walk
                }
                // 分段胶囊、色标、开关自带底色，按各自的形状走，不进这套字号。
                if (v.background != null) return@walk
                val bold = origBold[v] == true
                val idName = if (v.id == View.NO_ID) "" else
                    runCatching { resources.getResourceEntryName(v.id) }.getOrDefault("")
                when {
                    // 量程端点：稿 `.slx{font-size:11px}`，比说明再小一档；字体自带行距也让
                    // 11sp 撑到 16.4（稿 15），所以单独走一档并关掉 includeFontPadding。
                    idName == "ipdMin" || idName == "ipdMax" -> {
                        // 字号按稿 11px 会只有 13 高（稿 15），所以仍用 12sp，
                        // 只把字体自带的 includeFontPadding 去掉，行盒落到 14.6，
                        // 再补 0.4dp 到稿的 15（alpha13 实测比稿矮 0.9，瞳距卡因此再矮一档）。
                        v.textSize = 12.5f
                        v.includeFontPadding = false
                        if (v.minimumHeight < px(15)) v.minimumHeight = px(15)
                        v.gravity = android.view.Gravity.CENTER_VERTICAL
                        v.setTextColor(grColor(R.attr.gr_muted))
                    }
                    // 值：稿 `.stp .val` / `.ir .v` 13px(≈12sp) 粗体正文色
                    idName.endsWith("Value") -> {
                        v.textSize = 15f
                        v.setTypeface(v.typeface, Typeface.BOLD)
                        v.setTextColor(grColor(R.attr.gr_text))
                    }
                    // 行名：稿 `.ir > .k` 16px(≈15sp) 粗体正文色
                    bold && size >= 14f -> {
                        v.textSize = 17f
                        v.setTypeface(v.typeface, Typeface.BOLD)
                        v.setTextColor(grColor(R.attr.gr_text))
                    }
                    // 分段小标题：稿 `.segr` 13px 粗体，比行名小一档
                    bold -> {
                        v.textSize = 14f
                        v.setTypeface(v.typeface, Typeface.BOLD)
                        v.setTextColor(grColor(R.attr.gr_text))
                    }
                    // 说明：稿 `.itm .note` 12px 常规 muted
                    size <= 12.6f -> {
                        v.textSize = 13f
                        v.setTypeface(v.typeface, Typeface.NORMAL)
                        v.setTextColor(grColor(R.attr.gr_muted))
                    }
                    else -> {
                        v.textSize = 16.5f
                        v.setTypeface(v.typeface, Typeface.BOLD)
                        v.setTextColor(grColor(R.attr.gr_text))
                    }
                }
            }

            // ── 开关 ────────────────────────────────────────────────
            // Material 开关不跟着主题走：关态是棕灰轨道，跟这套深蓝面完全两套。
            // 开 = 强调色；关 = 边框色轨道 + muted 圆点（稿 `.sw` / `.sw.off`）。
            walk(box) { v ->
                if (v !is SwitchMaterial) return@walk
                v.thumbTintList = switchThumbTint()
                v.trackTintList = switchTrackTint()
            }

            // ── 步进与分段 ──────────────────────────────────────────
            walk(box) { v ->
                if (v !is com.google.android.material.button.MaterialButton) return@walk
                val idName = if (v.id == View.NO_ID) "" else
                    runCatching { resources.getResourceEntryName(v.id) }.getOrDefault("")
                val lp = v.layoutParams as? LinearLayout.LayoutParams
                when {
                    // ± 从 48dp 描边方按钮收成 30dp 圆（稿 `.stp .k`）。
                    idName.endsWith("Minus") || idName.endsWith("Plus") -> {
                        // 样式里的 minWidth/minHeight 会把 30dp 又撑回 48dp，先清零。
                        v.minWidth = 0
                        v.minimumWidth = 0
                        v.minHeight = 0
                        v.minimumHeight = 0
                        // weight 会把 width 顶掉：早先这几枚 ± 和标签一起放在
                        // weight=1 的行里，结果仍是半宽直角块（实机 2.7.1-alpha9）。
                        // 2.8.4：几何仍是稿面那颗 34dp 正圆。把视图拔高会连带把卡高顶出
                        // 稿值（2.8.4 首版 34×48 让「界面与操作」卡1 从 243 变 248dp，被
                        // 九屏数值对账当场拦下），所以命中区不靠改尺寸，靠
                        // padTouchHeight 在父容器上补：34dp 圆、48dp 可点。
                        lp?.apply { width = px(34); height = px(34); weight = 0f; marginStart = px(7) }
                        v.cornerRadius = px(34) / 2
                        v.strokeWidth = px(1)
                        v.strokeColor = ColorStateList.valueOf(grColor(R.attr.gr_step_stroke))
                        v.backgroundTintList = ColorStateList.valueOf(grColor(R.attr.gr_step_fill))
                        // 稿是 14px 线条图标（stroke 2、圆头），不是「+」「−」字形。
                        v.text = ""
                        v.icon = androidx.appcompat.content.res.AppCompatResources.getDrawable(
                            this,
                            if (idName.endsWith("Minus")) R.drawable.ic_step_minus else R.drawable.ic_step_plus
                        )
                        v.iconSize = px(14)
                        v.iconPadding = 0
                        v.iconGravity = com.google.android.material.button.MaterialButton.ICON_GRAVITY_TEXT_START
                        v.iconTint = ColorStateList.valueOf(grColor(R.attr.gr_text))
                        v.gravity = android.view.Gravity.CENTER
                        v.setTextColor(grColor(R.attr.gr_text))
                        v.setPadding(0, 0, 0, 0)
                    }
                    // 鱼眼四段预设与两段画幅形态的原样式已随 2.8.2 的「行 + 选择页」退场。
                }
            }
        }

        // ── 页级收口（必须在上面重建之后跑，否则内距和行高会被 addRow 覆盖回去）──
        // 稿的统一行：`.r{min-height:56px;padding:0 16px}`，行铺满卡宽（372）；
        // 头部动作三条与「银幕张角」是 64；分段条是 `.segr{padding:12px 16px}` + 42 高 chip = 66。
        // 这两页的行原来 48、还缩在分组的 16 内距里，行宽只剩 340、行尾箭头被裁在 359.6。
        pageBoxes.forEachIndexed { pageIndex, box ->
            val pageTitle = titles.getOrNull(pageIndex).orEmpty()
            val headPage = pageTitle == getString(R.string.settings_page_gesture)
            val viewPage = pageTitle == getString(R.string.settings_page_view)
            if (!headPage && !viewPage) return@forEachIndexed

            val scaledDensity = resources.displayMetrics.scaledDensity
            fun isTitle(v: View): Boolean =
                v is TextView && v.textSize / scaledDensity >= 15f

            // 一「行」= 直接挂着 16sp 行名（或开关）的那层；它的父层是分组容器，横向内距归零，
            // 行自己才有机会铺到卡边 372。分段条（三个 Button）不是行，保持 `.segr` 的 12/16。
            fun fixRows(holder: LinearLayout) {
                for (i in 0 until holder.childCount) {
                    val child = holder.getChildAt(i)
                    val lp = child.layoutParams as? LinearLayout.LayoutParams ?: continue
                    if (child is android.widget.CompoundButton) {
                        // 稿的行高是 border-box：`.r{min-height:56px;border-top:1px}` 的
                        // 1px 边线算在行高里；这条线压在交界处不占高，所以行就是 64。
                        lp.height = px(64)
                        child.layoutParams = lp
                        continue
                    }
                    if (child !is LinearLayout || child.childCount == 0) continue
                    var hasTitle = false
                    var hasSwitch = false
                    var hasStep = false
                    for (k in 0 until child.childCount) {
                        val g = child.getChildAt(k)
                        if (isTitle(g)) hasTitle = true
                        if (g is android.widget.CompoundButton) hasSwitch = true
                        if (g is android.widget.Button) hasStep = true
                    }
                    if (hasTitle || hasSwitch) {
                        lp.height = px(if (headPage || hasStep) 64 else 56)
                        // 稿的行与行只有一道 1px 分隔线，没有纵向间隙；XML 里行之间还带 6/8 外边距。
                        lp.topMargin = 0
                        lp.bottomMargin = 0
                        child.layoutParams = lp
                        for (k in 0 until child.childCount) {
                            val cell = child.getChildAt(k)
                            if (cell is android.widget.TextView && cell.text?.toString() == "›") {
                                // 行尾箭头用稿的 7×7 描边小箭头，不用「›」字形（字形占满 20dp、被裁）。
                                val arrow = android.widget.ImageView(this)
                                arrow.setImageResource(R.drawable.ic_chev_row)
                                arrow.scaleType = android.widget.ImageView.ScaleType.FIT_XY
                                arrow.layoutParams = LinearLayout.LayoutParams(px(9), px(9)).apply {
                                    marginStart = px(8)
                                }
                                child.removeView(cell)
                                child.addView(arrow)
                                break
                            }
                        }
                        // 分组容器原来的上下内距（实测 14.9 / 11.8）也归零：稿的行之间只有 1px 线。
                        holder.setPadding(0, 0, 0, 0)
                        child.setPadding(px(16), 0, px(16), 0)
                        child.gravity = android.view.Gravity.CENTER_VERTICAL
                    } else {
                        fixRows(child)
                    }
                }
            }

            for (c in 0 until box.childCount) {
                val cardNode = box.getChildAt(c) as? LinearLayout ?: continue
                fixRows(cardNode)
                // 稿 N 没有那句保底提示（`.cap` 明写「页面上不需要再写一句」）。
                if (headPage) {
                    for (k in 0 until cardNode.childCount) {
                        // 注意 SwitchMaterial 也是 TextView：只能隐藏真正的说明文字，别把开关一起隐藏。
                        val node = cardNode.getChildAt(k)
                        if (node is TextView && node !is android.widget.CompoundButton) {
                            node.visibility = View.GONE
                        }
                    }
                }
                cardNode.requestLayout()
            }
        }
    }

    /**
     * 卡面：抬升面 + 1dp 边 + 16 圆角（稿 `.grp`）。
     *
     * **不用 `@drawable/bg_grp`**：那份 XML 靠 `?attr/gr_surface` 取色，而 Resources
     * 对同一 resId 只解析一次——浅色下先画过一次卡，切到深色后 `setBackgroundResource`
     * 拿回来的还是浅色那份（实机：浅色→深色，整页只剩两张白卡）。代码画就没有缓存，
     * 每次换档都按当前主题重新取色。
     */
    private fun cardBackground(): GradientDrawable {
        val d = resources.displayMetrics.density
        return GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = 16f * d
            setColor(grColor(R.attr.gr_card))
            setStroke((1f * d).toInt().coerceAtLeast(1), grColor(R.attr.gr_border))
        }
    }

    private fun dividerLineFor(overlap: Boolean = false): View = View(this).apply {
        // 稿 `.itm + .itm{border-top:1px}`：1px CSS 在 412 宽基准上就是 1dp。
        // 原来写死 1（= 1 物理像素 = 0.38dp），2.625 密度下只剩一条 0.4dp 的暗线。
        // 稿的 1px 是按 412 宽画的：屏宽 1080 / 412 = 2.62 物理像素，四舍五入 3px。
        // 取整到 2px 只有 0.8dp，取到 3px 是 1.14dp —— 后者才是稿的那条线的实际粗细。
        val thick = kotlin.math.ceil(1f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
        // 稿的行高是 border-box：
        //   `.r{min-height:56px;border-top:1px}` —— 那条线算在**下一行**的 56 里，
        //   所以它压在交界处、不占高（overlap=true）；
        //   `.itm{padding:9px 16px 12px}` + `.itm+.itm{border-top:1px}` —— 条目 68 里
        //   也含这条线，但条目的 9/12 内距是量好的整高，线单独占 1dp 才对得上。
        layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, thick)
            .apply { if (overlap) topMargin = -thick }
        setBackgroundColor(grColor(R.attr.gr_border))
    }

    /**
     * 2.7.0-rc4：设置导航。
     *
     * 一页一个分组，层级靠**顶栏标题**表达：目录页是「设置」，进子页换成子项名，
     * 返回箭头回到上一级（目录页时等于关窗）。上一版子页顶部只有一行 13sp 的
     * 「‹ 分组名」，触摸区 6dp，既点不准也看不出自己在第几层——这一版不再往
     * 内容里塞任何返回行，标题与箭头都放大到 48dp 触摸区。
     *
     * 横屏另排一版：左栏是常驻的分组列表，右栏是选中那组的全部控件。原来横屏
     * 只是把竖屏那套整页内容横向拉宽，一屏能看到的信息量并没有变多。
     */
    private fun buildSettingsNav(view: DialogSettingsBinding, dialog: AlertDialog): SettingsNav {
        // 重建一次就换一套 view，旧读数引用必须先丢掉，别再往上写。
        settingsUpdateReadout = null
        settingsNotes.clear()
        val root = view.root.getChildAt(0) as? LinearLayout ?: return SettingsNav({}, { false })
        val children = (0 until root.childCount).map { root.getChildAt(it) }
        val header = children.take(2)
        val body = children.drop(2).filter { it !== view.settingsDone }

        fun contains(target: View, node: View): Boolean {
            if (node === target) return true
            if (node is android.view.ViewGroup) {
                for (i in 0 until node.childCount) {
                    if (contains(target, node.getChildAt(i))) return true
                }
            }
            return false
        }

        // 分组边界认「小标题」而不是控件：标题往往单独一行、排在控件前面，
        // 认控件的话标题会留在上一页末尾（上一版就吃过这个亏），而亮度、音量这类
        // 控件贴着标题后面走，认控件同样会把它们吞到上一页去。
        fun findTitle(res: Int): View? {
            val text = getString(res)
            fun scan(node: View): View? {
                if (node is TextView && node.text?.toString() == text) return node
                if (node is android.view.ViewGroup) {
                    for (i in 0 until node.childCount) {
                        scan(node.getChildAt(i))?.let { return it }
                    }
                }
                return null
            }
            return body.firstNotNullOfOrNull { scan(it) }
        }

        val groups = listOf(
            R.string.settings_page_appearance to findTitle(R.string.settings_theme_title),
            R.string.settings_page_view to findTitle(R.string.settings_view_title),
            // 这一页的第一段是「界面大小」控件行，没有可认的标题文本；
            // 锚点是 dialog_settings.xml 里那个 gone 的 settingsUiAnchor。
            R.string.settings_page_ui to findTitle(R.string.settings_page_ui),
            R.string.settings_page_gesture to findTitle(R.string.settings_gesture_title),
            R.string.settings_page_play to findTitle(R.string.settings_play_title),
            R.string.settings_page_update to null,
            R.string.settings_page_about to null
        )

        val buckets = Array(groups.size) { mutableListOf<View>() }
        var page = 0
        body.forEach { child ->
            var hit = -1
            groups.forEachIndexed { index, group ->
                val marker = group.second
                if (marker != null && contains(marker, child)) hit = index
            }
            if (hit > page) page = hit
            buckets[page].add(child)
        }
        // 跨组的 1dp 分隔线直接丢掉：分组本身已经把两段隔开了，再留一条线会在
        // 「‹ 分组名」返回行下面多出一道横杠。
        for (target in 1 until buckets.size) {
            val previous = buckets[target - 1]
            while (previous.isNotEmpty() && previous.last().javaClass == View::class.java) {
                previous.removeAt(previous.lastIndex)
            }
        }

        val density = resources.displayMetrics.density
        fun px(value: Int): Int = (value * density).toInt()

        // 开关原来是「一行两列」的紧凑排法，占满宽度后两列的标签和开关被拉开、
        // 列宽还不齐；改成一行一个，标签在左、开关贴右，和浮条以外的设置行同一种形状。
        fun switchCount(node: View): Int {
            if (node is SwitchMaterial) return 1
            if (node !is android.view.ViewGroup) return 0
            var total = 0
            for (i in 0 until node.childCount) total += switchCount(node.getChildAt(i))
            return total
        }

        buckets.forEach { bucket ->
            val grids = bucket.filterIsInstance<LinearLayout>().filter {
                it.orientation == LinearLayout.HORIZONTAL && it.childCount == 2 && switchCount(it) == 2
            }
            grids.forEach { grid ->
                val cells = (0 until grid.childCount).map { grid.getChildAt(it) }
                grid.removeAllViews()
                val column = LinearLayout(this).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    )
                }
                cells.forEach { cell ->
                    val host = cell as? android.view.ViewGroup
                    val label = (0 until (host?.childCount ?: 0))
                        .map { host!!.getChildAt(it) }
                        .firstOrNull { it is TextView } as? TextView
                    val toggle = (0 until (host?.childCount ?: 0))
                        .map { host!!.getChildAt(it) }
                        .firstOrNull { it is SwitchMaterial } as View?
                    if (label == null || toggle == null) {
                        column.addView(cell)
                        return@forEach
                    }
                    host!!.removeView(label)
                    host.removeView(toggle)
                    val line = LinearLayout(this).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = android.view.Gravity.CENTER_VERTICAL
                        layoutParams = LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT,
                            px(48)
                        )
                    }
                    label.layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                    line.addView(label)
                    line.addView(toggle)
                    column.addView(line)
                }
                val index = bucket.indexOf(grid)
                bucket[index] = column
            }
        }

        // 2.7.0 正式版：设置里的「一行」只有一种形状——16/700 行名 + 可选读数 +
        // 可选右箭头，56dp 高、左右 16。目录页和各子页都用它，不再各写一套。
        fun row(title: String, value: String? = null, onClick: (() -> Unit)? = null): LinearLayout {
            val line = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    px(56)
                )
                setPadding(px(16), 0, px(16), 0)
                if (onClick != null) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener { onClick() }
                }
            }
            line.addView(TextView(this).apply {
                text = title
                tag = TAG_TYPED
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(grColor(R.attr.gr_text))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            })
            if (value != null) {
                line.addView(TextView(this).apply {
                    text = value
                    tag = TAG_TYPED
                    textSize = 13f
                    setTextColor(grColor(R.attr.gr_muted))
                    maxLines = 1
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply { marginStart = px(10) }
                })
            }
            if (onClick != null) {
                // 稿 `.chev` 是 7×7 描边框转 45°，可见宽约 8.5dp；「›」字形在 16sp 下
                // 占满 20dp 的格子（实测 19.8 宽），把行尾读数的右沿顶到 347.8，比稿的
                // 359 少 11.2。换成 9dp 矢量箭头 + 8dp 间距后右沿回到 359。
                line.addView(android.widget.ImageView(this).apply {
                    setImageResource(R.drawable.ic_chev_row)
                    scaleType = android.widget.ImageView.ScaleType.FIT_XY
                    layoutParams = LinearLayout.LayoutParams(px(9), px(9)).apply {
                        marginStart = px(8)
                    }
                })
            }
            return line
        }

        // 一类一卡：卡 = 抬升面 + 1dp 边 + 16 圆角（稿 `.grp`）。
        fun cardBox(): LinearLayout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
            clipToOutline = true
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(12) }
        }

        // 卡内分隔线用边框色：gr_divider 比卡面只深 8 个色阶，1dp 在手机上等于看不见。
        // 稿的 1px 按 412 宽画：1080/412 = 2.62 物理像素，取整 3px（1.14dp）。
        fun dividerLine(): View = View(this).apply {
            val thick = kotlin.math.ceil(1f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
            // 负上边距让线压在上下两行的交界处：行高仍是稿里的 56，整卡不再每道线长 1.1。
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, thick
            ).apply { topMargin = -thick }
            setBackgroundColor(grColor(R.attr.gr_border))
        }

        // 2.7.0-rc4：横屏走「左栏导航 + 右栏内容」，竖屏走「目录页 + 子页」。
        val landscape = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val base = root
        base.removeAllViews()

        val title = view.settingsTitle
        val backArrow = view.settingsBack
        val doneButton = view.settingsDone
        var current = -1
        var rightScroll: ScrollView? = null
        val leftRows = mutableListOf<Pair<LinearLayout, Int>>()
        // 2.8.7：横屏左栏选中行滚进视野（竖屏没有左栏，空实现）。
        var scrollLeftToRow: (Int) -> Unit = {}

        fun applyTitle() {
            title.textSize = 28f
            title.text = if (current < 0) {
                getString(R.string.settings_title)
            } else {
                getString(groups[current].first)
            }
        }

        fun resetScroll() {
            val scroller = rightScroll ?: view.root
            scroller.scrollTo(0, 0)
        }

        // ── 六个分组页 ─────────────────────────────────────────────
        val pageBoxes = buckets.mapIndexed { index, bucket ->
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                bucket.forEach { addView(it) }
                // 分桶用过的小标题如果和分组同名（「头部动作」页里那个小标题），
                // 顶栏已经写着同一个词，页内再写一遍就是重复。分桶已完成，隐藏安全。
                val first = bucket.firstOrNull() as? TextView
                if (first != null && first.text?.toString() == getString(groups[index].first)) {
                    first.visibility = View.GONE
                }
            }
        }

        // ── 外观页第一组：明暗，三选 ────────────────────────────────
        // 「跟随系统」是默认值，不是唯一形态：手动选浅色 / 深色即固定。
        // 上一版只写了一行只读的「明暗 · 跟随系统」，等于把手动开关删掉了。
        val lookTitle = TextView(this).apply {
            text = getString(R.string.settings_look)
            textSize = 12f
            setTextColor(grColor(R.attr.gr_muted))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(14) }
        }
        val lookRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(3); bottomMargin = px(12) }
        }
        val currentLook = ThemeStore.ofPhoneLook(this)
        ThemeStore.phoneLooks.forEachIndexed { index, look ->
            val on = look == currentLook
            lookRow.addView(TextView(this).apply {
                text = getString(
                    when (look) {
                        ThemeStore.LIGHT -> R.string.settings_look_light
                        ThemeStore.DARK -> R.string.settings_look_dark
                        else -> R.string.settings_look_system
                    }
                )
                textSize = 13f
                gravity = android.view.Gravity.CENTER
                setPadding(0, 0, 0, 0)
                paintSegment(this, on, px(21))
                isClickable = true
                isFocusable = true
                // 稿 `.seg` 是三段等分：宽度按 weight 平分，不再按字数各占一段
                //（实机 alpha9：跟随系统 230px、浅色/深色各 162px，一眼就像两个控件组）。
                layoutParams = LinearLayout.LayoutParams(
                    0,
                    px(42),
                    1f
                ).apply { marginStart = if (index == 0) 0 else px(8) }
                setOnClickListener {
                    if (ThemeStore.ofPhoneLook(this@SetupActivity) == look) return@setOnClickListener
                    ThemeStore.setPhoneLook(this@SetupActivity, look)
                    RunLog.append("ui", "明暗 → $text")
                    swapTheme(SETTINGS_PAGE_APPEARANCE)
                }
                // 2.8.5：三段各自 42dp 高，纵向由父容器补到 48dp（几何不动）。
                padTouchHeight(this)
            })
        }
        val lookNote = TextView(this).apply {
            text = getString(R.string.settings_look_note)
            textSize = 12f
            setTextColor(grColor(R.attr.gr_muted))
            // 稿 `.grp .note{font-size:13px;line-height:1.55}` = 20.15dp：按 CSS 口径反算。
            applyCssLineHeight(20.15f)
            // 稿 `.note{padding:2px 16px 14px}`。卡底还压着容器自身的 11.8（px(12) 取整），
            // 加上分段条 110px（42dp=110.25 被取整）少掉的 0.25，这里补到 3 才是稿的合计高。
            setPadding(0, px(2), 0, px(4))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        // 与关于页同一口径：说明默认折一行，点开看全。原来这段不折，浅色下两行大字
        // 把卡撑高，又和别的页的说明不是一个读法。
        foldNote(lookNote)
        val appearancePage = pageBoxes[SETTINGS_PAGE_APPEARANCE]
        // 稿 L 卡 1 = 分段行 + 说明，两者同一张卡：说明单独挂页盒会掉到卡外，
        // 变成「卡 / 浮动说明 / 卡」，实测卡 1 只剩 66.7、说明另起 59.4。
        val lookBlock = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // 稿 `.r.segr{padding:12px 16px}`：实测卡顶到 chip 还差 3.2，补在这里。
            setPadding(px(16), px(17), px(16), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
            addView(lookRow)
            addView(lookNote)
        }
        appearancePage.addView(lookBlock, 0)
        // 稿 L 是两张卡（`.grp + .grp{margin-top:12px}`）：明暗一卡、强调色一卡。
        // 少了这个断卡标记，两段会被并进同一张卡（实测 259.8 高、中间多一道分隔线）。
        appearancePage.addView(android.view.View(this).apply {
            id = R.id.cardBreak
            layoutParams = LinearLayout.LayoutParams(0, 0)
        }, 1)

        val indexBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        fun paintLeftRows(which: Int) {
            val accent = grColor(R.attr.gr_accent)
            val tint = (accent and 0x00FFFFFF) or (0x1A shl 24)
            leftRows.forEach { (rowView, index) ->
                val on = index == which
                rowView.background = GradientDrawable().apply {
                    cornerRadius = px(10).toFloat()
                    setColor(if (on) tint else Color.TRANSPARENT)
                }
                (rowView.getChildAt(0) as? TextView)?.setTextColor(
                    grColor(if (on) R.attr.gr_accent else R.attr.gr_text)
                )
            }
        }

        fun showIndex() {
            current = -1
            settingsOpenPage = -1
            indexBox.visibility = View.VISIBLE
            pageBoxes.forEach { it.visibility = View.GONE }
            applyTitle()
            resetScroll()
        }

        fun open(which: Int) {
            current = which
            settingsOpenPage = which
            indexBox.visibility = View.GONE
            pageBoxes.forEachIndexed { i, box ->
                box.visibility = if (i == which) View.VISIBLE else View.GONE
            }
            applyTitle()
            paintLeftRows(which)
            scrollLeftToRow(which)
            resetScroll()
            // 这一页刚显出来，宽度才有值：说明行「本来就一行」的判定要按现在的宽度重来。
            pageBoxes.getOrNull(which)?.post { settleNotes(pageBoxes[which]) }
        }

        // 目录页（稿 K）分两张卡：前五组是「改画面/改操作」，后两组是「关于与诊断」。
        // 行序按**用的人怎么找**排，不按 XML 文档顺序：外观 / 画面与环境 / 头部动作 /
        // 播放与显示 / 界面与操作。分桶仍走文档顺序，只在这里置换显示顺序。
        val pageOrder = listOf(0, 1, 3, 4, 2, 5, 6).filter { it < groups.size }
        val repo = SettingsRepository(this)
        val now = repo.current
        // 每行右侧直接给当前值（稿 K）：用户不用点进去才知道现在是哪一档。
        fun readout(index: Int): String = when (groups[index].first) {
            R.string.settings_page_appearance -> accentName()
            R.string.settings_page_view -> "银幕 ${now.screenSpanDeg}°"
            R.string.settings_page_gesture -> "${listOf(now.shakePage, now.nodPlay, now.nodConfirmFormat).count { it }} 项"
            R.string.settings_page_play -> "音量 ${now.volume}%"
            R.string.settings_page_ui -> "${now.uiScalePercent}%"
            R.string.settings_page_update -> updateReadout()
            else -> currentVersion()
        }
        // 稿 `.body.pad{padding:10px 20px 0}`：目录页的卡也在 20..392，
        // 之前横向内距是 0，整页的行直接贴到屏幕两边，卡面圆角看不出来。
        indexBox.setPadding(px(20), px(10), px(20), px(24))
        listOf(pageOrder.take(5), pageOrder.drop(5)).filter { it.isNotEmpty() }.forEachIndexed { slot, range ->
            val card = cardBox()
            // 稿 K 第一张卡是 `margin-top:4px`（不是 12）：它紧贴页分隔线。
            if (slot == 0) (card.layoutParams as LinearLayout.LayoutParams).topMargin = px(4)
            indexBox.addView(card)
            range.forEachIndexed { offset, index ->
                if (offset > 0) card.addView(dividerLine())
                // 「更新」这一行的读数是活值：`setUpdate` 会就地改它（见那里的注释）。
                if (groups[index].first == R.string.settings_page_update) {
                    val updateRow = row(getString(groups[index].first), readout(index)) { open(index) }
                    settingsUpdateReadout = updateRow.getChildAt(1) as? TextView
                    card.addView(updateRow)
                } else {
                    card.addView(row(getString(groups[index].first), readout(index)) { open(index) })
                }
            }
            // 稿 K：运行日志与「关于与更新」同一张卡——它是诊断，不是日常动作，
            // 但入口得在两级之内，所以直接挂在目录页这一行，点一下就是日志页。
            if (slot == 1) {
                card.addView(dividerLine())
                card.addView(row(getString(R.string.cd_log), getString(R.string.settings_log_tag)) {
                    startActivity(Intent(this, LogActivity::class.java))
                })
            }
        }

        // 六个子页的容器与排印在这里一次收口，装配之前跑。
        styleSettingsPages(pageBoxes, groups.map { getString(it.first) })

        // ── 更新页：状态 + 版本线 + 镜像 + 地址 ───────────────────────────
        // 原来「更新」是「关于与更新」卡里的一行：点一下先关窗回首页，而首页的更新
        // 入口在 2.7.0 就撤了，等于点了没反应；更新源还藏在长按里。
        // 现在独立成页——状态行在顶，版本线 / 镜像 / 地址摊在下面，结果就地刷新。
        // 这一页在 styleSettingsPages 之后才装配：那一步会把子页里的零散控件
        // 重新按「一类一卡」分装，这里每一块已经是画好的卡，不需要再被拆一次。
        val updatePage = pageBoxes[SETTINGS_PAGE_UPDATE]
        updatePage.removeAllViews()
        updatePage.setPadding(px(20), px(10), px(20), px(24))

        fun sectionLabel(text: String): TextView = TextView(this).apply {
            this.text = text
            // 自己声明档位（页内小标题 13sp 粗体），不进 XML 那套按字号分类。
            tag = TAG_TYPED
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(grColor(R.attr.gr_muted))
            // 稿 Q：小标题到上一张卡底 42（= 11 上距 + 18.6 行盒 + 12 卡间距）。
            // 原来上距 16、单行盒只有 16.9，两段间距都多 1.5~3（实测 +3.0 / +2.9）。
            setPadding(px(2), px(11), px(2), 0)
            applyCssLineHeight(20.15f)
        }

        // 稿 `.grp .note{padding:0 16px 14px}`：上间距是 2、不是 10（alpha13 实测
        // 更新页卡 2 的说明比稿矮 3.7 就出在这）。
        fun mutedNote(text: String, top: Int = 2, bottom: Int = 14): TextView = TextView(this).apply {
            this.text = text
            // 2.8.3：程序里现搭的说明也走同一套折叠（与 XML 里 `android:tag="note"` 那几条一致）。
            // 上一版只有 XML 的说明会被折，代码里新建的（更新页/关于页这几段）留着两行大字。
            tag = NOTE_TAG
            // 稿 `.grp .note{font-size:12px;line-height:1.55}`：原来是 11sp 且没给行距，
            // 关于页那段说明比稿矮一档、行距又偏紧。
            textSize = 12f
            setTextColor(grColor(R.attr.gr_muted))
            setPadding(px(16), px(top), px(16), px(bottom))
            // 行距要在内距之后设：单行说明的最小行盒 = 目标 + 内距。
            applyCssLineHeight(20.15f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }

        // 稿 rc9「文字按钮只有一种形状——胶囊」：半径永远由自身高度推出来。
        // 圆角矩形只留给输入框 / 卡片 / 导航行，不再拿来当按钮。
        // minWidth 固定：检查 / 下载 / 暂停 换文案时按钮不换尺寸（稿 V）。
        fun chip(
            text: String,
            ghost: Boolean = false,
            gapStart: Int = 10,
            onClick: (() -> Unit)? = null
        ): TextView = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            minWidth = px(72)
            setPadding(px(11), 0, px(11), 0)
            // gapStart 是「和左边那颗胶囊的间隔」，不是自身的外边距：放在行首时传 0，
            // 否则第一颗会整行右移 10dp（更新源卡里「保存」比输入框左缘多出 26px 就是这么来的）。
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                px(36)
            ).apply { marginStart = px(gapStart) }
            val accent = grColor(R.attr.gr_accent)
            val inkOn = if (ghost) grColor(R.attr.gr_muted) else accent
            setTextColor(inkOn)
            val shapeOn = GradientDrawable().apply {
                cornerRadius = px(36) / 2f
                if (ghost) {
                    setColor(0x148FA3BC)
                    setStroke(px(1).coerceAtLeast(1), 0x338FA3BC)
                } else {
                    setColor((accent and 0x00FFFFFF) or (0x1A shl 24))
                    setStroke(px(1).coerceAtLeast(1), (accent and 0x00FFFFFF) or (0x3D shl 24))
                }
            }
            // 空动作 = **不填充** + 中性描边 + muted 字：填充是「能点」的主信号，描边只负责
            // 「这里原本是一颗胶囊」。去掉描边会让它读成一行灰字标签，用户看不出原来有按钮。
            val shapeOff = GradientDrawable().apply {
                cornerRadius = px(36) / 2f
                setColor(grColor(R.attr.gr_surface))
                setStroke(px(1).coerceAtLeast(1), grColor(R.attr.gr_border))
            }
            background = shapeOn
            registerActionLook(this, shapeOn, shapeOff, inkOn, grColor(R.attr.gr_muted))
            isClickable = true
            isFocusable = true
            if (onClick != null) setOnClickListener { onClick() }
            // 2.8.5：胶囊只有 28dp 高，纵向由父容器补到 48dp（几何不动，见 padTouchHeight）。
            padTouchHeight(this)
        }

        // 状态卡：一行「更新 | 状态 chip」，下面是这一次的结果说明。
        val statusCard = cardBox()
        updatePage.addView(statusCard)
        // 稿 Q 卡 1 是**一行 70**：`<div class="r" style="min-height:70px">` 里左边一块
        // 「k 检查更新 / k2 2.7.1 · 测试版」上下两行，右边一颗 chip。原来把版本线拆成卡里
        // 第二段说明（56 + 30.9 = 86.9），比稿高 16.9；动态状态文案就写在这条 k2 上。
        val checkRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = px(70)
            setPadding(px(16), 0, px(16), 0)
            isClickable = true
            isFocusable = true
            setOnClickListener { onUpdateTap() }
        }
        val titleBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        titleBox.addView(TextView(this).apply {
            text = updateRowTitle()
            tag = TAG_TYPED
            textSize = 17f
            setTypeface(typeface, Typeface.BOLD)
            setTextColor(grColor(R.attr.gr_text))
            maxLines = 1
            settingsUpdateTitle = this
        })
        val updateDetail = TextView(this).apply {
            text = updateDetailText
            textSize = 13f
            setTextColor(grColor(R.attr.gr_muted))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(2) }
        }
        titleBox.addView(updateDetail)
        settingsUpdateDetail = updateDetail
        checkRow.addView(titleBox)
        val checkChip = chip(updateChipText) { onUpdateTap() }
        checkRow.addView(checkChip)
        settingsUpdateChip = checkChip
        statusCard.addView(checkRow)

        // 3.0.2 / 稿 W：下载进度长在原来那张卡里，不弹新窗口。
        val progressRow = buildUpdateProgressRow()
        statusCard.addView(progressRow)
        renderUpdateProgress()

        // 版本线：两档，选中的那档立刻按新清单查一次（页面不关）。
        updatePage.addView(sectionLabel(getString(R.string.setup_update_channel_label)))
        val channelCard = cardBox()
        updatePage.addView(channelCard)
        val channelRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            setPadding(px(16), px(12), px(16), px(12))
        }
        channelCard.addView(channelRow)
        // 稿 Q：版本线是**等宽两段**（各占一半、42dp、胶囊），选中那档用强调色
        // 13% 淡底 + 45% 描边 + 强调色字；不是两颗随文案伸缩的小胶囊。
        fun channelChip(text: String): TextView = TextView(this).apply {
            this.text = text
            textSize = 13f
            setTypeface(typeface, Typeface.BOLD)
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, px(42), 1f).apply { marginEnd = px(4) }
            isClickable = true
            isFocusable = true
            // 2.8.5：42dp 高，纵向补到 48dp（两颗各 +3dp，横向不动，互不抢点击）。
            padTouchHeight(this)
        }
        val testChip = channelChip(getString(R.string.setup_update_channel_test))
        val stableChip = channelChip(getString(R.string.setup_update_channel_stable))
        channelRow.addView(testChip)
        channelRow.addView(stableChip)
        channelCard.addView(mutedNote(getString(R.string.setup_update_source_lead)))

        val chipIds = listOf(
            UpdateSources.GROUP_TEST to testChip,
            UpdateSources.GROUP_STABLE to stableChip
        )

        fun paintChannels() {
            val active = UpdateSources.groupOf(
                updateSource.channelOrDefault(UpdateGate.channelOf(currentVersion()))
            )
            chipIds.forEach { (id, chip) ->
                paintSegment(chip, id == active, px(21))
            }
        }

        // 镜像卡：一行读数（自动 / 某条镜像）+ 展开列表 + 重新测速。
        val mirrorCard = cardBox()
        updatePage.addView(mirrorCard)

        // 「自动」不是一条镜像，它没有自己的延迟：显示的是当前排第一的那条能到多快。
        fun bestReading(): String {
            if (updateSource.latencies.isEmpty()) return getString(R.string.setup_update_mirror_unmeasured)
            val fastest = updateSource.mirrorOrder().firstOrNull()
                ?: return getString(R.string.setup_update_mirror_unmeasured)
            val ms = updateSource.latencies[fastest.id] ?: UpdateSources.LATENCY_FAIL
            return if (ms > 0L) getString(R.string.setup_update_mirror_ms, ms) else {
                getString(R.string.setup_update_mirror_all_fail)
            }
        }

        fun latencyText(id: String): String {
            if (id == UpdateSources.MIRROR_AUTO) return bestReading()
            val ms = updateSource.latencies[id] ?: return getString(R.string.setup_update_mirror_unmeasured)
            if (ms <= 0L) return getString(R.string.setup_update_mirror_fail)
            return getString(R.string.setup_update_mirror_ms, ms)
        }

        fun mirrorLabel(): String {
            val chosen = updateSource.mirrorId
            val label = if (chosen == UpdateSources.MIRROR_AUTO) {
                getString(R.string.setup_update_mirror_auto)
            } else {
                UpdateSources.mirrorById(chosen)?.label ?: getString(R.string.setup_update_mirror_auto)
            }
            val readings = updateSource.latencies
            val fastest = updateSource.mirrorOrder().firstOrNull()
            val suffix = when {
                readings.isEmpty() -> null
                fastest == null -> null
                (readings[fastest.id] ?: UpdateSources.LATENCY_FAIL) > 0L -> latencyText(fastest.id)
                else -> getString(R.string.setup_update_mirror_all_fail)
            }
            return if (suffix == null) label else "$label · $suffix"
        }

        var toggleMirror: () -> Unit = {}
        val mirrorRow = row(getString(R.string.setup_update_mirror_label), mirrorLabel()) { toggleMirror() }
        // 3.0.2：把这一行留给调试入口（稿 AA 要一条命令拍展开态）。
        updateMirrorToggle = { toggleMirror() }
        // row() 的行尾是 ›，这一行是展开/收起，换成上下箭头更贴动作。
        (mirrorRow.getChildAt(2) as? TextView)?.text = "▾"
        mirrorCard.addView(mirrorRow)
        // 稿 Q 卡 3 的说明是 `.note{padding:2px 16px 10px}`：合计 12（实测机侧给 14，+1.8）。
        mirrorCard.addView(mutedNote(getString(R.string.setup_update_mirror_lead), top = 2, bottom = 10))
        val mirrorList = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            visibility = View.GONE
        }
        mirrorCard.addView(mirrorList)
        // 测速拆成两行：一行读数、一行动作。胶囊那种"半个标题 + 半颗按钮"的带子
        // 在这张卡里既贴分隔线又和上面的行对不齐，所以不留自造容器。
        val speedRow = row(
            getString(R.string.setup_update_speed_title),
            getString(R.string.setup_update_speed_never)
        )
        var onSpeedTap: () -> Unit = {}
        val remeasureRow = row(getString(R.string.setup_update_speed_again), "") { onSpeedTap() }

        fun paintMirrorValue() {
            (mirrorRow.getChildAt(1) as? TextView)?.text = mirrorLabel()
            val at = updateSource.latenciesMeasuredAt
            (speedRow.getChildAt(1) as? TextView)?.text = if (at <= 0L) {
                getString(R.string.setup_update_speed_never)
            } else {
                getString(R.string.setup_update_speed_at, clockLabel(at))
            }
        }

        fun paintMirrorList() {
            mirrorList.removeAllViews()
            fun addRow(id: String, label: String) {
                val selected = updateSource.mirrorId == id
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        px(44)
                    )
                    setPadding(px(16), 0, px(16), 0)
                    isClickable = true
                    isFocusable = true
                    // 选中行用一块浅底标出来，比在右侧加对勾更不占宽度。
                    if (selected) setBackgroundColor(grColor(R.attr.gr_field))
                    setOnClickListener {
                        updateSource.mirrorId = id
                        paintMirrorValue()
                        paintMirrorList()
                    }
                }
                line.addView(TextView(this).apply {
                    text = label
                    textSize = 14f
                    setTextColor(grColor(if (selected) R.attr.gr_text else R.attr.gr_muted))
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                })
                line.addView(TextView(this).apply {
                    text = latencyText(id)
                    textSize = 13f
                    setTextColor(grColor(if (selected) R.attr.gr_accent else R.attr.gr_muted))
                })
                mirrorList.addView(line)
            }
            addRow(UpdateSources.MIRROR_AUTO, getString(R.string.setup_update_mirror_auto))
            UpdateSources.MIRRORS.forEach { addRow(it.id, it.label) }
            if (updateSource.overrideUrl.isNotEmpty()) {
                addRow(UpdateSources.MIRROR_CUSTOM, getString(R.string.setup_update_mirror_custom))
            }
        }

        mirrorCard.addView(dividerLine())
        mirrorCard.addView(speedRow)
        mirrorCard.addView(dividerLine())
        mirrorCard.addView(remeasureRow)
        paintMirrorValue()

        toggleMirror = {
            val opening = mirrorList.visibility != View.VISIBLE
            mirrorList.visibility = if (opening) View.VISIBLE else View.GONE
            (mirrorRow.getChildAt(2) as? TextView)?.text = if (opening) "▴" else "▾"
            if (opening) paintMirrorList()
        }

        onSpeedTap = {
            if (remeasureRow.isEnabled) {
                remeasureRow.isEnabled = false
                (speedRow.getChildAt(1) as? TextView)?.text =
                    getString(R.string.setup_update_speed_running)
                lifecycleScope.launch {
                    withContext(Dispatchers.IO) { UpdateMirrors.measure(this@SetupActivity, updateSource) }
                    remeasureRow.isEnabled = true
                    paintMirrorValue()
                    paintMirrorList()
                }
            }
        }

        // 地址卡：输入框 + 「保存」「恢复内置源」两个胶囊（主行动在左）。
        updatePage.addView(sectionLabel(getString(R.string.setup_update_source_title)))
        val sourceCard = cardBox()
        updatePage.addView(sourceCard)
        val sourceBox = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(16), px(12), px(16), px(12))
        }
        sourceCard.addView(sourceBox)
        val sourceInput = EditText(this).apply {
            hint = getString(R.string.setup_update_source_hint)
            textSize = 14f
            setSingleLine(true)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                android.text.InputType.TYPE_TEXT_VARIATION_URI
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
            setTextColor(grColor(R.attr.gr_text))
            setHintTextColor(grColor(R.attr.gr_muted))
            setPadding(px(12), 0, px(12), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                px(50)
            )
            background = GradientDrawable().apply {
                cornerRadius = px(12).toFloat()
                setColor(grColor(R.attr.gr_field))
                setStroke(px(1).coerceAtLeast(1), grColor(R.attr.gr_border))
            }
            setText(updateSource.overrideUrl)
            setSelection(text.length)
        }
        sourceBox.addView(sourceInput)
        val sourceActions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = px(10) }
        }
        // 稿 Q：更新源下面两颗是**小胶囊 chip**（12sp / 28dp），不是 44dp 大实心按钮。
        val saveSource = chip(getString(R.string.setup_update_source_save), gapStart = 0)
        val clearSource = chip(getString(R.string.setup_update_source_clear), ghost = true)
        sourceActions.addView(saveSource)
        sourceActions.addView(clearSource)
        sourceBox.addView(sourceActions)

        // 两颗胶囊各自有「无事可做」的状态：输入框内容跟已存的地址一样时「保存」是空动作，
        // 本来就在用内置源时「恢复内置源」也是空动作。空动作不给可点的样子。
        fun renderSourceActions() {
            setActionEnabled(
                saveSource,
                sourceInput.text.toString().trim() != updateSource.overrideUrl
            )
            setActionEnabled(clearSource, updateSource.overrideUrl.isNotEmpty())
        }
        sourceInput.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) = Unit
            override fun afterTextChanged(s: android.text.Editable?) = renderSourceActions()
        })
        renderSourceActions()

        fun commitSource() {
            val text = sourceInput.text.toString().trim()
            val schemeOk = text.isEmpty() || text.startsWith("http://") || text.startsWith("https://")
            if (!schemeOk) {
                sourceInput.error = getString(R.string.setup_update_bad_source)
                return
            }
            updateSource.manifestUrl = text
            offeredUpdate = null
            updatePercent = -1
            if (text.isNotEmpty()) RunLog.append("update", "更新源 → $text")
            setUpdate(UpdateState.IDLE, idleUpdateDetail())
            renderSourceActions()
            checkUpdate()
        }

        chipIds.forEach { (id, chip) ->
            chip.setOnClickListener {
                val channel = UpdateSources.channelOfGroup(id)
                if (updateSource.selectedChannel != channel) {
                    updateSource.selectedChannel = channel
                    offeredUpdate = null
                    updatePercent = -1
                    setUpdate(UpdateState.IDLE, idleUpdateDetail())
                    checkUpdate()
                }
                paintChannels()
            }
        }
        saveSource.setOnClickListener { commitSource() }
        sourceInput.setOnEditorActionListener { _, _, _ -> commitSource(); true }
        clearSource.setOnClickListener {
            updateSource.manifestUrl = ""
            sourceInput.setText("")
            offeredUpdate = null
            updatePercent = -1
            setUpdate(UpdateState.IDLE, idleUpdateDetail())
            renderSourceActions()
            checkUpdate()
        }
        paintChannels()

        // ── 关于页：品牌 + 版本 + 简介 + 项目主页 ─────────────────────────
        // 运行日志不在这里：目录页已经有一行，两处入口就是重复。
        val aboutPage = pageBoxes[SETTINGS_PAGE_ABOUT]
        aboutPage.removeAllViews()
        aboutPage.setPadding(px(20), px(10), px(20), px(24))
        val aboutCard = cardBox()
        aboutPage.addView(aboutCard)
        // 稿 Q2 首行是普通行：`.r{min-height:56px;padding:0 16px}`，两行文字垂直居中；
        // 原来给 16/14 内距，实测行高 70.9（稿 56），整卡被顶高 14.9。
        aboutCard.addView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_VERTICAL
            minimumHeight = px(56)
            setPadding(px(16), px(0), px(16), px(0))
            addView(TextView(this@SetupActivity).apply {
                text = "GazeReel 凝影"
                textSize = 17f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(grColor(R.attr.gr_text))
                tag = TAG_TYPED
            })
            addView(TextView(this@SetupActivity).apply {
                text = "版本 · ${currentVersion()}"
                textSize = 13f
                setTextColor(grColor(R.attr.gr_muted))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = px(3) }
            })
        })
        aboutCard.addView(TextView(this).apply {
            text = getString(R.string.settings_about_intro)
            // 稿 Q2：`.note{font-size:12px;line-height:1.55;padding:0 0 12px}`。
            // 2.7.4：这段原来是**正文色 + 左右 0 内距**，三行大字顶到卡片左右边缘，
            // 比下面的「项目主页」还抢眼，跟别的页的说明也不是一个语气。
            // 归到说明通道（灰、折叠一行、点开看全），左右跟行标题对齐。
            textSize = 12f
            setTextColor(grColor(R.attr.gr_muted))
            setPadding(px(16), px(2), px(16), px(10))
            applyCssLineHeight(20.15f)
            foldNote(this)
        })
        aboutCard.addView(dividerLine())
        aboutCard.addView(
            row(
                getString(R.string.settings_about_home),
                getString(R.string.settings_about_home_value)
            ) {
                runCatching {
                    startActivity(
                        Intent(Intent.ACTION_VIEW, Uri.parse("https://github.com/yunyu697/GazeReel"))
                    )
                }
            }
        )

        if (landscape) {
            // 左栏：常驻分组列表（208dp）；右栏：选中那组的控件，自己滚。
            // 装配就地在 base 上做，不另起 shell 再 dialog.setContentView：
            // 那次替换没真正换掉弹层内容，只剩 106px 高的空壳（横屏点开一片空白）。
            // 2.7.1-alpha17：状态栏并进顶栏。
            // 根布局那 20dp 上下内边距原本是给居中弹窗留的呼吸，整页横屏里它把顶部切成三条：
            // 0–63 状态栏、63–116 空带、116–284 顶栏（实测 2400×1080，density 2.625）。
            // 顶栏底色与状态栏同色，空带一去就是一条完整顶栏，标题也回到屏幕顶部附近。
            // 底部同理：横屏左右两栏各自带着内边距，外面再留 20dp 只会让整页多出 52px 可滚。
            base.setPadding(base.paddingLeft, 0, base.paddingRight, 0)
            header.forEach { base.addView(it) }

            val bodyRow = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    0,
                    1f
                )
            }

            val leftColumn = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                // 纵向内距压到 2dp：给第七行「关于」多留一截露出来，滚不滚看得出来。
                setPadding(px(10), px(2), px(10), px(2))
            }
            // 左栏顺序与竖向目录页同一张置换表，横竖屏看到的分组顺序一致。
            pageOrder.forEach { index ->
                val group = groups[index]
                val line = LinearLayout(this).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        px(48)
                    )
                    isClickable = true
                    isFocusable = true
                    setPadding(px(12), 0, px(12), 0)
                    setOnClickListener { open(index) }
                }
                line.addView(TextView(this).apply {
                    text = getString(group.first)
                    textSize = 15f
                    setTextColor(grColor(R.attr.gr_text))
                    layoutParams = LinearLayout.LayoutParams(
                        0,
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        1f
                    )
                })
                leftRows.add(line to index)
                leftColumn.addView(line)
            }

            val leftScroll = ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(px(208), LinearLayout.LayoutParams.MATCH_PARENT)
                isFillViewport = true
                // 2.8.7：行高固定 48dp 后七行 882px 高过视口，左栏必须能滚，而且要看得出能滚
                // ——渐隐 + 滚动条，与右栏同一套语言。
                setBackgroundColor(grColor(R.attr.gr_bg))
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(px(26))
                isVerticalScrollBarEnabled = true
                // 滚动条常显：七行 882px 高过视口约 100px，不常显就没人知道还有一组。
                isScrollbarFadingEnabled = false
                clipToPadding = false
                addView(leftColumn)
            }
            bodyRow.addView(leftScroll)
            bodyRow.addView(View(this).apply {
                layoutParams = LinearLayout.LayoutParams(px(1), LinearLayout.LayoutParams.MATCH_PARENT)
                setBackgroundColor(grColor(R.attr.gr_divider))
            })
            val rightHost = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(px(20), px(6), px(20), px(16))
            }
            pageBoxes.forEach { rightHost.addView(it) }
            bodyRow.addView(ScrollView(this).apply {
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f)
                isFillViewport = true
                isVerticalScrollBarEnabled = false
                // 2.7.11：右栏内容比视口高时，原来是在离底最近的那一像素上硬切——
                // 实拍浅色横屏七页里四页被切在「半行字」（画面尺寸 / 自动连播 / 镜像）
                // 和「下一张卡的弧顶」上，看着像渲染坏了，也没有任何「还能往下滚」的提示。
                // 改成与选择对话框同一套语言：底部渐隐 + 滚动条常显。
                // 渐隐色取自 View.getSolidColor()，不给底色就取到 0（整条渐隐不可见），
                // 所以这里必须显式刷成页面底色 gr_bg。
                setBackgroundColor(grColor(R.attr.gr_bg))
                isVerticalFadingEdgeEnabled = true
                setFadingEdgeLength(px(26))
                clipToPadding = false
                addView(rightHost)
                rightScroll = this
            })

            base.addView(bodyRow)
            // 2.8.7：左栏七行一律 48dp，不再按视口均分。
            // 2.7.1 为了「七行全露出」把行高压到 34–48dp，横屏实测 104px（39.6dp）——
            // 换来的是一整列命中区都低于 48dp，比「多滚 148px」坏得多。
            // 现在放不下就滚：左栏自己带渐隐与滚动条，且选中哪组就让哪组滚进视野，
            // 不会出现「最后一行被裁一半又看不出还能滚」。
            scrollLeftToRow = { which ->
                leftRows.firstOrNull { it.second == which }?.let { (row, _) ->
                    leftScroll.post {
                        val target = row.top - (leftScroll.height - row.height) / 2
                        leftScroll.smoothScrollTo(0, target.coerceAtLeast(0))
                    }
                }
            }

            // 横屏不需要整页滚动：左栏、右栏各自滚就够。可 dialog_settings.xml 的根是
            // 竖屏整页滚动用的 ScrollView，它按 UNSPECIFIED 量孩子，bodyRow 的 weight
            // 于是被撑成内容高（实测 934px，窗口里只有 783px）：左栏最后一行「关于」
            // 掉到窗口外，右栏低处的内容也够不到。
            // 换内容根（dialog.setContentView(base)）实测会塌成 0 高空壳，不能走；
            // 这里改成直接把 bodyRow 的高度钉成「窗口高 − 顶栏 − 分隔线」，
            // 里面两栏就都按真实视口测量了。
            fun fitBody() {
                val scroller = view.root as? ScrollView ?: return
                val vh = scroller.height - scroller.paddingTop - scroller.paddingBottom
                if (vh <= 0) return
                val head = header.firstOrNull()?.height ?: 0
                val div = header.getOrNull(1)?.height ?: 0
                val target = vh - head - div - base.paddingTop - base.paddingBottom
                if (target <= 0) return
                val lp = bodyRow.layoutParams
                if (lp.height == target) return
                lp.height = target
                bodyRow.layoutParams = lp
            }
            (view.root as? ScrollView)?.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                leftScroll.post { fitBody() }
            }
            leftScroll.post { fitBody() }
            open(SETTINGS_PAGE_APPEARANCE)
        } else {
            header.forEach { base.addView(it) }
            base.addView(indexBox)
            pageBoxes.forEach { base.addView(it) }
            showIndex()
        }

        // 顶栏三个件的语义：完成 = 关窗（只有一个出口）；返回箭头 = 退一级。
        doneButton.setOnClickListener { dialog.dismiss() }
        // 箭头是白色描边的矢量图，颜色必须在这里按皮肤染一遍：
        // 浅色白底上不染就是「看不见的返回」（上一版就是这样，只能靠点标题区猜）。
        backArrow.imageTintList = ColorStateList.valueOf(grColor(R.attr.gr_text))
        backArrow.setOnClickListener {
            if (landscape || current < 0) dialog.dismiss() else showIndex()
        }
        backArrow.contentDescription = getString(R.string.settings_back)

        return SettingsNav(
            open = { open(it) },
            back = {
                if (landscape || current < 0) {
                    false
                } else {
                    showIndex()
                    true
                }
            }
        )
    }

    /**
     * 设置页的说明默认只占一行（2.7.4）。
     *
     * 一页里五六段两行灰字，把真正要读的配置项全压小了；说明本身又都有用、不能删。
     * 折成一行、末尾省略号，点一下展开全文、再点收起——文案一个字没改，只是默认收起。
     * 本来就不满一行的说明不加可点，点它没有任何反应才是真的坏。
     */
    private fun foldNote(tv: TextView) {
        tv.tag = null
        if (!settingsNotes.contains(tv)) settingsNotes.add(tv)
        // 全文按「当前这条说明的文案」取键：更新页这类说明的文案会就地变（检查中 → 已是最新），
        // 捕获一次字符串会把展开状态记到旧文案上。
        fun keyOf(): String = tv.text?.toString().orEmpty()
        fun render() {
            val open = expandedNotes.contains(keyOf())
            tv.maxLines = if (open) Int.MAX_VALUE else 1
            tv.ellipsize = if (open) null else TextUtils.TruncateAt.END
            // 2.8.3：可点**先装上**，不等宽度。上一版把装监听放进 `post{}` 且要求 `tv.width > 0`，
            // 而 `foldNotes()` 在 `nav.open()` 之前跑——那时六张子页全是 GONE、宽度 0，
            // 结果除当前打开的这一页外，别的页说明全被折成一行却永远点不开（点了没反应、
            // 全文也再看不全）。装了点击之后再等真正布局（页面可见）去判「本来就一行」。
            tv.isClickable = true
            tv.setOnClickListener {
                val k = keyOf()
                if (tv.maxLines == 1) expandedNotes.add(k) else expandedNotes.remove(k)
                render()
            }
            // 2.8.6：说明行折起来只有 23~45dp 高（「点开看全」是第七个可点族），
            // 一并补到 48dp。关掉可点时要把登记撤掉——留着就是「点得中但没反应」。
            padTouchHeight(tv, true)
        }
        // 本来就一行的判定只在「布局完」这一刻成立，各条说明的布局时机又不一样（页面
        // GONE→VISIBLE、换强调色重建、文案原地变长）。所以「判一行」不押在这一次布局上：
        // 这里接 global-layout 兜随时变长的活文案，翻页时 `open()` 再整页扫一遍兜时机。
        render()
        tv.viewTreeObserver.addOnGlobalLayoutListener(
            object : android.view.ViewTreeObserver.OnGlobalLayoutListener {
                override fun onGlobalLayout() {
                    if (tv.width <= 0) return       // 页面还 GONE 着，等下一次布局
                    if (tv.maxLines != 1) return     // 已经展开，别插手
                    if (expandedNotes.contains(keyOf())) return
                    if (noteLineCount(tv) > 1) {
                        // 文案后来变长了（活的说明）：把可点补回来，别留一条折着点不开的。
                        if (!tv.isClickable) render()
                        return
                    }
                    // 本来就一行的说明不加可点：点它没有任何反应才是真的坏。
                    settleNote(tv)
                }
            }
        )
    }

    /**
     * 按当前宽度量全文要几行。
     *
     * 不再用 `tv.measure()` 去「试量」再读 `tv.layout`：量完不走过 layout，
     * 读到的还是上一次的布局，行数永远等于当时的上限。
     */
    private fun noteLineCount(tv: TextView): Int {
        val text = tv.text ?: return 1
        val avail = tv.width - tv.paddingLeft - tv.paddingRight
        if (avail <= 0) return 1
        val layout = StaticLayout.Builder
            .obtain(text, 0, text.length, tv.paint, avail)
            .setAlignment(android.text.Layout.Alignment.ALIGN_NORMAL)
            .setIncludePad(tv.includeFontPadding)
            .setLineSpacing(tv.lineSpacingExtra, tv.lineSpacingMultiplier)
            .setBreakStrategy(tv.breakStrategy)
            .setHyphenationFrequency(tv.hyphenationFrequency)
            .build()
        return layout.lineCount
    }

    /** 布局里标了 `android:tag="note"` 的说明行统一走 [foldNote]。 */
    private fun foldNotes(root: View) {
        fun collect(v: View) {
            if (v is TextView && v.tag == NOTE_TAG) foldNote(v)
            if (v is ViewGroup) for (i in 0 until v.childCount) collect(v.getChildAt(i))
        }
        collect(root)
    }

    /**
     * 一条说明「本来就只占一行」时撤掉可点与 48dp 补区。
     *
     * 判据只在量完之后成立：页面 GONE 时宽度是 0、换强调色会重建、文案还会原地变长。
     * 2.8.6 只挂在 global-layout 上，实测有的页从头到尾没等到宽度非 0 的那次回调
     * （「只换强调色，布局与字号不变。」这类短句一直是 clickable=true、点了没有任何
     * 反应，还白占一条 48dp 靶区），所以改成翻页时整页再扫一遍。
     */
    private fun settleNote(tv: TextView) {
        if (tv.width <= 0) return
        if (tv.maxLines != 1) return
        if (tv.text == null) return
        if (expandedNotes.contains(tv.text.toString())) return
        if (noteLineCount(tv) > 1) return
        tv.ellipsize = null
        // 顺序不能反：`setOnClickListener(null)` 内部是「不可点就设成可点」，先清监听再关
        // clickable 才关得掉（反着写会把刚关掉的又打开，2.8.5 的「点了没反应的死靶区」就
        // 是这么来的：判定全对、最后一行自己把状态改回去了）。
        tv.setOnClickListener(null)
        tv.isClickable = false
        padTouchHeight(tv, false)
    }

    /** 翻到某一页后，把这一页的说明按真实宽度重新判一遍。 */
    private fun settleNotes(root: View, attempt: Int = 0) {
        fun inside(target: View): Boolean {
            var node: View? = target
            while (node != null) {
                if (node === root) return true
                node = node.parent as? View
            }
            return false
        }
        var unmeasured = 0
        settingsNotes.forEach { tv ->
            if (!inside(tv) || !tv.isShown) return@forEach
            // 页面刚由 GONE 转 VISIBLE 时第一次 post 往往还在测量前：这一轮先记下来，
            // 再等两帧重判。2.8.7 之前这里只 post 一次，命不中就再没人管了。
            if (tv.width <= 0) {
                unmeasured++
                return@forEach
            }
            settleNote(tv)
        }
        if (unmeasured > 0 && attempt < 3) root.post { settleNotes(root, attempt + 1) }
    }

    /**
     * @param startAt 直接落到第几组（换强调色重建后回到「外观」，不回目录）。
     *                负数表示按默认走：竖屏开目录页，横屏开第一组。
     */
    private fun showSettings(startAt: Int = -1, reuse: AlertDialog? = null) {
        val view = DialogSettingsBinding.inflate(layoutInflater)
        paintCards(view.root)
        // 2.7.0：整页。原来是一个居中弹窗，内容一多就得在小窗里滚三次，
        // 而设置本来就是「一屏一个分组」的事。
        // 走 pageDialog：窗口是非浮窗样式，满屏且没有投影，底边不会再露灰带。
        val dialog = reuse ?: pageDialog(view.root)
        settingsDialog = dialog
        if (reuse != null) {
            // 换主题走这条路：**窗口不销毁**，只把内容换掉。
            // 上一版是 dismiss + recreate，屏幕上会出现 7–9 帧「只剩底页」的画面；
            // 弹层窗口自己活着，就不存在那一帧。
            reuse.window?.setBackgroundDrawable(ColorDrawable(grColor(R.attr.gr_bg)))
            reuse.setContentView(view.root)
            pageWindow(reuse)
        } else {
            // AlertDialog 的 onStart 会按 windowMinWidth 再套一次尺寸，
            // 所以真正生效点在 onShow 之后：这里再定一次，内容才会铺满整屏。
            dialog.setOnShowListener { pageWindow(dialog) }
        }
        // 强调色卡片必须在分页之前建好：`buildSettingsNav` 是按「已有子 View」分桶的。
        buildThemeSwatches(view, dialog)
        val nav = buildSettingsNav(view, dialog)
        foldNotes(view.root)
        if (startAt >= 0) nav.open(startAt)
        dialog.setOnDismissListener {
            settingsUpdateDetail = null
        settingsUpdateChip = null
            if (settingsDialog === dialog) settingsDialog = null
            // 2.9.11：页面收掉就不再听系统音量，别把监听留在一个已经看不见的页面上。
            settingsVolumeWatch?.stopObserving(this)
            settingsVolumeWatch = null
            // 2.10.6：同理，授权入口那行的刷新器也别留着 —— 它闭包着已销毁的 dialog view。
            settingsRenderLumAuto = null
        }
        dialog.setOnKeyListener { _, keyCode, event ->
            keyCode == android.view.KeyEvent.KEYCODE_BACK &&
                event.action == android.view.KeyEvent.ACTION_UP &&
                nav.back()
        }
        val repo = SettingsRepository(this)
        var half = repo.current.ipdHalfMm

        // XML 里「恢复」是 OutlinedButton，一直没进 registerActionLook，禁用只能靠 alpha 0.45：
        // 浅色下白底压 45% 还是白，与卡面差 1.1:1，看上去和能点的一模一样。
        // 这里把它并到胶囊那一套语言：能点 = 强调色描边 + 强调色字，空动作 = 卡面底无描边 + muted 字。
        val rstInk = grColor(R.attr.gr_accent)
        val rstD = resources.displayMetrics.density
        val rstRadius = (17 * rstD).toInt().toFloat()
        val rstEdge = (1 * rstD).toInt().coerceAtLeast(1)
        val rstOn = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = rstRadius
            setColor(0x00000000)
            setStroke(rstEdge, (rstInk and 0x00FFFFFF) or (0x3D shl 24))
        }
        val rstOff = android.graphics.drawable.GradientDrawable().apply {
            cornerRadius = rstRadius
            setColor(grColor(R.attr.gr_surface))
            setStroke(rstEdge, grColor(R.attr.gr_border))
        }
        view.ipdReset.backgroundTintList = null
        view.ipdReset.background = rstOn
        view.ipdReset.setTextColor(rstInk)
        view.ipdReset.alpha = 1f
        registerActionLook(view.ipdReset, rstOn, rstOff, rstInk, grColor(R.attr.gr_muted))

        fun render() {
            view.ipdValue.text = VrSettings.ipdLabel(half)
            // 已经在默认值上时「恢复」是个空动作：压灰并摘掉点击，不然点完毫无变化，像按钮坏了。
            setActionEnabled(view.ipdReset, half != VrSettings.IPD_DEFAULT_HALF)
            // Slider 的值必须落在 50.0 + n×0.5 的网格上，half/2f 天然满足；
            // 用差值判断而不是 `!=`，避免浮点抖动把监听器打成死循环。
            val mm = half / 2f
            if (abs(view.ipdSlider.value - mm) > 0.01f) view.ipdSlider.value = mm
        }

        fun apply(next: Int) {
            val clamped = next.coerceIn(VrSettings.IPD_MIN_HALF, VrSettings.IPD_MAX_HALF)
            if (clamped != half) {
                half = clamped
                repo.update { it.copy(ipdHalfMm = clamped) }
                RunLog.append("ipd", "戴镜前调瞳距 · ${VrSettings.ipdLabel(clamped)}")
            }
            render()
        }

        // 拖动就是全部调节入口：步进 0.5mm 已经是最细的一档，稿上这块只有滑轨
        // 与「恢复」胶囊两种动作，不再另排一排 ±0.5mm 宽按钮。
        view.ipdSlider.addOnChangeListener { _, value, _ -> apply(VrSettings.ipdHalfOf(value)) }
        view.ipdReset.setOnClickListener { apply(VrSettings.IPD_DEFAULT_HALF) }

        // V2.38：重定「正前方」的倒计时时长。它是「在限定时间内调整并稳定姿态」里的
        // 那个限定时间——摆好只需确认的人给 3–5 秒，躺下再找角度的人给 15 秒。
        // 和瞳距一样走 SettingsRepository，VrActivity 每次都新建一份，进 VR 即生效。
        var alignStep = VrSettings.alignStepOf(
            repo.current.alignCountdownMs.coerceIn(VrSettings.ALIGN_MIN_MS, VrSettings.ALIGN_MAX_MS)
        )
        var alignMs = VrSettings.ALIGN_STEPS_MS[alignStep]

        fun renderAlign() {
            view.alignValue.text = "${VrSettings.alignSeconds(alignMs)} 秒"
            setActionEnabled(view.alignMinus, alignStep > 0)
            setActionEnabled(view.alignPlus, alignStep < VrSettings.ALIGN_STEPS_MS.lastIndex)
        }

        fun applyAlign(delta: Long): Boolean {
            val nextStep = (alignStep + delta.toInt())
                .coerceIn(0, VrSettings.ALIGN_STEPS_MS.lastIndex)
            if (nextStep == alignStep) {
                renderAlign()
                return false
            }
            alignStep = nextStep
            alignMs = VrSettings.ALIGN_STEPS_MS[alignStep]
            repo.update { it.copy(alignCountdownMs = alignMs) }
            RunLog.append("pose", "重定倒计时 → ${VrSettings.alignSeconds(alignMs)} 秒")
            renderAlign()
            return true
        }

        attachHoldRepeat(view.alignMinus) { applyAlign(-1L) }
        attachHoldRepeat(view.alignPlus) { applyAlign(1L) }
        renderAlign()

        // alpha43：界面大小。按档位加减而不是连续滑杆 —— 这是戴镜前一次定好的参数，
        // 连续值要按十几次才到头，而且看不出「退一档」到底退了多少。
        var scaleIndex = VrSettings.stepOf(
            VrSettings.UI_SCALE_STEPS, repo.current.uiScalePercent
        )
        val scaleLast = VrSettings.UI_SCALE_STEPS.lastIndex

        fun renderScale() {
            view.uiScaleValue.text = VrSettings.uiScaleLabel(VrSettings.UI_SCALE_STEPS[scaleIndex])
            setActionEnabled(view.uiScaleMinus, scaleIndex > 0)
            setActionEnabled(view.uiScalePlus, scaleIndex < scaleLast)
        }

        fun applyScale(delta: Int): Boolean {
            val next = (scaleIndex + delta).coerceIn(0, scaleLast)
            if (next == scaleIndex) {
                renderScale()
                return false
            }
            scaleIndex = next
            val value = VrSettings.UI_SCALE_STEPS[next]
            repo.update { it.copy(uiScalePercent = value) }
            RunLog.append("ui", "界面大小 → ${VrSettings.uiScaleLabel(value)}")
            renderScale()
            return true
        }
        attachHoldRepeat(view.uiScaleMinus) { applyScale(-1) }
        attachHoldRepeat(view.uiScalePlus) { applyScale(1) }
        renderScale()

        // alpha43：前进 / 后退步长，同样是档位；写进 VrSettings.seekStepSeconds，
        // 控制台两个按钮与左上角文案每帧从 state.settings 读，改完进 VR 即生效。
        val stepChoices = VrSettings.SEEK_STEP_CHOICES
        var stepIndex = stepChoices.indexOf(repo.current.seekStepSeconds)
            .takeIf { it >= 0 } ?: stepChoices.indexOf(VrSettings.SEEK_STEP_DEFAULT)
        val stepLast = stepChoices.lastIndex

        fun renderStep() {
            view.seekStepValue.text = VrSettings.seekStepLabel(stepChoices[stepIndex])
            setActionEnabled(view.seekStepMinus, stepIndex > 0)
            setActionEnabled(view.seekStepPlus, stepIndex < stepLast)
        }

        fun applyStep(delta: Int): Boolean {
            val next = (stepIndex + delta).coerceIn(0, stepLast)
            if (next == stepIndex) {
                renderStep()
                return false
            }
            stepIndex = next
            val value = stepChoices[next]
            repo.update { it.copy(seekStepSeconds = value) }
            RunLog.append("ui", "快退/快进步长 → ${VrSettings.seekStepLabel(value)}")
            renderStep()
            return true
        }
        attachHoldRepeat(view.seekStepMinus) { applyStep(-1) }
        attachHoldRepeat(view.seekStepPlus) { applyStep(1) }
        renderStep()

        // 19:0x：画面与鱼眼四项。以前只有 VR 内设置浮层第 2 页能改，想预设必须先戴上头
        // 摸进去；现在手机端也能定，写的是同一份 SettingsRepository，不存在两份真相。
        val stepRefreshers = mutableListOf<() -> Unit>()
        // 鱼眼两行读数（画幅形态 / 镜头预设）要跟着张角、画面圆一起变：
        // 拨一下张角，「200 MKX」就得退回「自定义」。这两行定义在下面（要先用到
        // renderFishPreset），所以用 var lambda 打通单向可见。
        var refreshFishRows: () -> Unit = {}

        // ── 2.7.2：画面与环境拆三段（稿 `.seg`：2D 银幕 / 球面 / 鱼眼） ──────────
        // 九项平铺会把「只对鱼眼片生效」的四项和「只对 2D 片生效」的张角混在一页，
        // 用户看不出手上这部片该拨哪一项。分档是视图状态、不落盘。
        fun accentInk(): Int =
            if (isLightColor(grColor(R.attr.gr_accent))) 0xFF101B28.toInt() else Color.WHITE

        fun applyViewTab(index: Int) {
            // 2.8.2：手机端这三档已被重建为各自的卡栈（`styleSettingsPages` 里建的），
            // 原 XML 分组只剩空壳、连视图都不在树上 —— 必须切栈，不能切老分组。
            // 栈还没建出来（极端情况下这一页没走重建）才退回切老分组。
            if (phoneTabWraps.all { it != null }) {
                phoneTabWraps.forEachIndexed { i, wrap ->
                    wrap!!.visibility = if (i == index) View.VISIBLE else View.GONE
                }
            } else {
                listOf(view.viewGroup2d, view.viewGroupSphere, view.viewGroupFish)
                    .forEachIndexed { i, group ->
                        group.visibility = if (i == index) View.VISIBLE else View.GONE
                    }
            }
            listOf(view.viewTab2d, view.viewTabSphere, view.viewTabFish)
                .forEachIndexed { i, tab ->
                    val on = i == index
                    tab.isSelected = on
                    // 2.7.6：与外观页明暗三段、更新页版本线同一口径（paintSegment）——
                    // 选中 = 强调色实底 + 深字，未选中 = 卡面白底 + 1dp 描边。
                    // 这一屏原来是 gr_field 灰实底且把描边抹成 0，同族控件两种形态并存。
                    tab.backgroundTintList = null
                    tab.strokeWidth = 0
                    paintSegment(
                        tab,
                        on,
                        (21 * resources.displayMetrics.density).toInt()
                    )
                    // 2.8.5：页签 42dp 高，纵向补到 48dp（三颗各在 34dp 间隔里，横向不动）。
                    padTouchHeight(tab)
                }
        }

        // 画面尺寸按张角现算：观看距离恒 5 m、16:9 恒定，宽 = 2·d·tan(θ/2)。
        // 它不是新参数，只是把「70°」翻成「在眼前占多大」，所以只读。
        fun renderScreenSize() {
            val deg = repo.current.screenSpanDeg
            val width = 2.0 * 5.0 * kotlin.math.tan(Math.toRadians(deg / 2.0))
            view.screenSizeValue.text = String.format(
                java.util.Locale.US, "%.1f × %.1f m", width, width * 9.0 / 16.0
            )
        }

        fun renderScene() {
            view.sceneValue.text = Environment.of(repo.current.environment).label
        }

        fun renderShape() {
            view.screenShapeValue.text = getString(
                if (repo.current.screenCurved) R.string.settings_screen_shape_curved
                else R.string.settings_screen_shape_flat
            )
        }

        view.viewTab2d.setOnClickListener { applyViewTab(0) }
        view.viewTabSphere.setOnClickListener { applyViewTab(1) }
        view.viewTabFish.setOnClickListener { applyViewTab(2) }
        applyViewTab(0)

        view.sceneRow.setOnClickListener {
            showChoicePage(
                getString(R.string.settings_scene),
                Environment.entries.map { it.label }
            ) { pick ->
                repo.update { it.copy(environment = pick) }
                RunLog.append("ui", "场景 → ${Environment.of(pick).label}")
                renderScene()
            }
        }
        view.screenShapeRow.setOnClickListener {
            showChoicePage(
                getString(R.string.settings_screen_shape),
                listOf(
                    getString(R.string.settings_screen_shape_flat),
                    getString(R.string.settings_screen_shape_curved)
                )
            ) { pick ->
                repo.update { it.copy(screenCurved = pick == 1) }
                RunLog.append(
                    "ui",
                    "银幕形状 → " + if (pick == 1) "曲面" else "平面 16:9"
                )
                renderShape()
            }
        }
        renderScene()
        renderShape()
        renderScreenSize()

        fun bindStepper(
            steps: IntArray,
            read: () -> Int,
            format: (Int) -> String,
            valueView: TextView,
            minusView: View,
            plusView: View,
            onPick: (Int) -> Unit
        ) {
            // 稿里的 ± 是「浅底 + 1dp 边」的正圆钮；MaterialButton 的 OutlinedButton
            // 会把 app:cornerRadius 让给 shapeAppearance，实际渲染成圆角方块（30dp 方块
            // 只有约 8dp 圆角）。这里直接铺一层 oval 背景，形状不再由主题决定。
            val density = resources.displayMetrics.density
            fun circular(view: View) {
                (view as? android.widget.TextView)?.setTextColor(grColor(R.attr.gr_text))
                fun oval(bg: Int) = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(bg)
                    // 描边两态都留：浅色下 `gr_border` 对卡面白只有 1.4:1，它撑不起「能点」，
                    // 但能撑起「这里是一颗按钮」。判定不可用的主信号是**没有填充**，
                    // 辅信号是 muted 字；连轮廓一起收掉会让端头那颗读成一个孤零零的符号。
                    setStroke((1f * density).toInt(), grColor(R.attr.gr_border))
                }
                val onBg = oval(grColor(R.attr.gr_field))
                val offBg = oval(grColor(R.attr.gr_surface))
                view.background = onBg
                // 到端头那一颗不再是「淡一点的圆钮」，而是连形体一起收掉（见 registerActionLook）。
                registerActionLook(
                    view, onBg, offBg,
                    grColor(R.attr.gr_text), grColor(R.attr.gr_muted)
                )
            }
            circular(minusView)
            circular(plusView)
            var index = VrSettings.stepOf(steps, read())
            fun renderStepper() {
                index = VrSettings.stepOf(steps, read())
                valueView.text = format(steps[index])
                setActionEnabled(minusView, index > 0)
                setActionEnabled(plusView, index < steps.lastIndex)
            }
            fun stepDown(): Boolean {
                if (index <= 0) return false
                index -= 1
                onPick(steps[index])
                renderStepper()
                return true
            }
            fun stepUp(): Boolean {
                if (index >= steps.lastIndex) return false
                index += 1
                onPick(steps[index])
                renderStepper()
                return true
            }
            attachHoldRepeat(minusView) { stepDown() }
            attachHoldRepeat(plusView) { stepUp() }
            renderStepper()
            stepRefreshers += { renderStepper() }
        }

        bindStepper(
            VrSettings.SCREEN_SPAN_STEPS,
            { repo.current.screenSpanDeg },
            { VrSettings.screenSpanLabel(it) },
            view.screenWidthValue, view.screenWidthMinus, view.screenWidthPlus
        ) { value ->
            repo.update { it.copy(screenSpanDeg = value) }
            RunLog.append("ui", "银幕张角 → ${VrSettings.screenSpanLabel(value)}")
            renderScreenSize()
        }
        bindStepper(
            VrSettings.CONTENT_SCALE_STEPS,
            { repo.current.contentScalePercent },
            { VrSettings.contentScaleLabel(it) },
            view.contentScaleValue, view.contentScaleMinus, view.contentScalePlus
        ) { value ->
            repo.update { it.copy(contentScalePercent = value) }
            RunLog.append("ui", "画面缩放 → ${VrSettings.contentScaleLabel(value)}")
        }
        bindStepper(
            VrSettings.FISHEYE_FOV_STEPS,
            { repo.current.fisheyeFovDeg },
            { VrSettings.fisheyeFovLabel(it) },
            view.fishFovValue, view.fishFovMinus, view.fishFovPlus
        ) { value ->
            repo.update { it.copy(fisheyeFovDeg = value) }
            RunLog.append("ui", "鱼眼张角 → ${VrSettings.fisheyeFovLabel(value)}")
            refreshFishRows()
        }
        bindStepper(
            VrSettings.FISHEYE_CIRCLE_STEPS,
            { repo.current.fisheyeCirclePercent },
            { if (repo.current.fisheyeFullFrame) "不计" else VrSettings.fisheyeCircleLabel(it) },
            view.fishCircleValue, view.fishCircleMinus, view.fishCirclePlus
        ) { value ->
            // 19:2x：全画幅下画面圆不参与几何；用户来拨它即表示要圆那种形态，
            // 所以这里跟着退出全画幅（与 VR 内第 2 页同一条语义）。
            val wasFull = repo.current.fisheyeFullFrame
            repo.update { it.copy(fisheyeCirclePercent = value, fisheyeFullFrame = false) }
            if (wasFull) RunLog.append("ui", "已退出全画幅 · 画面圆 ${value}%")
            else RunLog.append("ui", "鱼眼画面圆 → ${VrSettings.fisheyeCircleLabel(value)}")
            refreshFishRows()
        }

        // 预设：一下同时改张角与画面圆，和 VR 内那四个按钮是同一条动作语义。
        // 2.8.2：手机端不再摊四枚两行胶囊，收成一行读数 + 选择页（稿 Z 的行形态）。
        val presets = FisheyePreset.entries

        // 画幅形态（圆形 / 全画幅）与镜头预设两行共用一套渲染：任一参数一变，
        // 两行读数都要跟着走（拨张角会让「200 MKX」变成「自定义」）。
        fun renderFishFrame() {
            val full = repo.current.fisheyeFullFrame
            view.fishFrameValue.text = getString(
                if (full) R.string.settings_fish_frame_full else R.string.settings_fish_frame_circle
            )
        }

        fun renderFishPreset() {
            val now = repo.current
            val hit = presets.firstOrNull {
                now.fisheyeFovDeg == it.fovDeg && now.fisheyeCirclePercent == it.circlePercent &&
                    !now.fisheyeFullFrame
            }
            view.fishPresetValue.text =
                hit?.label ?: getString(R.string.settings_fish_preset_custom)
        }

        view.fishFrameRow.setOnClickListener {
            val full = repo.current.fisheyeFullFrame
            showChoicePage(
                getString(R.string.settings_fish_frame),
                listOf(
                    getString(R.string.settings_fish_frame_circle),
                    getString(R.string.settings_fish_frame_full)
                )
            ) { pick ->
                // 已经是这一档就不写一遍（也不刷日志）。注意比的是「选中项是不是当前档」，
                // 不是 pick 与 full 的布尔相等 —— 那会把「要选全画幅」判成「已经全画幅」。
                if ((pick == 1) == full) return@showChoicePage
                repo.update { it.copy(fisheyeFullFrame = pick == 1) }
                RunLog.append(
                    "ui",
                    if (pick == 1) "鱼眼画幅 → 全画幅（四角也采样）" else "鱼眼画幅 → 圆形（圆贴边，四角不采样）"
                )
                stepRefreshers.forEach { it() }
                renderFishFrame()
                renderFishPreset()
            }
        }
        view.fishPresetRow.setOnClickListener {
            showChoicePage(
                getString(R.string.settings_fish_preset),
                presets.map { it.label }
            ) { pick ->
                val preset = presets.getOrNull(pick) ?: return@showChoicePage
                repo.update {
                    it.copy(
                        fisheyeFovDeg = preset.fovDeg,
                        fisheyeCirclePercent = preset.circlePercent,
                        fisheyeFullFrame = false
                    )
                }
                RunLog.append("ui", "鱼眼预设 → ${preset.label} / ${preset.fovDeg}° · 圆形")
                stepRefreshers.forEach { it() }
                renderFishFrame()
                renderFishPreset()
            }
        }
        renderFishFrame()
        renderFishPreset()
        refreshFishRows = {
            renderFishFrame()
            renderFishPreset()
        }

        // ── 强调色 ────────────────────────────────────────────────
        // 接线在 `buildThemeCards`（卡片要在分页之前建好）。这里不再有第二套按钮，
        // 上一版就是布局换成 themeCards、接线还留在 themeCyan 上，点哪张都没反应。

        // ── V2.5 手势：三个独立开关，不做总闸 ────────────────────────
        // 稿 .sw / .sw::after / .scr.light .sw 两套令牌：
        //   夜间 开 = 强调色轨道 + #06121A 滑块，关 = #33445C 轨道 + #C6D4E4 滑块
        //   日间 开 = 强调色轨道 + #FFFFFF 滑块，关 = #CBD6E1 轨道 + #FFFFFF 滑块
        // 之前统一拿 gr_text 当开态滑块，日间是近黑，成了「黑药丸 + 一圈强调色」。
        fun tintSwitch(sw: SwitchMaterial) {
            val light = ThemeStore.isSystemLight(this)
            val accent = grColor(R.attr.gr_accent)
            val trackOff = ContextCompat.getColor(
                this,
                if (light) R.color.switch_track_off_light else R.color.switch_track_off_dark
            )
            val thumbOn = ContextCompat.getColor(
                this,
                if (light) R.color.switch_thumb_on_light else R.color.switch_thumb_on_dark
            )
            val thumbOff = ContextCompat.getColor(
                this,
                if (light) R.color.switch_thumb_off_light else R.color.switch_thumb_off_dark
            )
            // 稿 .sw 是「46×27 胶囊轨道 + 21×21 圆钮 + 3 内缩」，.sw.off 换 #33445C / #C6D4E4。
            // Material 自带的 track/thumb 带边框、ripple、阴影，整块只有 30.9×21.3、
            // 圆钮还是 19.8×21.3 的椭圆；交给 SwitchCompat 摆位置，轨道又会被拉成控件宽
            // （53.3dp，thumbOffset 是 private 改不动）。所以轨道 + 圆钮合成一块自绘：
            // 忽略 bounds 宽度、右对齐画 46×27，圆钮按勾选态补间，像素值照抄稿的 .sw。
            // 圆钮 drawable 只留一个透明占位，保证控件盒子/文字排版不变。
            val d = resources.displayMetrics.density
            val dotSize = (21 * d).toInt() + (6 * d).toInt()
            sw.trackDrawable = SwitchPill(sw, accent, trackOff, thumbOn, thumbOff, d)
            sw.thumbDrawable = GradientDrawable().apply {
                setSize(dotSize, dotSize)
                setColor(0)
            }
            sw.stateListAnimator = null
            sw.switchPadding = 0
            sw.thumbTextPadding = 0
        }

        fun bindSwitch(
            sw: SwitchMaterial,
            read: () -> Boolean,
            write: (Boolean) -> Unit,
            label: String
        ) {
            tintSwitch(sw)
            // 2.8.5：开关本体 35dp 高，纵向补到 48dp——戴镜前后单手点这颗都是常事。
            padTouchHeight(sw)
            sw.isChecked = read()
            sw.setOnCheckedChangeListener { _, checked ->
                if (read() == checked) return@setOnCheckedChangeListener
                write(checked)
                RunLog.append("ui", "$label → ${if (checked) "开" else "关"}")
            }
        }
        bindSwitch(view.gestureShake, { repo.current.shakePage },
            { v -> repo.update { it.copy(shakePage = v) } }, "手势 · 摇头翻页")
        bindSwitch(view.gestureNod, { repo.current.nodPlay },
            { v -> repo.update { it.copy(nodPlay = v) } }, "手势 · 点头播放/暂停")
        bindSwitch(view.gestureConfirm, { repo.current.nodConfirmFormat },
            { v -> repo.update { it.copy(nodConfirmFormat = v) } }, "手势 · 点头确认格式")

        // ── V2.5 播放与显示：与 VR 内设置同一份存储 ──────────────────
        // 2.10.5：手机页的「App 亮度 / 跟随系统亮度」两个控件删掉了。
        // 它们管的是这个设置对话框自己的窗口（关掉即撤销），与 VR 内那一档亮度
        // （`vrBrightness`）是两回事；摆在同一页只会让人以为「把这里调到 100，VR 里就亮了」。
        // 现在：手机界面亮度跟随系统，VR 亮度在 VR 内调、并按 `vr_brightness` 记住。

        val systemVolume = com.gazereel.vr.player.SystemVolume(this)
        systemVolume.percent().takeIf { it >= 0 }?.let { sys ->
            val snapped = VrSettings.VOLUME_STEPS[VrSettings.stepOf(VrSettings.VOLUME_STEPS, sys)]
            if (snapped != repo.current.volume) {
                repo.update { it.copy(volume = snapped) }
            }
        }
        var volumeIdx = VrSettings.volumeStep(repo.current.volume)
        fun renderVolume() {
            view.volumeValue.text = "${volumeIdx + 1} / ${VrSettings.VOLUME_STEPS.size}"
            if (abs(view.volumeSlider.value - volumeIdx) > 0.01f) {
                view.volumeSlider.value = volumeIdx.toFloat()
            }
        }
        fun applyVolume(next: Int) {
            val c = next.coerceIn(0, VrSettings.VOLUME_STEPS.lastIndex)
            if (c != volumeIdx) {
                volumeIdx = c
                // 2.8.8：直接改系统媒体音量。原来「手机端只存档位、不动系统」，
                // 于是界面显示 3/10、系统还是 0 —— 用户听到的和看到的不是一件事。
                systemVolume.setPercent(VrSettings.VOLUME_STEPS[c])
                repo.update { it.copy(volume = VrSettings.VOLUME_STEPS[c]) }
                RunLog.append("ui", "音量档位 → ${c + 1} / ${VrSettings.VOLUME_STEPS.size}")
            }
            renderVolume()
        }
        view.volumeSlider.valueTo = VrSettings.VOLUME_STEPS.lastIndex.toFloat()
        // 2.8.5：同亮度轨道，纵向补到 48dp。
        padTouchHeight(view.volumeSlider)
        view.volumeSlider.addOnChangeListener { _, v, _ -> applyVolume(v.toInt()) }
        renderVolume()

        // 2.10.6：**「亮度跟随环境光」的权限出口**（不是亮度设置，理由见 XML 注释）。
        //
        // 用户报「退出 VR 后亮度没有跟随环境光」。根因不在 VR 侧：退出时调的是
        // `SystemBrightness.restoreAutoMode()`，它的第一道判断就是 `canWrite()` ——
        // 没有 `WRITE_SETTINGS` 直接 return，只留一条日志。这个特殊权限从没被引导过，
        // 所以真机走的一定是那条分支，2.10.5 的修复在真机上等于没做。
        //
        // 出口只能放这里：VR 内不许跳系统设置（Cardboard 里要先取出手机）。
        // 文案说的是「跟随环境光」而不是「亮度」—— 它管的是退出之后那一下重新采样，
        // 不是「把亮度调成多少」。
        val lumAuto = com.gazereel.vr.player.SystemBrightness(this)
        fun renderLumAuto() {
            // 3.0.3：这一格是三态，不是两态。授权了 ≠ 退出后就会跟随环境光：
            // 系统「自动调节亮度」若被用户关掉，退出 VR 后没有任何东西会重采样面板亮度，
            // 用户看到的现象与「没授权」一模一样（都停在 VR 那档）。笼统写「已允许」
            // 会把人引到错误的方向（他会以为授权白给了）。所以把系统那档也读出来。
            val permitted = lumAuto.canWrite()
            val autoOn = permitted && lumAuto.isAutoMode()
            view.lumAutoValue.text = getString(
                when {
                    !permitted -> R.string.settings_lum_auto_go
                    autoOn -> R.string.settings_lum_auto_ok
                    else -> R.string.settings_lum_auto_off
                }
            )
            // 2.10.7：**需要用户动手的两态都必须用强调色**（没授权 / 系统没开自动亮度）。
            // 只写了「去允许 / 已允许」时，两个词同色同重，用户扫一眼不会觉得「这里有个待办」。
            // 两态都齐了（已允许）降成 muted：它变成状态，不再是个要点的东西。
            view.lumAutoValue.setTextColor(
                grColor(if (autoOn) R.attr.gr_muted else R.attr.gr_accent)
            )
            view.lumAutoValue.alpha = 1f
        }
        view.lumAutoRow.setOnClickListener {
            if (lumAuto.canWrite()) {
                // 已授权、但系统自动亮度没开：出口在系统显示设置（本 App 改不了别人的选择）。
                RunLog.append("ui", "亮度跟随环境光 → 系统未开自动亮度，跳系统显示设置")
                runCatching { startActivity(Intent(Settings.ACTION_DISPLAY_SETTINGS)) }
                    .onFailure {
                        RunLog.append("ui", "亮度跟随环境光 → 跳转失败：${it.message}")
                        openAppSettings()
                    }
                return@setOnClickListener
            }
            RunLog.append("ui", "亮度跟随环境光 → 跳系统「修改系统设置」授权")
            runCatching {
                startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_WRITE_SETTINGS,
                        Uri.fromParts("package", packageName, null)
                    )
                )
            }.onFailure {
                // 个别 ROM 没有这个页：退回到本 App 的详情页（权限入口在那一层）。
                RunLog.append("ui", "亮度跟随环境光 → 跳转失败：${it.message}")
                openAppSettings()
            }
        }
        renderLumAuto()
        settingsRenderLumAuto = { renderLumAuto() }

        // 2.9.11（P1）：这一页开着的时候，系统侧的音量变化（侧键 / 耳机线控 / 别的 App）
        // 也要推上来。原来只在打开时读一次 —— 页面留在屏上按侧键，读数不动，
        // 又变成「看的和听的不是一件事」，这正是用户报「音量和亮度没跟系统同步」的同类。
        val volumeWatch = com.gazereel.vr.player.SystemVolume(this)
        settingsVolumeWatch?.stopObserving(this)
        settingsVolumeWatch = volumeWatch
        volumeWatch.observe(this) {
            val sys = volumeWatch.percent()
            if (sys < 0) return@observe
            val snapped = VrSettings.VOLUME_STEPS[VrSettings.stepOf(VrSettings.VOLUME_STEPS, sys)]
            if (snapped == repo.current.volume) return@observe
            repo.update { it.copy(volume = snapped) }
            volumeIdx = VrSettings.volumeStep(snapped)
            renderVolume()
            RunLog.append("ui", "音量 ← 系统 ${sys}%（页面开着时同步）")
        }

        bindSwitch(view.playSubtitles, { repo.current.subtitlesEnabled },
            { v -> repo.update { it.copy(subtitlesEnabled = v) } }, "字幕")
        bindSwitch(view.playAutoNext, { repo.current.autoNext },
            { v -> repo.update { it.copy(autoNext = v) } }, "自动连播")
        bindSwitch(view.playAutoFade, { repo.current.autoFade },
            { v -> repo.update { it.copy(autoFade = v) } }, "自动淡出")
        bindSwitch(view.playCursor, { repo.current.cursorEnabled },
            { v -> repo.update { it.copy(cursorEnabled = v) } }, "虚拟光标")
        bindSwitch(view.playWakeZone, { repo.current.wakeZoneEnabled },
            { v -> repo.update { it.copy(wakeZoneEnabled = v) } }, "唤出热区")
        // 锁定视角在手机端只落盘：进 VR 时 VrActivity 会按它初始化。
        bindSwitch(view.playLockView, { repo.current.lockView },
            { v -> repo.update { it.copy(lockView = v) } }, "锁定视角")

        render()
        if (reuse == null) {
            dialog.show()
            // 窗口尺寸要在 show 之后再定一次：SetupDialog 主题自带最小宽度，
            // 提前设会被 show 覆盖回去，结果就是一整页内容缩在一个居中小窗里。
            dialog.window?.setLayout(
                WindowManager.LayoutParams.MATCH_PARENT,
                WindowManager.LayoutParams.MATCH_PARENT
            )
        }
    }

    /**
     * 2.7.0：整页窗口的公共部分。
     *
     * 三件事：把窗口铺满、让系统条取页面的底色、把内容让进安全区。
     *
     * - 非浮窗样式（`SetupDialog.Page`）省掉了四周那圈投影，代价是窗口顶到了
     *   状态栏底下：不补安全区，「设置」标题会和时钟叠在一起。
     * - 系统条取 `gr_card` 而不是窗口外那层 `gr_bg`：整页的表面就是 card 色，
     *   两者不同会在状态栏下留一道色差缝。
     * - dim 在这里再关一次：个别机型 onStart 会把 dim 重新加回来。
     */
    private fun pageWindow(dialog: AlertDialog, content: View? = null) {
        val window = dialog.window ?: return
        // 2.7.2：把 content 到 decorView 之间的祖先高度全部设为 MATCH_PARENT。
        // AlertController 的 customPanel 是 WRAP_CONTENT，根视图写了 match_parent
        // 也会被它包回去——局域网页的「重新扫描」就是这么贴在内容下方而不是页面底部。
        // 只改祖先，不动后代，行高不受影响。
        var node: android.view.ViewParent? = content?.parent
        while (node is View && node !== window.decorView) {
            val lp = node.layoutParams ?: android.view.ViewGroup.LayoutParams(
                android.view.ViewGroup.LayoutParams.MATCH_PARENT,
                android.view.ViewGroup.LayoutParams.MATCH_PARENT
            )
            if (lp.height != android.view.ViewGroup.LayoutParams.MATCH_PARENT) {
                lp.height = android.view.ViewGroup.LayoutParams.MATCH_PARENT
                node.layoutParams = lp
            }
            node = node.parent
        }
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
        // 稿里整页底色就是 --bg(#0B1422)，卡片才是 --surface；系统条跟着页面走，
        // 否则状态栏下会横一道比页面浅的色带（先前取的是 card 色）。
        window.statusBarColor = grColor(R.attr.gr_bg)
        window.navigationBarColor = grColor(R.attr.gr_bg)
        // 浅色皮肤要深色状态栏图标，否则白底上看不见时间与信号
        val light = View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        @Suppress("DEPRECATION")
        val flags = window.decorView.systemUiVisibility
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility =
            if (ThemeStore.isSystemLight(this)) flags or light else flags and light.inv()
        val decor = window.decorView
        decor.setOnApplyWindowInsetsListener { v, insets ->
            // 2.7.0-rc4：四边都要让。上一版只让上下，横屏时右侧那条导航条
            // 正好压在设置内容的 20dp 内边距上，看起来像「控件贴边、没有间距」。
            val bars = systemBarInsets(insets)
            if (v.paddingLeft != bars[0] || v.paddingTop != bars[1] ||
                v.paddingRight != bars[2] || v.paddingBottom != bars[3]
            ) {
                v.post { v.setPadding(bars[0], bars[1], bars[2], bars[3]) }
            }
            insets
        }
        window.setLayout(
            WindowManager.LayoutParams.MATCH_PARENT,
            WindowManager.LayoutParams.MATCH_PARENT
        )
        // 窗口已经按旧尺寸排过一遍了，监听器挂上后要主动再求一次 inset，
        // 否则回调不会来，内容照样压在状态栏下面。
        decor.requestApplyInsets()
    }

    /**
     * 2.7.0：表单类弹层改成**整页**。
     *
     * 加片库、添加地址、选文件夹、片库详情这四步本来就是「进一层页面」，
     * 弹层把它们压成半屏，文件夹列表只能看到三四行，横屏还要再收一次键盘。
     * 改成整页后纵向空间一次给足，返回键、取消按钮的语义也没变。
     * 删除确认仍然留在弹层——那是一次性确认，不该占一页。
     */
    /**
     * 验收通道（只给截图与自查用）：`adb shell am start -n com.gazereel.vr/.ui.SetupActivity -e page lan`。
     *
     * 为什么需要它：模拟器 `input tap` 会间歇性丢事件，靠点击进页面截图不可复现，
     * 于是「某页长什么样」全靠碰运气。有了这个入口，一屏一条命令，浅色档也能一次拍齐。
     * 传入未知值等于什么都不做，正常运行路径完全不受影响。
     */
    private fun debugOpenPage(page: String?) {
        if (page.isNullOrBlank()) return
        binding.root.postDelayed({
            when {
                page == "picker" -> showAddPicker()
                page == "lan" -> showLanPageStandalone(null)
                // lan:mock —— 扫到多台时的版式（两列网格）也要能一条命令拍刀，
                // 空态只有一张卡，看不出网格排得对不对。
                page == "lan:mock" -> showLanPageStandalone(mockLanScan())
                // lan:mock:scan —— 稿 F 那一屏本身（扫描中首行 + 下面已经排好设备）：
                // 模拟器上 DLNA 与 SMB 两条腿几乎同时回来，中间态只有几十毫秒，
                // 真实扫描根本抓不到这一帧，版式核对只能靠它。
                page == "lan:mock:scan" -> showLanPageStandalone(mockLanScan(), mockScanning = true)
                // lan:scan:empty —— 一台都没扫到时按「停止」那一屏：页头「已停止」+ 卡里
                // 「已停止扫描」，不是「当前 Wi-Fi 下未发现设备」（喊停不等于网里没有）。
                page == "lan:scan:empty" -> showLanPageStandalone(LanScan(responders = 0), mockScanning = true)
                // lan:empty —— 「什么都没扫到」那一屏也要能一条命令拍：空态行 + 手动填的出口，
                // responders 给 0 与给正数是两句不同的话（有设备但没开共享）。
                page == "lan:empty" -> showLanPageStandalone(LanScan(responders = 0))
                page == "lan:shared" -> showLanPageStandalone(LanScan(responders = 3))
                page == "manual" -> showAddSourceDialog()
                // 片库详情（编辑）平时只能从片库卡长按/点进来，横屏版式也得能一条命令拍到。
                page == "edit" -> showEditDialog(
                    SourceEntity(
                        type = SourceType.SMB.name,
                        address = "smb://192.168.1.10/media",
                        displayName = "客厅 NAS"
                    )
                )
                // 2.7.10：弹层族补验收通道。文件浏览、片库「更多」、选择页这三个
                // 平时只能靠点击流程进（路径还各不相同），浅色下从没被逐张审过——
                // 2.7.9 补了九屏浅色，弹层仍是盲区。假数据只喂这一条调试入口。
                page == "dialog:folder" -> showFolderDialog(
                    mockBrowseState(),
                    SmbCredentials("", "")
                ) {}
                page == "dialog:menu" -> showSourceMenu(
                    SourceEntity(
                        type = SourceType.SMB.name,
                        address = "smb://192.168.1.10/media",
                        displayName = "客厅 NAS"
                    )
                )
                // dialog:choice —— 长标题 + 五行，专门压标题折行与行高。
                page == "dialog:choice" -> showChoicePage(
                    "把这一层收进片库之前，先确认下面这些子文件夹要不要一起展开",
                    listOf("电影", "剧集", "纪录片", "演唱会", "家庭录像")
                ) {}
                // dialog:delete —— 删除确认（稿 J）。平时只能沿「片库卡 › 更多操作 › 删除片库…」
                // 点进来，那一路要连着命中两个可点元素，模拟器 input tap 会丢事件；
                // 假对象只喂这一条入口，取消即无事发生（performDelete 在正按钮里）。
                page == "dialog:delete" -> confirmDelete(
                    SourceEntity(
                        type = SourceType.SMB.name,
                        address = "smb://192.168.1.10/VR/Movies",
                        displayName = "VR"
                    )
                )
                page == "update" -> checkUpdate()
                // 3.0.2：稿 A/B/C/D/Y 五屏各自一条命令直达。
                // A 主态就是首页本身；另外四屏平时要么得真删光片库、要么得等一次
                // 真扫描/真超时，版式从来没法单独拍 —— 假数据只喂这条调试入口。
                page == "home:empty" -> previewHome("empty")
                page == "home:empty-lib" -> previewHome("empty-lib")
                page == "home:scanning" -> previewHome("scanning")
                page == "home:failed" -> previewHome("failed")
                // 3.0.2：稿 V / W / X / AA 四屏各自一条命令直达。
                // X 屏就是 `settings:5`（更新页常态），另外三屏平时只有真发一版包
                // 或真等一次下载才会出现，版式从来没被单独审过——假清单只喂这条调试入口。
                page == "update:available" -> previewUpdate(UpdateState.AVAILABLE)
                page == "update:downloading" -> previewUpdate(UpdateState.DOWNLOADING)
                page == "update:mirror" -> showSettings(SETTINGS_PAGE_UPDATE)
                page == "update:mirror:open" -> {
                    showSettings(SETTINGS_PAGE_UPDATE)
                    // 展开动作挂在镜像行上，等卡片装配完再点，否则拿到的是上一页的空引用。
                    binding.root.postDelayed({ updateMirrorToggle?.invoke() }, 500L)
                }
                // 运行日志是独立 Activity，不在设置目录的七页里。
                page == "log" -> startActivity(Intent(this, LogActivity::class.java))
                page.startsWith("settings") -> {
                    val index = page.substringAfter(':', "-1").toIntOrNull() ?: -1
                    // 越界的 index 在这里丢掉：设置目录只有 0..SETTINGS_PAGE_ABOUT。
                    // 3.0.2 之前传 7 会直接 ArrayIndexOutOfBounds 把进程崩掉
                    // （buildSettingsNav.applyTitle 按 titles 下标取），通道自己崩
                    // 比报 MISS 难查得多 —— 采集脚本只能看到空树。
                    if (index <= SETTINGS_PAGE_ABOUT) showSettings(index)
                }
            }
        }, 600L)
    }

    /**
     * 只给 `home:*` 四条验收通道用的假首页。
     *
     * 不动数据库、不动片库记录：换的只是 `renderSources` 的入参与三个状态字段，
     * 冷启动一次就还原。四屏共用同一台「VR」片库，字与路径与稿 B/C/D/Y 一致。
     */
    private fun previewHome(kind: String) {
        val fake = SourceEntity(
            id = 9001L,
            type = SourceType.SMB.name,
            address = "smb://192.168.1.10/VR/Movies",
            displayName = "VR",
            lastScanAt = System.currentTimeMillis() - 3 * 60 * 60 * 1000L
        )
        homeScanPreviewing = false
        homeSourceFailures.clear()
        when (kind) {
            "empty" -> renderSources(emptyList())
            "empty-lib" -> {
                mediaCounts = mediaCounts + (fake.id to 0)
                renderSources(listOf(fake))
            }
            "scanning" -> {
                mediaCounts = mediaCounts + (fake.id to 64)
                homeScanPreviewing = true
                homeScanSourceId = fake.id
                homeScanDone = 18
                homeScanTotal = 25
                renderSources(listOf(fake))
            }
            "failed" -> {
                mediaCounts = mediaCounts + (fake.id to 0)
                homeSourceFailures[fake.id] = getString(R.string.source_fail_reason, "192.168.1.10")
                renderSources(listOf(fake))
            }
        }
    }

    /** 只给 `update:available` / `update:downloading` 用的假清单：不联网、不落盘。 */
    private fun previewUpdate(state: UpdateState) {
        val fake = UpdateManifest(
            channel = UpdateSources.GROUP_STABLE,
            versionCode = installedVersionCode() + 1,
            versionName = "3.0.3",
            sizeBytes = 35_022_438L,
            sha256 = "0".repeat(64),
            url = "https://example.invalid/GazeReel-3.0.3.apk",
            minSdk = 26,
            notes = ""
        )
        offeredUpdate = fake
        if (state == UpdateState.DOWNLOADING) {
            updatePercent = 62
            updateDoneBytes = 21_713_900L
            updateTotalBytes = fake.sizeBytes
            setUpdate(
                state,
                getString(
                    R.string.setup_update_detail_downloading,
                    "62%",
                    megabytes(fake.sizeBytes)
                )
            )
        } else {
            updatePercent = -1
            updateDoneBytes = 0L
            updateTotalBytes = 0L
            setUpdate(
                state,
                getString(
                    R.string.setup_update_detail_available,
                    currentVersion(),
                    fake.versionName,
                    megabytes(fake.sizeBytes)
                )
            )
        }
        showSettings(SETTINGS_PAGE_UPDATE)
    }

    /** 只给 `dialog:folder` 用的假浏览态：三层子目录 + 可被选的一层。 */
    private fun mockBrowseState() = BrowseState(
        type = SourceType.SMB,
        address = "smb://192.168.1.10/media",
        root = "smb://192.168.1.10",
        cursor = "/media",
        crumb = "192.168.1.10 / media",
        displayName = "客厅 NAS",
        folders = listOf(
            FolderChoice("电影", "/media/电影", "128 个视频"),
            FolderChoice("剧集", "/media/剧集", "64 个视频"),
            FolderChoice("纪录片 2024 合集", "/media/纪录片 2024 合集", "12 个视频")
        ),
        videoCount = 26,
        canChoose = true,
        canGoUp = true
    )

    private fun pageDialog(view: View): AlertDialog {
        val dialog = AlertDialog.Builder(this, ThemeStore.pageStyleOf(this)).setView(view).create()
        dialog.window?.setBackgroundDrawable(ColorDrawable(grColor(R.attr.gr_bg)))
        val full = { pageWindow(dialog, view) }
        // 2.7.1：根视图没有 layoutParams（inflate(xml, null) 就是这样）时也要补一份，
        // 否则父层按 WRAP_CONTENT 量，整页弹层的内容高度塌成内容本身，
        // 里面 ScrollView 的 weight 失效——局域网页的「重新扫描」就是这么飘在卡片下面的。
        val lp = view.layoutParams ?: ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.MATCH_PARENT
        )
        lp.width = WindowManager.LayoutParams.MATCH_PARENT
        lp.height = WindowManager.LayoutParams.MATCH_PARENT
        view.layoutParams = lp
        dialog.setOnShowListener { full() }
        return dialog
    }

    /**
     * 2.7.0：选择类列表（选场景、屏幕形态、片库「更多」）也走自己的页，不用系统的 setItems
     * ——系统 setItems 的按钮吃主题 accent（Material 默认紫），行高与字重也不归我们管。
     *
     * 2.7.10：但**不该是整页**。2.7.0 把「加片库 / 添加地址 / 选文件夹 / 片库详情」四步改整页时，
     * 这里顺手跟着走了 pageDialog，而这四处永远只有 2～3 项：整页的后果是标题和几行字贴顶、
     * 下面空出 1400px，而「取消」被摊成一条通栏裸文字——全站别处的动作都是带边距的胶囊，
     * 只有这里不是（实机菜单页：取消 x=0 w=1080、无背景）。整页是留给「要填、要读很多」的页的。
     * 现在回到居中对话框：卡片随行数长，取消是一枚右靠的次要胶囊，横屏封顶 400dp。
     */
    private fun showChoicePage(title: String, labels: List<String>, onPick: (Int) -> Unit) {
        val density = resources.displayMetrics.density
        fun px(value: Int): Int = (value * density).toInt()
        // 行的点击要收掉对话框，但对话框得等整块内容建好才能创建——先留个坑。
        var dialog: AlertDialog? = null
        val rows = mutableListOf<TextView>()
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = cardBackground()
        }
        card.addView(TextView(this).apply {
            text = title
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(grColor(R.attr.gr_text))
            setPadding(px(20), px(18), px(20), px(10))
        })
        val rowHost = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        labels.forEachIndexed { index, label ->
            if (index > 0) {
                rowHost.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        px(1).coerceAtLeast(1)
                    )
                    setBackgroundColor(grColor(R.attr.gr_divider))
                })
            }
            val row = TextView(this).apply {
                text = label
                textSize = 14f
                setTextColor(grColor(R.attr.gr_text))
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding(px(20), 0, px(20), 0)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    px(56)
                )
                isClickable = true
                isFocusable = true
            }
            rows += row
            rowHost.addView(row)
        }
        rows.forEachIndexed { index, row ->
            row.setOnClickListener {
                dialog?.dismiss()
                onPick(index)
            }
        }
        // 行多到装不下时（横屏可视高只有 411dp，五行要 285dp + 标题 + 动作区）窗口会被内容顶穿，
        // 实测横屏那一版整块「取消」落到可视区外、看都看不见。行区单套一层 ScrollView：
        // 超出给高度上限，标题和动作区永远在卡里，多出来的行自己滚。
        val listScroll = ScrollView(this).apply {
            isFillViewport = false
            // 行被高度上限截断时必须让人看出「下面还有」：滚动条常显 + 底边渐隐。
            // 只有 5 项的子文件夹选择在横屏正好差一行，不给提示就是「少了一项」。
            isVerticalScrollBarEnabled = true
            isScrollbarFadingEnabled = false
            scrollBarStyle = View.SCROLLBARS_INSIDE_OVERLAY
            isVerticalFadingEdgeEnabled = true
            setFadingEdgeLength(px(20))
            addView(rowHost)
        }
        val listNeeded = labels.size * (px(56) + 1)
        // 上限按 0.86 屏高留出标题与动作区。实测 0.90 时卡片总高顶穿窗口，
        // 底部那枚「取消」被裁得只剩半截空胶囊——窗口超高的表现就是这么静默。
        val listCap = (resources.displayMetrics.heightPixels * 0.86f).toInt() - px(150)
        if (listNeeded > listCap) {
            // 截断要落在「半个行高」上：最后一行露一半，比任何渐隐都更直白地说明下面还有。
            val unit = px(56) + 1
            val whole = (listCap / unit).coerceAtLeast(1)
            listScroll.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                ((whole + 0.5f) * unit).toInt()
            )
        }
        card.addView(listScroll)
        // 取消：一枚右靠的次要胶囊，边距与胶囊半径跟设置页的 chip 同口径，
        // 不再通栏——通栏那一版左边距是 0，误触区一直顶到屏幕两边。
        val actions = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.END
            setPadding(px(16), px(10), px(16), px(16))
        }
        actions.addView(TextView(this).apply {
            text = getString(R.string.folder_cancel)
            textSize = 14f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(grColor(R.attr.gr_muted))
            gravity = android.view.Gravity.CENTER
            setPadding(px(24), px(12), px(24), px(12))
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = px(999).toFloat()
                setColor(grColor(R.attr.gr_field))
                setStroke(px(1).coerceAtLeast(1), grColor(R.attr.gr_border))
            }
            isClickable = true
            setOnClickListener { dialog?.dismiss() }
        })
        card.addView(actions)

        val d = AlertDialog.Builder(this, ThemeStore.dialogStyleOf(this))
            .setView(card)
            .create()
        // 窗口背景交给卡片自己画：留着主题那份，圆角卡片里会再套一层方角底。
        d.window?.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        d.setOnShowListener {
            val w = d.window ?: return@setOnShowListener
            val metrics = resources.displayMetrics
            // 竖屏吃满可用宽（左右各让 24dp），横屏封顶 400dp：
            // 2 项菜单在 914dp 宽里拉成一整面，读完标题还得横着找人眼落点。
            val target = minOf(metrics.widthPixels - px(48), px(400))
            w.setLayout(target, WindowManager.LayoutParams.WRAP_CONTENT)
        }
        dialog = d
        d.show()
    }

    /**
     * 2.7.0-rc7：整页子项共用一条顶栏，规格与设置页那份完全一致（view_page_nav.xml）。
     *
     * 上一版这里是代码拼的一行「‹ 页名」：13sp muted、44dp 高、没有分隔线，
     * 而设置子页的顶栏是 54dp 行 + 48dp 箭头 + 17sp/600 页名 + 1dp 分隔线。
     * 同一层级的页面两套长相，用户每进一页都得重新找一遍返回在哪。
     *
     * `action` 是右侧动作文字（如「保存」），不给就整块隐藏，不做通栏按钮。
     */
    /**
     * 横屏表单页的排版口径：单列居中，最宽 560dp；顶部不留空带。
     *
     * 竖屏那套 411dp 的卡片直接拉成 914dp 会出两个问题（实机 2400×1080 / density 2.625）：
     * 卡片宽 860dp，一行字要横跨一屏半才读完；「手动输入地址」四个协议胶囊各占 155dp，
     * 看着像四块横幅。顶部还会留一条 20dp 的空带（各页布局自己的 paddingTop），
     * 把状态栏和顶栏切成两条——跟设置页横屏那次是同一个毛病。
     *
     * 所以横屏：左右各让出 (屏宽 − 560) / 2，顶内边距归零，顶栏直接贴着状态栏。
     * 设置页不走这里——它是「左栏导航 + 右栏内容」的两栏版式，规则在 buildSettingsNav。
     */
    private fun fitLandscapeSheet(root: View, gutterDp: Int = 24) {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        val metrics = resources.displayMetrics
        // 横屏不是「居中一条窄列」：914dp 的宽度里居中 560dp，两侧白白空掉 177dp×2，
        // 明明可以把高度换出来。横屏一律用满宽度，只留 24dp 页边，
        // 具体怎么吃这宽度交给各页：片库三块并排、局域网两列、表单左右两栏。
        val gutterPx = (gutterDp * metrics.density).toInt()
        root.setPadding(gutterPx, 0, gutterPx, root.paddingBottom)
        // 这几页的页根底色是 gr_card（竖屏整页铺满时看不出差别）。横屏窗口左被导航条让出
        // 128px、上被状态栏让出 63px，窗口底又露在页根外面，于是：状态栏一条深底、
        // 顶栏一块浅底、页根下方再一条深底——三条横带拼在一起，正是用户说的
        // 「状态条和顶栏是两截」。横屏统一退回页底 gr_bg，卡片靠自身 gr_card 浮起来。
        root.setBackgroundColor(grColor(R.attr.gr_bg))
    }

    /**
     * 横屏把「添加片库」的三张入口卡从竖着叠改成并排三块。
     *
     * 竖屏是三条 72dp 的横排卡；横屏照搬就是三行贴顶、下面空掉 500dp。并排之后每块约 280dp 宽，
     * 卡内改成图标在上、标题与副行在下，纵向高度从 226dp 收到约 100dp——高度省下来，宽度用上去。
     */
    private fun tileLandscapePicker(view: View) {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        val column = view as? LinearLayout ?: return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val cards = listOf(R.id.pickLocal, R.id.pickLan, R.id.pickManual)
            .mapNotNull { view.findViewById<LinearLayout>(it) }
        if (cards.size != 3) return
        // 不能把页根改成横排：顶栏 pageNav 是页根的第一个孩子，一条 match_parent 宽的顶栏
        // 会把后面带 weight 的三张卡压成 0 宽（实测三张卡整片消失）。三张卡另起一行容器。
        val holder = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            // 2.8.1：原来 gravity=TOP + 卡高 MATCH_PARENT，三块卡被拉成 225dp 高，
            // 卡里只有一个 60dp 图标和两行字，上下各空掉 200px——「卡把高度吃了」
            // 其实吃成了空心。改成卡高封顶 200dp、整行在剩余高度里垂直居中。
            gravity = android.view.Gravity.CENTER
            // 三块卡把顶栏以下的整片高度吃掉：只给 132dp 高的话，横屏底下会剩 300dp 空白，
            // 又回到「宽度没用好、高度也没用好」。
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f
            ).apply {
                topMargin = dp(10)
                bottomMargin = dp(8)
            }
        }
        cards.forEachIndexed { index, card ->
            (card.parent as? ViewGroup)?.removeView(card)
            card.layoutParams = LinearLayout.LayoutParams(
                0, dp(200), 1f
            ).apply {
                marginEnd = if (index == cards.lastIndex) 0 else dp(12)
                topMargin = 0
            }
            card.orientation = LinearLayout.VERTICAL
            card.gravity = android.view.Gravity.CENTER
            card.minimumHeight = 0
            card.setPadding(dp(14), dp(14), dp(14), dp(14))
            val textBlock = card.getChildAt(1) as? LinearLayout
            if (textBlock != null) {
                textBlock.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = dp(12) }
                // 副行在 280dp 宽的块里一行放不下（「扫描同一 Wi-Fi 下的 NAS 和电脑」），
                // 横屏允许折两行，别用省略号把信息吃掉。
                for (i in 0 until textBlock.childCount) {
                    val line = textBlock.getChildAt(i) as? TextView ?: continue
                    line.gravity = android.view.Gravity.CENTER_HORIZONTAL
                    if (i > 0) {
                        line.maxLines = 2
                        line.ellipsize = null
                    }
                }
            }
            holder.addView(card)
        }
        column.addView(holder)
    }

    /**
     * 横屏把「一列卡」排成多列网格。局域网设备就是一列卡，横屏一列排下去右边的宽度全浪费，
     * 而纵向只有 363dp；两列后同样的设备数只占一半高度。只排 2 张以上：空态那一张卡铺满。
     */
    private fun gridifyLandscape(list: LinearLayout, columns: Int = 2) {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        if (list.childCount < 2) return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        val items = (0 until list.childCount).map { list.getChildAt(it) }
        items.forEach { list.removeView(it) }
        var cursor = 0
        while (cursor < items.size) {
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.TOP
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            for (slot in 0 until columns) {
                val item = items.getOrNull(cursor) ?: break
                cursor++
                item.layoutParams = LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
                ).apply { if (slot < columns - 1) marginEnd = dp(12) }
                row.addView(item)
            }
            // 2.8.1：尾行不满列时补等宽占位，别把最后一张拉满整行。
            // 实拍横屏局域网 5 台：第 5 张一个人横跨两列，面积是上面四张的两倍，
            // 看着像「主设备」；它的副行文字也被拉得离标题很远。
            val filled = row.childCount
            for (slot in filled until columns) {
                row.addView(View(this).apply {
                    layoutParams = LinearLayout.LayoutParams(0, 1, 1f).apply {
                        if (slot < columns - 1) marginEnd = dp(12)
                    }
                })
            }
            list.addView(row)
        }
    }

    /**
     * 横屏「片库详情」排成三栏：名称+地址 / 账号 / 操作。
     *
     * 竖屏那套是「名称块 → 线 → 地址块 → 线 → 账号块 → 操作卡 → 提示」一路竖着叠，
     * 加起来 478dp；横屏可视高只有 209dp，怎么两栏都装不下（实测账号整块被切在折线下面）。
     * 横屏有 866dp 可用宽，账三栏之后每栏最高 172dp，一屏看完。
     * 账号块原来在信息卡内部，这里摘出来单独成卡；提示语在横屏收起——
     * 它说的「账号密码留空表示保持原样」在账号框的占位文字里已经写了，不必再占一栏高度。
     */
    private fun layoutEditLandscape(form: DialogEditSourceBinding) {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        val infoCard = form.editName.parent?.parent as? LinearLayout ?: return
        val page = form.editForm
        if (page.childCount < 3) return
        val d = resources.displayMetrics.density
        fun dp(v: Int) = (v * d).toInt()
        // 孩子顺序：0 名称块 / 1 线 / 2 地址块 / 3 线 / 4 账号块。
        val accountBlock = if (infoCard.childCount >= 5) infoCard.getChildAt(4) else null
        if (accountBlock != null) {
            infoCard.removeView(accountBlock)
            // 地址与账号之间那条线跟着走：账号搬走之后它横在信息卡底部没有由头。
            val tail = if (infoCard.childCount >= 4) infoCard.getChildAt(3) else null
            if (tail != null && tail.javaClass == View::class.java) infoCard.removeView(tail)
        }
        val opsCard = page.getChildAt(1)
        page.removeAllViews()
        // 竖屏页根上那 8dp paddingTop 在横屏正好把卡片底部挤出 7dp（实测地址行还能看全，
        // 卡的圆角底边被切）。横屏从顶栏分隔线直接起，上留白交给栏自己的 8dp。
        page.setPadding(page.paddingLeft, 0, page.paddingRight, dp(8))
        // 操作卡三行在竖屏是 56dp；横屏收成 48dp，第三行才不会压到折线下面。
        form.editBrowse.layoutParams = form.editBrowse.layoutParams.apply { height = dp(48) }
        form.editRescan.layoutParams = form.editRescan.layoutParams.apply { height = dp(48) }
        form.editNoSubfolders.minimumHeight = dp(48)
        // 三栏之后「设备地址」这一行只剩 279dp：标签与地址各吃一半，middle 省略把
        // 关键信息（IP）省掉了——实测显示成「smb://1.../media」。横屏改成上下两行：
        // 标签一行，地址占满整栏宽度，24 个字符的地址（smb://192.168.1.10/media）能整条读完。
        // 行高有 56dp 下限，两行装进去不涨高度，不会把卡顶出可视区。
        (form.editAddress.parent as? LinearLayout)?.let { row ->
            row.orientation = LinearLayout.VERTICAL
            row.gravity = android.view.Gravity.CENTER_VERTICAL
            (row.getChildAt(0) as? TextView)?.let { label ->
                label.maxLines = 1
                label.layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
                )
            }
            form.editAddress.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = dp(2) }
            form.editAddress.maxLines = 1
            form.editAddress.ellipsize = android.text.TextUtils.TruncateAt.END
        }

        val accountCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            tag = "c16g"
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { topMargin = dp(12) }
        }
        if (accountBlock != null) accountCard.addView(accountBlock)
        // 新容器不在原 XML 遍历里，卡面得自己上一遍（paintCards 就是按 tag 画卡）。
        paintCards(accountCard)

        val opsColumn = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply { topMargin = dp(12) }
            addView(opsCard)
        }

        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = android.view.Gravity.TOP
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        listOf<View>(infoCard, accountCard, opsColumn).forEachIndexed { index, column ->
            column.layoutParams = LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f
            ).apply {
                topMargin = dp(12)
                if (index < 2) marginEnd = dp(14)
            }
            row.addView(column)
        }
        page.addView(row)
    }

    /**
     * 给单个 SwitchMaterial 换成稿 `.sw` 的自绘胶囊轨道（46×27 轨道 + 21 圆钮）。
     *
     * 设置页里的开关都走 buildSettingsNav 里的 tintSwitch；横屏「手动输入地址」把这个开关
     * 挪进了底部按钮条，不在那套遍历里，得自己上同一套画法——不然 Material 默认轨道会在
     * 一个 48dp 高的盒子里被压成小半截，圆钮和轨道错位。
     */
    private fun dressSwitchPill(sw: SwitchMaterial) {
        val light = ThemeStore.isSystemLight(this)
        val accent = grColor(R.attr.gr_accent)
        val trackOff = ContextCompat.getColor(
            this, if (light) R.color.switch_track_off_light else R.color.switch_track_off_dark
        )
        val knobOn = ContextCompat.getColor(
            this, if (light) R.color.switch_thumb_on_light else R.color.switch_thumb_on_dark
        )
        val knobOff = ContextCompat.getColor(
            this, if (light) R.color.switch_thumb_off_light else R.color.switch_thumb_off_dark
        )
        val d = resources.displayMetrics.density
        val dot = (21 * d).toInt() + (6 * d).toInt()
        sw.trackDrawable = SwitchPill(sw, accent, trackOff, knobOn, knobOff, d)
        sw.thumbDrawable = GradientDrawable().apply {
            setSize(dot, dot)
            setColor(0)
        }
        sw.stateListAnimator = null
        sw.switchPadding = 0
        sw.thumbTextPadding = 0
    }

    private fun mountPageHeader(        container: ViewGroup,
        title: String,
        action: String? = null,
        onAction: (() -> Unit)? = null,
        onBack: () -> Unit
    ) {        val bar = layoutInflater.inflate(R.layout.view_page_nav, container, false)
        bar.findViewById<TextView>(R.id.pageTitle).text = title
        bar.findViewById<ImageButton>(R.id.pageBack).apply {
            imageTintList = ColorStateList.valueOf(grColor(R.attr.gr_text))
            setOnClickListener { onBack() }
            contentDescription = getString(R.string.settings_back)
        }
        bar.findViewById<TextView>(R.id.pageAction).apply {
            if (action == null || onAction == null) {
                visibility = View.GONE
            } else {
                visibility = View.VISIBLE
                text = action
                setOnClickListener { onAction() }
            }
        }
        val divider = View(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                (resources.displayMetrics.density).toInt().coerceAtLeast(1)
            )
            setBackgroundColor(grColor(R.attr.gr_divider))
        }
        container.addView(bar, 0)
        container.addView(divider, 1)
    }


    private fun noteFor(state: BrowseState): String {
        val base = if (state.canChoose) {
            "这一层有 ${state.videoCount} 个视频、${state.folders.size} 个文件夹。" +
                "选「就用这一层」只收这一层的视频，下层不会自动展开。"
        } else state.note
        return listOf(base, state.note).filter { it.isNotBlank() }
            .distinct().joinToString("  ")
    }

    private fun showFolderDialog(
        initial: BrowseState,
        creds: SmbCredentials,
        onChoose: (BrowseState) -> Unit
    ) {
        val view = DialogFolderBinding.inflate(layoutInflater)
        paintCards(view.root)
        val dialog = pageDialog(view.root)

        styleSecondary(view.folderCancel)
        // 2.7.10 横屏：动作收进顶栏，把底部那 298px 还给列表。
        // 实测横屏列表可视高只有 449px，而「返回上一层 + 三个文件夹」要 527px——
        // 最后一个文件夹必须滚动才看得见，而底部一条动作区独占 298px。
        // 竖屏不动：竖屏高度够，两枚大按钮更好点。
        val land = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        mountPageHeader(
            view.root,
            getString(R.string.folder_title),
            action = if (land) getString(R.string.folder_choose) else null,
            onAction = if (land) ({ view.folderChoose.performClick() }) else null
        ) { dialog.dismiss() }
        if (land) view.folderActions.visibility = View.GONE
        fitLandscapeSheet(view.root)
        // 动作收进顶栏后列表一直顶到页底，但最后一个文件夹行仍差 22px 被页边切掉半行
        // （实读：可视 681px，内容 703px）。横屏没有手势条要避让，底部页边从 24dp 收到 8dp。
        if (land) {
            val bottom = (8 * resources.displayMetrics.density).toInt()
            view.root.setPadding(view.root.paddingLeft, 0, view.root.paddingRight, bottom)
        }
        var state = initial

        fun render() {
            view.folderCrumb.text = "当前位置 · ${state.crumb}"
            view.folderNote.text = noteFor(state)
            setActionEnabled(view.folderUp, state.canGoUp)
            setActionEnabled(view.folderChoose, state.canChoose)
            view.folderList.removeAllViews()

            if (state.folders.isEmpty()) {
                val empty = ItemFolderBinding.inflate(layoutInflater, view.folderList, false)
                paintCards(empty.root)
                // V2.12：这行原来是写死的「这一层没有可再展开的文件夹」，
                // 共享层为空时用户看不出是设备没共享、账号没权限，还是枚举没成功。
                empty.folderName.text =
                    state.emptyHint.ifBlank { "这一层没有可再展开的文件夹" }
                empty.folderDetail.text = ""
                view.folderList.addView(empty.root)
            }
            state.folders.forEach { choice ->
                val row = ItemFolderBinding.inflate(layoutInflater, view.folderList, false)
                paintCards(row.root)
                row.folderName.text = choice.name
                row.folderDetail.text = choice.detail
                row.root.setOnClickListener {
                    view.folderNote.text = "正在打开「${choice.name}」…"
                    lifecycleScope.launch {
                        try {
                            state = browser.enter(state, choice, creds)
                            render()
                        } catch (error: Exception) {
                            view.folderNote.text = "打不开：${error.message}"
                        }
                    }
                }
                view.folderList.addView(row.root)
            }
            // 横屏：文件夹行 56dp → 50dp。动作收进顶栏后单列仍差 43px 才装得下
            // 「当前位置 + 返回上一层 + 3 个文件夹」（实读可视 660px、内容 703px），
            // 3 行各收 6dp 正好整行露出；50dp 仍在 48dp 触控线之上。
            if (land) {
                val rowH = (50 * resources.displayMetrics.density).toInt()
                for (i in 0 until view.folderList.childCount) {
                    val root = view.folderList.getChildAt(i) as? android.view.ViewGroup ?: continue
                    val inner = root.getChildAt(1) ?: continue
                    val lp = inner.layoutParams as? LinearLayout.LayoutParams ?: continue
                    inner.layoutParams = lp.apply { height = rowH }
                }
            }
        }

        view.folderUp.setOnClickListener {
            lifecycleScope.launch {
                try {
                    state = browser.up(state, creds)
                    render()
                } catch (error: Exception) {
                    view.folderNote.text = "返回失败：${error.message}"
                }
            }
        }
        view.folderCancel.setOnClickListener { dialog.dismiss() }
        view.folderChoose.setOnClickListener {
            dialog.dismiss()
            onChoose(state)
        }
        render()
        dialog.show()
    }

    // -------------------------------------------------------------- 改 / 删

    private fun showEditDialog(source: SourceEntity) {
        val view = DialogEditSourceBinding.inflate(layoutInflater)
        paintCards(view.root)
        val dialog = pageDialog(view.root)

        styleSecondary(view.editCancel)
        // 2.7.0 正式版：同加片库——顶栏挂页根，滚动时返回箭头不跟着走。
        (view.root as? ViewGroup)?.let { column ->
            mountPageHeader(column, source.displayName) { dialog.dismiss() }
            fitLandscapeSheet(view.root)
            // 横屏三栏：名称+地址 / 账号 / 操作，一屏看完，不再一列排到底。
            layoutEditLandscape(view)
        }
        var chosen = source.address
        val type = runCatching { SourceType.valueOf(source.type) }
            .getOrDefault(SourceType.LOCAL)
        // V2.45：本机视频 / 媒体服务器没有账号、目录层级这些概念。
        // 上一版一律把账号密码和「换文件夹」摆出来，用户看到的都是填不了也没用的框。
        val folderable = type == SourceType.SMB ||
            type == SourceType.WEBDAV || type == SourceType.HTTP
        val accountVisibility = if (folderable) View.VISIBLE else View.GONE
        view.editAccountLabel.visibility = accountVisibility
        view.editUser.visibility = accountVisibility
        view.editPass.visibility = accountVisibility
        view.editBrowse.visibility = accountVisibility
        view.editNoSubfolders.visibility = accountVisibility
        view.editNoSubfolders.isChecked = !source.recursive
        view.editNoSubfolders.thumbTintList = switchThumbTint()
        view.editNoSubfolders.trackTintList = switchTrackTint()
        // 对话框里显示的名字与卡片第一行保持一致（V2.6.1：卡片已改为只写片库名）。
        val shownName = SourceAddress.cardTitle(type, source.address, source.displayName)
        view.editName.setText(shownName)
        view.editAddress.text = source.address.ifBlank { getString(R.string.setup_local_title) }
        view.editNote.text = getString(
            if (folderable) R.string.edit_source_browse_note
            else R.string.edit_source_local_note
        )

        view.editBrowse.setOnClickListener {
            val creds = decodeCredentials(credentials.get(source.credentialRef))
            view.editNote.text = "正在连接…"
            lifecycleScope.launch {
                try {
                    val initial = browser.at(type, chosen, creds)
                    showFolderDialog(initial, creds) { state ->
                        chosen = state.address
                        view.editAddress.text = state.address
                        // V2.17：换了文件夹，名字跟着换 —— 用户没自己改过名字时才动，
                        // 否则会把他特意起的名字冲掉。
                        if (view.editName.text.toString().trim() == shownName) {
                            view.editName.setText(
                                SourceAddress.cardTitle(type, state.address, state.displayName)
                            )
                        }
                        view.editNote.text = getString(R.string.edit_source_ready, state.displayName)
                    }
                } catch (error: Exception) {
                    view.editNote.text = "没连上：${error.message}"
                }
            }
        }
        view.editRescan.setOnClickListener {
            dialog.dismiss()
            rescan(source)
        }
        view.editCancel.setOnClickListener { dialog.dismiss() }
        view.editSave.setOnClickListener {
            // 名字留在原来的值上（= 用户没自己改过），就交给 saveEdit 按新地址重新生成，
            // 免得换了文件夹之后卡片上还写着旧文件夹的名字。
            val typed = view.editName.text.toString().trim()
            val name = if (typed == shownName) "" else typed
            val user = view.editUser.text.toString().trim()
            val pass = view.editPass.text.toString()
            val recursive = !view.editNoSubfolders.isChecked
            dialog.dismiss()
            saveEdit(source, chosen, name, user, pass, recursive)
        }
        dialog.show()
    }

    private fun saveEdit(
        source: SourceEntity,
        address: String,
        name: String,
        user: String,
        pass: String,
        recursive: Boolean
    ) {
        setBusy(true, "正在保存并重新扫描…")
        lifecycleScope.launch {
            val updated = withContext(Dispatchers.IO) {
                val type = runCatching { SourceType.valueOf(source.type) }
                    .getOrDefault(SourceType.LOCAL)
                val oldRef = source.credentialRef
                val newRef = if (user.isNotBlank() || pass.isNotEmpty()) {
                    val alias = "src_${type.name.lowercase()}_${System.currentTimeMillis()}"
                    credentials.put(alias, encodeCredentials(user, pass))
                    alias
                } else oldRef
                val label = name.ifBlank { SourceAddress.displayName(type, address) }
                val next = source.copy(
                    address = address, displayName = label, credentialRef = newRef,
                    recursive = recursive
                )
                database.sourceDao().update(next)
                // alpha35 / 数据层：旧凭证可能还被同一台设备的其它文件夹片库共用。
                if (oldRef.isNotBlank() && oldRef != newRef &&
                    database.sourceDao().countByCredentialRef(oldRef) == 0
                ) credentials.remove(oldRef)
                // 换了目录、或者改了递归范围，旧索引都要丢掉，否则会留下打不开的幽灵条目。
                if (address != source.address || recursive != source.recursive) {
                    purgeMedia(source.id)
                }
                next
            }
            setBusy(false)
            hideTopStatusNow()
            // 3.0.6 / 稿 C：编辑后的重扫也走同一条列表 52dp 状态条，不再往顶部 statusBar 写常驻回执。
            enqueueHomeScan(updated, forceRefresh = true)
        }
    }

    /**
     * V2.17：临时在 VR 里藏起一个片库。
     * 只改 enabled，索引、断点、凭证全部保留 —— 用户要的是「先别看它」，不是「删掉」。
     */
    private fun toggleVisible(source: SourceEntity) {
        val next = !source.enabled
        lifecycleScope.launch {
            withContext(Dispatchers.IO) { database.sourceDao().setEnabled(source.id, next) }
            renderStatus(
                Status.OK,
                if (next) "「${source.displayName}」已显示" else "「${source.displayName}」已隐藏",
                if (next) "进 VR 就能看到它。" else "索引和断点都还在；点「显示」就回来。",
                if (next) "已显示" else "已隐藏"
            )
        }
    }

    /**
     * V2.18：在同一台设备上再选一个文件夹 —— 不填 IP、不填账号。
     *
     * 上一版我理解错了：加了个「＋ 加片库」，点开还是要用户自己填地址。
     * 用户原话是「我说的是不用重新填 IP 和凭据，不是不知道怎么手动添加」。
     * 所以这个入口必须**从已有片库出发**：拿它的主机和它已经记住的凭证直接连回去，
     * 用户只做一件事——在看得见的目录里点一个文件夹。
     */
    private fun addFolderTo(source: SourceEntity) {
        val type = runCatching { SourceType.valueOf(source.type) }
            .getOrDefault(SourceType.SMB)
        val creds = decodeCredentials(credentials.get(source.credentialRef))
        // SMB 要从主机开始（root 会自己列出共享）；网盘 / 网页目录从当前地址往上都一样。
        val start = if (type == SourceType.SMB) {
            parseUncFull(source.address).first
        } else {
            source.address
        }
        setBusy(true, "正在连回「${source.displayName}」…")
        lifecycleScope.launch {
            // 注意：runCatching 放在 withContext 外面再 getOrNull()。
            // 写在里面会让整个 lambda 的类型推导绕一圈，编译期容易把返回值认成别的类型。
            val opened = withContext(Dispatchers.IO) {
                runCatching { browser.root(type, start, creds) }
            }.getOrNull()
            setBusy(false)
            if (opened == null) {
                renderStatus(
                    Status.ERR,
                    "「${source.displayName}」这次没连上",
                    "用的是它已经记住的账号。检查设备是否在线，或者点这一行的「编辑」看看。",
                    "需检查"
                )
                return@launch
            }
            showFolderDialog(initial = opened, creds = creds) { chosen ->
                // 复用同一套凭证：saveNew 会比对同主机同账号，直接接住 credentialRef。
                // 扫描范围沿用这个片库自己的设置，别悄悄把递归改成默认值。
                saveNew(type, chosen, creds.user, creds.password, source.recursive)
            }
        }
    }

    /**
     * 3.0.2 / 稿 C + D：重扫不再是黑盒，而是「状态条 + 卡片同步变色 + 可停止」的一件事。
     *
     * 三处变化：
     * 1. 进度从数据层逐条回传（分母是视频条目数），界面只按 120ms 节流重画，
     *    不跟着每一条重排整页；
     * 2. 变成 Job，可以停：停下后这句「已停止」直接写进状态条，而不是闪一个 toast；
     * 3. 失败不再只弹一句就跑 —— 记进 `homeSourceFailures`，状态条转成错误态，
     *    卡片带红边，动作从「停止」变「重试」，用户能原地再来一次。
     */
    private fun rescan(source: SourceEntity) {
        enqueueHomeScan(source, forceRefresh = true)
    }

    /** 把首页重扫请求排进单执行队列：正在跑的或已排队的同源不重复入队，其它源排入队列自动接续（不再静默丢弃）。 */
    private fun enqueueHomeScan(source: SourceEntity, forceRefresh: Boolean) {
        if (source.id in homeScanPendingIds) {
            RunLog.append("scan", "重新扫描已在运行或队列中 · ${source.displayName}")
            return
        }
        homeScanPendingIds.add(source.id)
        homeScanQueue.addLast(HomeScanTask(source, forceRefresh))
        homeSourceFailures.remove(source.id)
        if (homeScanJob?.isActive != true) {
            startNextHomeScan()
        } else {
            RunLog.append("scan", "重新扫描入队等待 · ${source.displayName}（前方队列 ${homeScanQueue.size - 1} 个）")
            renderSources(currentSources)
        }
    }

    private fun hasListStatusStrip(): Boolean =
        homeScanPreviewing ||
            (homeScanSourceId != 0L && homeScanJob?.isActive == true) ||
            homeSourceFailures.keys.any { id -> currentSources.any { it.id == id } }

    private fun hideTopStatusNow() {
        lastStatus = StatusLine(Status.IDLE, "", "", "")
        binding.statusBar.visibility = View.GONE
        addBinding?.let { form ->
            form.addSourceNote.visibility = View.GONE
            form.addSourceNote.text = ""
        }
    }

    /** 后台补该源海报（不占用扫描状态条；与启动补图经 `MediaIndexer.posterMutex` 串行，按源去重）。 */
    private fun launchHomePosters(sourceId: Long) {
        if (!homePosterRunningIds.add(sourceId)) return
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                indexer.refreshPosters(sourceId) {
                    lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
                }
            } finally {
                homePosterRunningIds.remove(sourceId)
            }
        }
    }

    private fun startNextHomeScan() {
        if (homeScanJob?.isActive == true) return
        if (homeScanQueue.isEmpty()) {
            homeScanJob = null
            homeScanSourceId = 0L
            homeScanDone = 0
            homeScanTotal = 0
            if (!homeScanPreviewing) hideTopStatusNow()
            renderSources(currentSources)
            return
        }
        val task = homeScanQueue.removeFirst()
        val source = task.source
        val myGen = ++homeScanGen
        homeScanSourceId = source.id
        homeScanDone = 0
        homeScanTotal = 0
        homeScanTouchedAt = System.currentTimeMillis()
        homeSourceFailures.remove(source.id)
        // 3.0.6：不调用 setBusy(true) 点亮顶部 statusBar——首页扫描只有列表里那一条 52dp scanStrip（稿 C）。
        hideTopStatusNow()
        RunLog.append("smb", "重新扫描 · ${source.address} · forceRefresh=${task.forceRefresh}")
        val job = lifecycleScope.launch(start = kotlinx.coroutines.CoroutineStart.LAZY) {
            var failureText: String? = null
            val result: Int = try {
                withContext(Dispatchers.IO) {
                    if (database.sourceDao().byId(source.id) == null) {
                        -2 // 排队期间被用户删除的片源：直接跳过，不报错误条
                    } else {
                        indexer.scan(source, forceRefresh = task.forceRefresh, includePosters = false) { done, total ->
                            val now = System.currentTimeMillis()
                            // 节流：几千条视频时每条都发一次主线程消息会把列表抖成筛子。
                            if (now - homeScanTouchedAt >= 120 || done == total) {
                                homeScanTouchedAt = now
                                homeScanDone = done
                                homeScanTotal = total
                                runOnUiThread {
                                    if (homeScanGen == myGen && homeScanJob?.isActive == true) {
                                        renderSources(currentSources)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (ce: CancellationException) {
                -2
            } catch (error: Throwable) {
                RunLog.append("scan", "重新扫描失败 · ${source.address} · ${error.message}")
                failureText = scanFailureReason(error, source)
                -1
            }
            if (myGen == homeScanGen) {
                homeScanPendingIds.remove(source.id)
                homeScanJob = null
                homeScanDone = 0
                homeScanTotal = 0
                if (result >= 0) {
                    homeSourceFailures.remove(source.id)
                    launchHomePosters(source.id)
                } else if (result == -1) {
                    // 稿 D：失败只画列表里那一条错误条（带「重试」），不再同时亮顶部 ERR 卡。
                    homeSourceFailures[source.id] = failureText ?: getString(
                        R.string.source_fail_reason, source.address.substringAfter("://").substringBefore('/')
                    )
                }
                startNextHomeScan()
            }
        }
        homeScanJob = job
        // 先 start 让 Job 进入 active，再画列表：否则 LAZY Job 在 renderSources 瞬间还不 active，
        // 3.0.6 的首帧会漏掉那条 52dp scanStrip（短扫描甚至整场都看不到进度条）。
        job.start()
        renderSources(currentSources)
    }

    /** 稿 D 那句副标题：只留「哪台出了什么」，不把整段异常铺到界面上。 */
    private fun scanFailureReason(error: Throwable, source: SourceEntity): String {
        val raw = error.message.orEmpty()
        val host = source.address.substringAfter("://").substringBefore('/')
            .substringBefore('@').ifBlank { source.displayName }
        return when {
            raw.contains("auth", true) || raw.contains("401", true) || raw.contains("denied", true) ->
                "$host 认证失败"
            raw.contains("refused", true) -> "$host 拒绝连接"
            raw.contains("unreachable", true) || raw.contains("NoRoute", true) -> "$host 不可达"
            else -> getString(R.string.source_fail_reason, host)
        }
    }

    /** 稿 C 的「停止」：取消当前扫描并清空待扫队列，同时清掉顶部可能残留的 busy 条。 */
    private fun stopScan() {
        RunLog.append("smb", "用户停止重扫 · sourceId=$homeScanSourceId · 清空队列 ${homeScanQueue.size} 项")
        homeScanGen++
        homeScanQueue.clear()
        homeScanPendingIds.clear()
        homeScanJob?.cancel()
        homeScanJob = null
        homeScanSourceId = 0L
        homeScanDone = 0
        homeScanTotal = 0
        hideTopStatusNow()
        renderSources(currentSources)
    }

    private fun confirmDelete(source: SourceEntity) {
        showThemed(
            AlertDialog.Builder(this, ThemeStore.dialogStyleOf(this))
                .setTitle("删除「${source.displayName}」？")
                .setMessage("只从本机移除这个片库和它的索引、断点记录；设备里的视频文件不会被动到。")
                .setNegativeButton(R.string.folder_cancel, null)
                .setPositiveButton(R.string.setup_delete) { _, _ -> performDelete(source) }
        )
    }

    private fun performDelete(source: SourceEntity) {
        setBusy(true, "正在移除片库…")
        lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                purgeEverything(source.id)
                database.sourceDao().deleteById(source.id)
                // alpha35 / 数据层：先删行、再数引用，只有没人用了才动凭证。
                // 同主机多文件夹共用一个 credentialRef，无条件删会集体连不上。
                val ref = source.credentialRef
                if (ref.isNotBlank() && database.sourceDao().countByCredentialRef(ref) == 0) {
                    credentials.remove(ref)
                }
                // 删到 0 就记一笔：VR 侧不许再把「手机里的视频」偷偷补回来。
                markSourcesEmptied(database.sourceDao().all().isEmpty())
            }
            setBusy(false)
            renderStatus(
                Status.OK,
                "已删除「${source.displayName}」",
                "设备内的文件未改动；重新添加时再次选择入口。",
                "已移除"
            )
        }
    }

    /**
     * 记下「片库是不是被用户手动删光了」。
     *
     * 写 `false` 的时机是**新建片库**——用户又加回来了，「没有片库」不再成立。
     */
    private fun markSourcesEmptied(emptied: Boolean) {
        getSharedPreferences("gazereel", MODE_PRIVATE).edit()
            .putBoolean(KEY_SOURCES_EMPTIED, emptied).apply()
    }

    /**
     * 分段控件（多选一）的选中态：**实底强调色 + 压在它上面的字**。
     *
     * 外观页明暗三段、更新页版本线两段、添加流程的协议段，原来三处各写一遍
     * 「强调色 13% 淡底 + 45% 描边 + 强调色字」。中性档下 accent 本身就是深墨，
     * 13% 淡底算出来是一片浅灰：选中项成了一颗灰胶囊，跟没选中的「白底 + 细描边」
     * 几乎同色（实拍就是一块灰，用户的原话是「不能拿灰色代替主色」）。
     *
     * 现在统一走这里：选中 = accent 实底、字取 `gr_deep`——这个令牌的语义正是
     * 「压在强调色上的文字」（浅色主题里它是白的、深色主题里它是深的），
     * 四支强调色 × 两套明暗都成立，不用再按色号猜字色。
     */
    private fun paintSegment(cell: TextView, on: Boolean, cornerPx: Int) {
        val accent = grColor(R.attr.gr_accent)
        val hair = (resources.displayMetrics.density).toInt().coerceAtLeast(1)
        cell.background = GradientDrawable().apply {
            cornerRadius = cornerPx.toFloat()
            setColor(if (on) accent else grColor(R.attr.gr_surface))
            setStroke(hair, if (on) accent else grColor(R.attr.gr_border))
        }
        cell.setTextColor(if (on) grColor(R.attr.gr_deep) else grColor(R.attr.gr_text))
    }

    /**
     * 「恢复 / 保存」这类动作在当前状态下没有可做的事时，**不给它可点的样子**。
     *
     * 瞳距已经等于默认值时的「恢复 62.0 mm」、更新源没改过时的「保存」、
     * 本来就在用内置源时的「恢复内置源」——三个按钮点下去什么都不会变，
     * 点完界面也没有任何反馈，看起来就是「按钮坏了」。压到 45% 透明度并摘掉点击，
     * 比让人去点一个空动作诚实。
     */
    /**
     * 登记过两态外观的动作控件：`[可用背景, 不可用背景]` 与 `[可用字色, 不可用字色]`。
     *
     * 之前「空动作」只有一条 `alpha = 0.45`。深色主题下 45% 压下去肉眼可见；浅色主题下
     * field 底 `#EAF0F6` 压 45% 之后是 `#F6F8FB`，与卡片白只差 1.06:1 —— 实测像素，
     * 就是「看不出哪个能点」。所以带形体的控件（正圆 ±、胶囊）改成切两套绘制：
     * 可用 = 有形体 + 强调/正文色，不可用 = **回落到卡面** + muted 字（形体消失才叫不可点）。
     * 没登记的（描边图标钮、纯文字动作）继续退回透明度。
     */
    private val actionShapes =
        java.util.WeakHashMap<View, Array<android.graphics.drawable.Drawable>>()
    private val actionInks = java.util.WeakHashMap<View, IntArray>()

    /** 每个父容器一份命中区转发器：同一行里的 − 与 + 共用它（一个 ViewGroup 只挂一个 delegate）。 */
    private val padDelegates = java.util.WeakHashMap<android.view.ViewGroup, PadTouchDelegate>()

    /** 每枚控件要不要扩命中区。说明行「本来就一行」时会被关掉，登记必须跟着撤。 */
    private val padWanted = java.util.WeakHashMap<View, Boolean>()

    /** 已登记的命中带（窗口坐标）：算下一条带时用它避开别人的带，别互相抢。 */
    private val padBands = java.util.WeakHashMap<View, android.graphics.Rect>()

    /**
     * 2.8.4：步进钮「按住连发」。
     *
     * ± 圆钮直径只有 34dp（稿 `.stp .k`），一次一档从 40° 拨到 100° 要按十几次。
     * 按住 [STEP_HOLD_DELAY_MS] 起跑，之后每 [STEP_HOLD_INTERVAL_MS] 走一档，
     * 到端头 [step] 回 false 自停。松手与取消都撤掉回调；长按期间已经走过档的，
     * 松手那一下不再补一步，否则「按到端头再松手」会多跳一格。
     */
    private fun attachHoldRepeat(view: View, step: () -> Boolean) {
        val main = android.os.Handler(android.os.Looper.getMainLooper())
        var repeated = false
        val tick = object : Runnable {
            override fun run() {
                repeated = true
                // 页面被关掉后残留的回调不再往下走（view 已脱离窗口）。
                if (!view.isAttachedToWindow) return
                if (!step()) return
                main.postDelayed(this, STEP_HOLD_INTERVAL_MS)
            }
        }
        val arm = Runnable { tick.run() }
        padTouchHeight(view)
        view.setOnTouchListener { _, event ->
            when (event.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN -> {
                    repeated = false
                    main.postDelayed(arm, STEP_HOLD_DELAY_MS)
                }
                android.view.MotionEvent.ACTION_UP,
                android.view.MotionEvent.ACTION_CANCEL -> {
                    main.removeCallbacks(arm)
                    main.removeCallbacks(tick)
                }
            }
            false
        }
        view.setOnClickListener {
            if (repeated) {
                repeated = false
                return@setOnClickListener
            }
            step()
        }
    }

    /**
     * 把 [view] 的纵向可点范围补到 48dp（[STEP_TOUCH_HEIGHT_DP]）。
     *
     * 为什么不直接把视图拔高：这些件的高度都是稿面值（± 34dp 圆、开关 35dp、
     * 分段页签 42dp、小胶囊 28dp），视图一拔高，行高跟着长，卡高就被顶出稿值
     * （2.8.4 首版把 ± 拔到 48dp，「界面与操作」卡1 从 243 变 248dp，被九屏数值
     * 对账当场拦下）。所以尺寸一律不动，改由父容器转发落在上下空档里的触摸。
     *
     * 同一个父容器里可能有多枚（− 与 +、两颗胶囊），一个 ViewGroup 只能挂一个
     * TouchDelegate，于是每个父容器共用一份 [PadTouchDelegate]，各自登记自己的矩形。
     * 转发走 `dispatchTouchEvent` 而不是 `onTouchEvent`：长按连发挂在 OnTouchListener
     * 上，只有 dispatch 这条路才会经过它——用 onTouchEvent 会变成「点得中但按不住」。
     *
     * 可以在 addView 之前调用（工厂里造出来就登记），父容器与尺寸等 layout 之后再取。
     */
    private fun padTouchHeight(view: View, wanted: Boolean = true) {
        padWanted[view] = wanted
        fun apply() {
            // 明确关掉的（说明行本来就只占一行、点了不该有反应）：把登记撤干净，
            // 否则扩展带留着就变成「点得中但什么都不发生」——比没补更坏。
            if (padWanted[view] != true) {
                padDelegates.values.forEach { it.remove(view) }
                return
            }
            if (view.width <= 0 || view.height <= 0) return
            val target = (STEP_TOUCH_HEIGHT_DP * resources.displayMetrics.density).toInt()
            // 先算「真实可点带」，不能拿 view.height 当高度：滑块这类件的框大于它真正
            // 能收到的区域（2.8.5 实测：亮度滑块自己量出来 126px=48dp，但它的底边压在
            // 行容器底边上、被祖先裁掉 16px，实机可点带只有 110px=41.9dp；按 view.height
            // 算出来 extra=0，整条补丁直接空转，这就是三轮改参都没反应的原因）。
            val vLoc = IntArray(2)
            view.getLocationInWindow(vLoc)
            val band = android.graphics.Rect(vLoc[0], vLoc[1], vLoc[0] + view.width, vLoc[1] + view.height)
            var above = view.parent as? View
            while (above != null) {
                val pLoc = IntArray(2)
                above.getLocationInWindow(pLoc)
                if (!band.intersect(pLoc[0], pLoc[1], pLoc[0] + above.width, pLoc[1] + above.height)) return
                above = above.parent as? View
            }
            val extra = ((target - band.height()) / 2).coerceAtLeast(0)
            if (extra == 0) {
                padBands.remove(view)
                return
            }
            // 两条带不能互相抢：说明行就压在明暗三段下面，按上下各半补，上面那半会跟
            // 三段的扩展带叠在一起（2.8.6 实测：点在 548~557 由「跟随系统」段收走，
            // 说明行只剩 557~673 = 44.6dp）。所以先看别的可点件登记的带谁近，近的一侧
            // 整条让出去、把 48dp 一份不差地补到另一侧。
            val halfTop = band.top - extra
            val halfBottom = band.bottom + extra
            var nearTop = false
            var nearBottom = false
            for ((other, rect) in padBands) {
                if (other === view) continue
                if (rect.right <= band.left || rect.left >= band.right) continue
                if (!other.isShown) continue
                if (rect.bottom in (band.top - extra + 1)..band.top) nearTop = true
                if (rect.top in band.bottom..(band.bottom + extra - 1)) nearBottom = true
            }
            val topExtra: Int
            val bottomExtra: Int
            when {
                nearTop && !nearBottom -> { topExtra = 0; bottomExtra = extra * 2 }
                nearBottom && !nearTop -> { topExtra = extra * 2; bottomExtra = 0 }
                else -> { topExtra = extra; bottomExtra = extra }
            }
            // 往上找**装得下整条扩展带**的宿主：行容器往往正好贴住件的高度，两条带全在
            // 它外面，挂在它身上等于没挂。
            var host = view.parent as? android.view.ViewGroup
            while (host != null) {
                val hLoc = IntArray(2)
                host.getLocationInWindow(hLoc)
                val top = band.top - hLoc[1] - topExtra
                val bottom = band.bottom - hLoc[1] + bottomExtra
                if (top >= 0 && bottom <= host.height) {
                    val rect = android.graphics.Rect(
                        band.left - hLoc[0], top, band.right - hLoc[0], bottom
                    )
                    val pad = padDelegates.getOrPut(host) {
                        PadTouchDelegate(view).also { host.touchDelegate = it }
                    }
                    pad.put(rect, view, vLoc[0] - hLoc[0], vLoc[1] - hLoc[1])
                    padBands[view] = android.graphics.Rect(
                        band.left, band.top - topExtra, band.right, band.bottom + bottomExtra
                    )
                    return
                }
                host = host.parent as? android.view.ViewGroup
            }
        }
        // 尺寸要等第一次 layout 才有（构建期 left/top/height 全是 0、parent 也还是空，
        // 那时算出来的矩形会落在行首，点上去毫无反应——2.8.4 首版就是这么假绿了一次）。
        // 之后每次重排（换皮肤、转屏、字体放大）都按新位置重登记。
        apply()
        view.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> apply() }
        // 首次 layout 时祖先可能还没量完（宿主挑错的典型症状：登记到更高的容器上，
        // 从此再也收不到事件）。整棵树排完再补一次。
        view.post { apply() }
    }

    /**
     * 多个「放大命中区」子视图共用的 TouchDelegate：命中谁就把事件原样转给谁。
     *
     * 基底类的 `onTouchEvent` 只认一个 bounds + 一个 delegateView，这里把登记表接管
     * 过来；坐标按「矩形左上 vs 目标在宿主里的原点」平移，用完再平移回去，事件对象不被改写。
     * 原点必须单独存：宿主可能是隔了几层的祖先，`target.left` 只是它在自己父容器里的位置。
     */
    private class PadTouchDelegate(anchor: View) : android.view.TouchDelegate(android.graphics.Rect(), anchor) {
        private class Hit(val rect: android.graphics.Rect, val view: View, val ox: Int, val oy: Int)

        private val targets = ArrayList<Hit>()
        private var active: Hit? = null

        fun put(rect: android.graphics.Rect, target: View, ox: Int, oy: Int) {
            targets.removeAll { it.view === target }
            targets.add(Hit(rect, target, ox, oy))
        }

        fun remove(target: View) {
            targets.removeAll { it.view === target }
            if (active?.view === target) active = null
        }

        override fun onTouchEvent(event: android.view.MotionEvent): Boolean {
            if (event.actionMasked == android.view.MotionEvent.ACTION_DOWN) active = null
            val hit = active ?: targets.firstOrNull {
                it.rect.contains(event.x.toInt(), event.y.toInt())
            }?.also { active = it } ?: return false
            // 宿主坐标 → 目标视图坐标：减掉目标在宿主里的原点。不是减 rect 的偏移——
            // rect 比视图大一圈，减 rect 会让扩展带里的点落到负坐标上（2.8.5 前两版就是
            // 这么把滑块带内的点「转」成了视图形状之外的点，点得中但值不动）。
            val dx = -hit.ox.toFloat()
            val dy = -hit.oy.toFloat()
            event.offsetLocation(dx, dy)
            val handled = hit.view.dispatchTouchEvent(event)
            event.offsetLocation(-dx, -dy)
            if (event.actionMasked == android.view.MotionEvent.ACTION_UP ||
                event.actionMasked == android.view.MotionEvent.ACTION_CANCEL
            ) {
                active = null
            }
            return handled
        }
    }

    private fun registerActionLook(
        target: View,
        onBg: android.graphics.drawable.Drawable,
        offBg: android.graphics.drawable.Drawable,
        onInk: Int,
        offInk: Int
    ) {
        actionShapes[target] = arrayOf(onBg, offBg)
        actionInks[target] = intArrayOf(onInk, offInk)
    }

    private fun setActionEnabled(target: android.view.View, enabled: Boolean) {        target.isEnabled = enabled
        target.isClickable = enabled
        val shapes = actionShapes[target]
        val inks = actionInks[target]
        if (shapes != null && inks != null) {
            val slot = if (enabled) 0 else 1
            target.alpha = 1f
            target.background = shapes[slot]
            (target as? android.widget.TextView)?.setTextColor(inks[slot])
            return
        }
        target.alpha = if (enabled) 1f else 0.45f
    }

    /**
     * V2.18：**只清索引，不清断点。**
     *
     * 真机反馈「隐藏之后再显示回来，断点被清除了」——隐藏本身没动断点，
     * 是改递归范围 / 换文件夹时这里把断点一起删了。断点是用户攒下来的东西，
     * 改一次扫描范围不该丢；断点现在挂在 `sourceId:path` 上，路径没变就还能续上。
     * 只有真正删除片库（[performDelete]）才连断点一起清。
     */
    private suspend fun purgeMedia(sourceId: Long) {
        database.formatOverrideDao().deleteBySourcePrefix("$sourceId:")
        database.mediaDao().deleteBySource(sourceId)
        indexer.deletePosters(sourceId)
    }

    /** 删片库才用这个：断点也一起清，不留孤儿数据。 */
    private suspend fun purgeEverything(sourceId: Long) {
        purgeMedia(sourceId)
        database.progressDao().deleteBySourcePrefix("$sourceId:")
    }

    // ------------------------------------------------------------ 片库列表

    private fun renderSources(sources: List<SourceEntity>) {
        currentSources = sources
        val totalVideos = mediaCounts.values.sum()
        // 2.7.1 片库头一行：左边「片库」+ 真实计数，右边「＋ 添加片库」。
        // 空库时副行给下一步，有库时给计数——同一行不写两句结论。
        //
        // 2.8.7：横屏空库改按稿 T3——副行给计数（0 个片库 · 0 个视频），下一步交给
        // 列表区那一句空态。横屏宽出来的中下部原本是一大片空白：头一行说完
        // 「添加片库后放入纸盒」，下面就什么都没有，看着像没渲染完。
        val landEmpty = resources.configuration.orientation == Configuration.ORIENTATION_LANDSCAPE
        val scanning = homeScanJob?.isActive == true || homeScanPreviewing
        val scanningSource = if (scanning) sources.firstOrNull { it.id == homeScanSourceId } else null
        val failed = homeSourceFailures.entries.firstOrNull { entry -> sources.any { it.id == entry.key } }
        val emptyCount = sources.count { (mediaCounts[it.id] ?: 0) == 0 }
        val usableCount = sources.size - emptyCount
        // 3.0.2 / 稿 A–D、Y 的副行：同一个位置只回答「现在能看多少」。
        // 扫描中先说可进入（正是用户担心「重扫是不是把库弄没了」的时刻），
        // 有库连不上时说「还能用的」有几台，全空时说「为空」。
        binding.setupSub?.text = when {
            sources.isEmpty() && landEmpty -> getString(R.string.source_library_count, 0, 0)
            sources.isEmpty() -> getString(R.string.setup_sub)
            scanningSource != null -> getString(R.string.setup_sub_ready)
            failed != null -> getString(R.string.source_library_count_usable, usableCount, totalVideos)
            emptyCount == sources.size -> getString(R.string.source_library_empty_count, sources.size)
            else -> getString(R.string.source_library_count, sources.size, totalVideos)
        }
        styleSourcePill(sources.isEmpty())
        binding.sourceList.removeAllViews()
        // V2.46 / P0：文字恒为「进入 VR」——空库与否是页内的事，按钮不兼职报状态。
        binding.enterVrButton.text = getString(R.string.setup_enter)

        // 2.7.3：空库不再往列表里塞一行「尚无片库 / 点＋添加片库开始 / 空」。
        // 那一行和顶部引导条说的是同一句话，两块白卡上下叠着，谁也分不清哪个是提示、
        // 哪个是对象；而且它们长得一样，读起来就像「有两件事」。空就空着——标题、
        // 副标题与右上「＋ 添加片库」已经把下一步说完，点「进入 VR」时的引导条再补来源。
        //
        // 3.0.2 修正：2.7.3 撤掉的是「一块和引导条同形的白卡」，不是「任何空态」。
        // 稿 B 要的是居中、无底无边的两行字（`.empty{margin-top:64px;text-align:center}`
        // + 17sp 主句 + 12.5sp 说明）——它和顶栏不是一个形状，也就不会读成两件事。
        // 竖屏补这一块；横屏仍走 2.8.7 那一句（横屏高度紧，稿 T3 已经定过）。
        val cyan = grColor(R.attr.gr_accent)
        val muted = grColor(R.attr.gr_muted)
        if (sources.isEmpty() && !landEmpty) {
            binding.sourceList.addView(buildSourceEmptyBlock())
        }
        if (sources.isEmpty() && landEmpty) {
            binding.sourceList.addView(TextView(this).apply {
                text = getString(R.string.source_empty_hint)
                textSize = 15f
                setTextColor(muted)
                gravity = android.view.Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (72 * resources.displayMetrics.density).toInt() }
            })
        }
        // 3.0.2 / 稿 C、D：一条 52dp 状态条，永远在卡片之上、只占一条。
        // 同时只有一件「正在进行/需要处理」的事，所以它只画一条，不做列表。
        when {
            scanningSource != null -> binding.sourceList.addView(buildScanStrip(scanningSource, null))
            failed != null -> {
                val target = sources.firstOrNull { it.id == failed.key }
                if (target != null) {
                    binding.sourceList.addView(buildScanStrip(target, failed.value))
                }
            }
        }
        sources.forEach { source ->
            val row = ItemSourceBinding.inflate(layoutInflater, binding.sourceList, false)
            val count = mediaCounts[source.id] ?: 0
            val isScanning = scanningSource?.id == source.id
            val isQueued = !isScanning && source.id in homeScanPendingIds
            val failure = homeSourceFailures[source.id]
            paintCards(row.root)
            // 扫描中/连不上：这一张卡要能自己说明状态，用户不必回状态条里找是哪一条（稿 C）。
            // 只换描边色，不动背景——背景带着 16dp 内距，换成条状的 drawable 会把卡压扁。
            if (isScanning || failure != null) {
                val edge = if (failure != null) R.attr.gr_err else R.attr.gr_busy
                (row.root.background?.mutate() as? GradientDrawable)?.setStroke(
                    (1f * resources.displayMetrics.density).toInt(),
                    grColor(edge)
                )
            }
            val sourceType = runCatching { SourceType.valueOf(source.type) }
                .getOrDefault(SourceType.LOCAL)
            // V2.6.1：第一行只写片库名 —— 旧写法从 IP 开头，同一网段的片库截断后长得一样。
            // 主机与完整路径放到最后一行（字号最小，整串放得下，也不再出现 \\ 语法）。
            val title = SourceAddress.cardTitle(sourceType, source.address, source.displayName)
            row.sourceTitle.text = title
            val addressText = SourceAddress.addressLabel(sourceType, source.address)
            // 2.7.3：0 个视频不再只是一个数字——那正是用户不知道该干嘛的时刻。
            // 有片就给计数，没片就给出口（同一行的「重新扫描」就在右边）。
            // 3.0.2 / 稿 Y：0 个视频的卡把出口从「未发现影片」换成「0 个视频 · 目录」，
            // 并让右侧 chip 直接变成「扫描」——动作放到那张卡上，不再顶一条全局提示。
            row.sourceSubtitle.text = when {
                isScanning -> if (homeScanTotal > 0) {
                    getString(R.string.source_scan_card, homeScanDone, homeScanTotal)
                } else {
                    getString(R.string.source_scan_prepare)
                }
                isQueued -> getString(R.string.source_scan_prepare)
                failure != null && count == 0 -> getString(
                    R.string.source_last_sync,
                    lastSyncLabel(source.lastScanAt)
                )
                count == 0 -> getString(
                    R.string.source_empty_lib_line,
                    addressText.ifBlank { title }
                )
                else -> getString(R.string.source_video_count, count)
            }
            row.sourceChip.text = when {
                !source.enabled -> getString(R.string.source_hidden)
                count == 0 -> getString(R.string.source_scan_chip)
                else -> chipFor(source)
            }
            row.sourceChip.setTextColor(if (source.enabled) cyan else muted)
            // 只有在「这张卡确实没片可看」时 chip 才兼职按钮，常态它仍是类型标签。
            row.sourceChip.setOnClickListener(
                if (source.enabled && count == 0) View.OnClickListener { rescan(source) } else null
            )
            if (addressText.isNotBlank() && addressText != title) {
                row.sourceAddress.text = addressText
                row.sourceAddress.visibility = View.VISIBLE
            } else {
                row.sourceAddress.visibility = View.GONE
            }
            // 3.0.2：卡片上的点跟着状态走（稿 C 的 warn、稿 D 的 bad），常态仍是强调色。
            tintRow(
                row,
                when {
                    failure != null -> grColor(R.attr.gr_err)
                    isScanning -> grColor(R.attr.gr_busy)
                    source.enabled -> cyan
                    else -> muted
                }
            )
            row.sourceHide.text = getString(
                if (source.enabled) R.string.setup_hide else R.string.setup_show
            )
            row.sourceHide.setTextColor(
                if (source.enabled) grColor(R.attr.gr_text) else grColor(R.attr.gr_accent)
            )
            if (!source.enabled) {
                // 隐藏的片库压暗一点，但仍然留在列表里，随时能点回来。
                row.sourceTitle.alpha = 0.55f
                row.sourceSubtitle.alpha = 0.55f
                row.sourceAddress.alpha = 0.55f
            }
            // 整行可点 = 编辑（V2.18 真机反馈后定的，保留）。
            row.root.setOnClickListener { showEditDialog(source) }
            row.sourceHide.setOnClickListener { toggleVisible(source) }
            // 只有网络片源才有「再加一个文件夹」这回事；本机与媒体服务器没有目录概念。
            val folderable = source.type == SourceType.SMB.name ||
                source.type == SourceType.WEBDAV.name ||
                source.type == SourceType.HTTP.name
            row.sourceAddFolder.visibility = if (folderable) View.VISIBLE else View.GONE
            row.sourceAddFolder.setOnClickListener { addFolderTo(source) }
            row.sourceRescan.setOnClickListener { rescan(source) }
            row.sourceMore.setOnClickListener { showSourceMenu(source) }
            fitSourceRowLandscape(row)
            binding.sourceList.addView(row.root)
        }
        // 双保险：无论哪个入口最后写过 statusBar，列表里已有状态条时顶部 statusBar 一律不显示（最多一条）。
        if (hasListStatusStrip()) binding.statusBar.visibility = View.GONE
    }

    /**
     * 3.0.2 / 稿 B 的空态块：居中、无底无边、两行字。
     *
     * 稿：`.empty{margin-top:64px;text-align:center;padding:0 20px}`，
     * 主句 17sp/700，说明 12.5sp / line-height 19px / muted。
     * 它不是卡片：没有 surface 底、没有描边，所以在页上读起来是「这页现在是空的」，
     * 不是「又多了一个对象」——2.7.3 撤掉的那块问题就在这里。
     */
    private fun buildSourceEmptyBlock(): LinearLayout {
        val density = resources.displayMetrics.density
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = android.view.Gravity.CENTER_HORIZONTAL
            setPadding((20 * density).toInt(), (64 * density).toInt(), (20 * density).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        }
        wrap.addView(TextView(this).apply {
            text = getString(R.string.source_empty_title)
            textSize = 17f
            typeface = android.graphics.Typeface.DEFAULT_BOLD
            setTextColor(grColor(R.attr.gr_text))
            gravity = android.view.Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            )
        })
        wrap.addView(TextView(this).apply {
            text = getString(R.string.source_empty_body)
            textSize = 12.5f
            setTextColor(grColor(R.attr.gr_muted))
            gravity = android.view.Gravity.CENTER
            // 稿 .em 的 line-height 19px@12.5px ≈ 1.52 倍
            setLineSpacing(0f, 1.52f)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = (8 * density).toInt() }
        })
        return wrap
    }

    /**
     * 3.0.2 / 稿 C、D 的那条 52dp 状态条。`failure == null` 是扫描中，否则是连不上。
     *
     * 一条只说一件事：主句「在做什么 / 什么坏了」，副句「到哪一步 / 哪台出的什么问题」，
     * 右侧一个动作（停止 / 重试）。三件齐全，所以这条不需要 toast 配合。
     */
    private fun buildScanStrip(source: SourceEntity, failure: String?): View {
        val strip = ItemScanStripBinding.inflate(layoutInflater, binding.sourceList, false)
        val bad = failure != null
        if (bad) strip.root.background = ContextCompat.getDrawable(this, R.drawable.bg_setup_strip_bad)
        strip.stripTitle.text = if (bad) {
            getString(R.string.source_fail_running, source.displayName)
        } else {
            getString(R.string.source_scan_running, source.displayName)
        }
        strip.stripSub.text = if (bad) {
            failure
        } else if (homeScanTotal > 0) {
            getString(R.string.source_scan_step, homeScanDone, homeScanTotal)
        } else {
            getString(R.string.source_scan_prepare)
        }
        val tone = grColor(if (bad) R.attr.gr_err else R.attr.gr_busy)
        strip.stripDot.background?.mutate()?.setTint(tone)
        strip.stripAction.text = getString(
            if (bad) R.string.source_retry else R.string.source_scan_stop
        )
        strip.stripAction.setTextColor(if (bad) tone else grColor(R.attr.gr_muted))
        strip.stripAction.setOnClickListener {
            if (bad) rescan(source) else stopScan()
        }
        return strip.root
    }

    /** 稿 D 的「上次同步 09:12」：只到分钟，跨天补日期，不给秒。 */
    private fun lastSyncLabel(lastScanAt: Long): String {
        if (lastScanAt <= 0L) return "—"
        val fmt = if (android.text.format.DateUtils.isToday(lastScanAt)) "HH:mm" else "MM-dd HH:mm"
        return java.text.SimpleDateFormat(fmt, java.util.Locale.getDefault())
            .format(java.util.Date(lastScanAt))
    }

    /**
     * V2.45：删除不再和「重扫」并排放在卡片上。
     * 以前它是 32dp 的小字，紧挨着常用动作，误触就是一次不可逆的清理。
     * 现在收进「更多」，而且 confirmDelete 仍有二次确认。
     */
    private fun showSourceMenu(source: SourceEntity) {
        showChoicePage(
            getString(R.string.source_more_title, source.displayName),
            listOf(
                getString(R.string.source_more_edit),
                getString(R.string.source_more_delete)
            )
        ) { which ->
            when (which) {
                0 -> showEditDialog(source)
                1 -> confirmDelete(source)
            }
        }
    }

    /** 卡片上不写协议缩写，写「这是什么」。 */
    private fun chipFor(source: SourceEntity): String = when (source.type) {
        SourceType.LOCAL.name -> "本机"
        SourceType.SMB.name -> "共享"
        SourceType.WEBDAV.name -> "网盘"
        SourceType.HTTP.name -> "网页目录"
        SourceType.DLNA.name -> "媒体服务器"
        else -> source.type
    }

    /** V2.45：状态点跟着片库显隐变色；胶囊与动作按钮改用固定底，不再整体染色。 */
    private fun tintRow(row: ItemSourceBinding, color: Int) {
        row.sourceDot.background?.mutate()?.setTint(color)
    }

    /**
     * 横屏把片库卡从「两行」收成「一行」：三个动作搬到首行右侧。
     *
     * 竖屏 411dp 宽时，三个等宽动作每个 120dp 正好；横屏卡宽 866dp，同样三个等宽动作
     * 变成三条 280dp 的长条（实测就是「重新扫描 / 隐藏」两条横幅），下面还空着 300dp。
     * 横屏改成：动作跟信息同行、按内容宽（最小 88dp），卡片从 130dp 收到 76dp——
     * 同样的高度能多看几台片库，宽度也不再被大按钮浪费。
     */
    private fun fitSourceRowLandscape(row: ItemSourceBinding) {
        if (resources.configuration.orientation != Configuration.ORIENTATION_LANDSCAPE) return
        val card = row.root as? LinearLayout ?: return
        val header = card.getChildAt(0) as? LinearLayout ?: return
        val actionRow = row.sourceRescan.parent as? LinearLayout ?: return
        val density = resources.displayMetrics.density
        fun dp(v: Int) = (v * density).toInt()
        val buttons = listOf(row.sourceRescan, row.sourceAddFolder, row.sourceHide)
        if (buttons.all { it.visibility != View.VISIBLE }) {
            // 空态卡：三个动作全隐，整行（含 12dp marginTop）一起收掉。
            actionRow.visibility = View.GONE
            return
        }
        for (button in buttons) {
            actionRow.removeView(button)
            button.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, dp(40)
            ).apply { marginStart = dp(6) }
            button.minimumWidth = dp(88)
            button.setPadding(dp(14), 0, dp(14), 0)
            // 插到胶囊之前：右缘仍是「本机」与「更多」，动作贴着信息来源。
            val anchor = header.indexOfChild(row.sourceChip).let { if (it < 0) header.childCount else it }
            header.addView(button, anchor)
        }
        actionRow.visibility = View.GONE
    }
}
