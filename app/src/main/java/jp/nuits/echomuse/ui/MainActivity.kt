package jp.nuits.echomuse.ui

import android.Manifest
import jp.nuits.echomuse.R
import android.app.Activity
import android.app.AlertDialog
import android.app.KeyguardManager
import android.content.ActivityNotFoundException
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.graphics.SurfaceTexture
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.media.MediaMetadataRetriever
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import android.text.Editable
import android.text.InputType
import android.text.TextWatcher
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewOutlineProvider
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.Window
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.ConversationMode
import jp.nuits.echomuse.service.CommandPermissions
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseService
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.echomuse.service.MediaAccessService
import jp.nuits.echomuse.service.ScreenStage
import jp.nuits.muse.protocol.AvatarAssets
import jp.nuits.muse.protocol.GadgetStateStore
import jp.nuits.muse.wakeword.WakeSensitivity
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.sin

class PerimeterFrameView(context: android.content.Context) : View(context) {
    enum class SignalMode {
        OFF,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        WARNING,
        ERROR,
    }

    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
    }
    private val sweepPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }
    private val rect = RectF()
    private val strokeWidthPx = dp(9f)
    private var mode: SignalMode = SignalMode.OFF
    private var dimFactor: Float = 1f
    private var countdownEnd = 0L
    private val border = Path()
    private val remainingBorder = Path()
    private val measure = PathMeasure()
    private var phaseStartMs = System.currentTimeMillis()

    fun setCountdown(seconds: Int) {
        if (seconds == 0 && countdownEnd == 0L) return
        if (seconds > 0 && countdownEnd != 0L) return
        countdownEnd = if (seconds == 0) 0L else android.os.SystemClock.uptimeMillis() + seconds * 1000L
        invalidate()
    }

    fun setSignal(newMode: SignalMode, nightDim: Boolean) {
        val changed = mode != newMode || dimFactor != (if (nightDim) 0.55f else 1f)
        mode = newMode
        dimFactor = if (nightDim) 0.55f else 1f
        if (changed) {
            phaseStartMs = System.currentTimeMillis()
            invalidate()
        }
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (mode == SignalMode.OFF) return

        val now = System.currentTimeMillis()
        val t = (now - phaseStartMs) / 1000.0
        val half = strokeWidthPx / 2f
        rect.set(half, half, width - half, height - half)

        val baseColor = when (mode) {
            SignalMode.OFF -> return
            SignalMode.CONNECTING -> 0xFF38BDF8.toInt() // Sky Blue
            SignalMode.LISTENING -> 0xFF00D4FF.toInt() // Bright Cyan
            SignalMode.THINKING -> 0xFFA78BFA.toInt() // Violet
            SignalMode.SPEAKING -> 0xFF34D399.toInt() // Emerald
            SignalMode.WARNING -> 0xFFF59E0B.toInt() // Amber
            SignalMode.ERROR -> 0xFFEF4444.toInt() // Coral Red
        }

        val pulse = when (mode) {
            SignalMode.CONNECTING -> (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 2 * PI / 1.4))).toFloat()
            SignalMode.SPEAKING -> (0.65 + 0.35 * (0.5 + 0.5 * sin(t * 2 * PI / 0.9))).toFloat()
            SignalMode.THINKING -> 0.55f
            else -> 0.95f
        }
        val alpha = (255 * pulse * dimFactor).toInt().coerceIn(40, 255)
        strokePaint.strokeWidth = strokeWidthPx
        strokePaint.color = (baseColor and 0x00FFFFFF) or (alpha shl 24)
        if (countdownEnd != 0L && mode == SignalMode.LISTENING) {
            val fraction = ((countdownEnd - android.os.SystemClock.uptimeMillis()) / 5000f).coerceIn(0f, 1f)
            border.rewind()
            border.addRoundRect(rect, dp(10f), dp(10f), Path.Direction.CW)
            measure.setPath(border, true)
            remainingBorder.rewind()
            measure.getSegment(0f, measure.length * fraction, remainingBorder, true)
            strokePaint.color = 0x40FFD38A
            canvas.drawPath(border, strokePaint)
            strokePaint.color = 0xFFFFD38A.toInt()
            canvas.drawPath(remainingBorder, strokePaint)
            if (fraction > 0f) postInvalidateDelayed(33L)
            return
        }
        canvas.drawRoundRect(rect, dp(10f), dp(10f), strokePaint)

        if (mode == SignalMode.THINKING) {
            val cycle = ((t % 1.2) / 1.2).toFloat()
            val pos = if (cycle < 0.5f) cycle * 2f else (1f - cycle) * 2f
            val bandW = width * 0.28f
            val left = pos * (width - bandW)
            sweepPaint.color = (0xFFC4B5FD.toInt() and 0x00FFFFFF) or ((240 * dimFactor).toInt() shl 24)
            canvas.drawRoundRect(left, 0f, left + bandW, strokeWidthPx * 1.15f, dp(4f), dp(4f), sweepPaint)
        }

        if (mode == SignalMode.CONNECTING || mode == SignalMode.THINKING || mode == SignalMode.SPEAKING) {
            postInvalidateDelayed(33L)
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class StageVisualizerView(context: android.content.Context) : View(context) {
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private var phase: CallPhase = CallPhase.LISTENING
    private var smoothedLevel = 0.15f

    fun updateState(callPhase: CallPhase, micRms: Int) {
        phase = callPhase
        val norm = (micRms / 1800f).coerceIn(0.08f, 1.0f)
        smoothedLevel = smoothedLevel * 0.55f + norm * 0.45f
        invalidate()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val cx = width / 2f
        val cy = height / 2f
        val t = System.currentTimeMillis() / 1000.0

        when (phase) {
            CallPhase.LISTENING -> {
                paint.color = Color.WHITE
                val barW = dp(9f)
                val gap = dp(9f)
                val maxH = dp(112f).coerceAtMost(height * 0.78f)
                val minH = dp(22f)
                val weights = floatArrayOf(0.55f, 0.85f, 1.0f, 0.82f, 0.52f)
                val totalW = weights.size * barW + (weights.size - 1) * gap
                var x = cx - totalW / 2f
                for (i in weights.indices) {
                    val wave = (0.85 + 0.15 * sin(t * 7.0 + i * 0.9)).toFloat()
                    val h = (minH + (maxH - minH) * smoothedLevel * weights[i] * wave).coerceIn(minH, maxH)
                    canvas.drawRoundRect(x, cy - h / 2f, x + barW, cy + h / 2f, barW / 2f, barW / 2f, paint)
                    x += barW + gap
                }
                postInvalidateDelayed(40L)
            }
            CallPhase.THINKING -> {
                val r = dp(12f)
                val gap = dp(34f)
                for (i in -1..1) {
                    val pulse = (0.35 + 0.65 * (0.5 + 0.5 * sin(t * 5.0 - i * 0.85))).toFloat()
                    val alpha = (255 * pulse).toInt().coerceIn(60, 255)
                    paint.color = (0xFFA78BFA.toInt() and 0x00FFFFFF) or (alpha shl 24)
                    val radius = r * (0.8f + 0.3f * pulse)
                    canvas.drawCircle(cx + i * gap, cy, radius, paint)
                }
                postInvalidateDelayed(40L)
            }
            else -> {
                val r = dp(24f)
                val pulse = (0.45 + 0.55 * (0.5 + 0.5 * sin(t * 4.0))).toFloat()
                paint.color = (0xFF38BDF8.toInt() and 0x00FFFFFF) or ((220 * pulse).toInt() shl 24)
                canvas.drawCircle(cx, cy, r * (0.85f + 0.2f * pulse), paint)
                postInvalidateDelayed(40L)
            }
        }
    }

    private fun dp(v: Float): Float =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, resources.displayMetrics)
}

class MainActivity : Activity() {
    private val uiScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var dashboardJob: Job? = null

    private lateinit var rootFrame: FrameLayout
    private var commandBanner: TextView? = null
    private lateinit var perimeterView: PerimeterFrameView
    private lateinit var dimScrimView: View

    // Mode containers
    private lateinit var standbyContainer: FrameLayout
    private lateinit var suspendedPanel: FrameLayout
    private var dismissedSuspension: String? = null
    private lateinit var callContainer: FrameLayout
    private lateinit var setupContainer: FrameLayout
    private lateinit var settingsOverlay: FrameLayout

    // Standby views
    private lateinit var talk: ImageView
    private lateinit var homePanel: HomePanel
    private lateinit var motion: StandbyMotion
    private lateinit var dashboardImage: ImageView
    private lateinit var suspendedImage: ImageView
    private lateinit var callImage: ImageView
    private lateinit var wallpaperSettings: WallpaperSettings
    private var homeDialog: AlertDialog? = null
    private var dlnaHostDialog: AlertDialog? = null
    private lateinit var clockTextView: TextView
    private lateinit var dateTextView: TextView
    private lateinit var pinnedNoticeView: TextView
    private lateinit var nightButton: TextView
    private lateinit var settingsNightButton: TextView

    private lateinit var callScrim: View
    private lateinit var callBodyFrame: FrameLayout
    private lateinit var callHeaderText: TextView
    private lateinit var callLiveVideoView: TextureView
    private lateinit var callAvatarImage: ImageView
    private lateinit var stageVisualizer: StageVisualizerView
    private lateinit var captionScrollView: ScrollView
    private lateinit var captionTextView: TextView
    private lateinit var jumpLatestBtn: TextView
    private lateinit var bargeInBtn: TextView
    private lateinit var hangupBtn: TextView
    private lateinit var callName: TextView
    private lateinit var callMode: TextView
    private var callAvatarOnLeft: Boolean? = null

    // Avatar & live H.264 media state
    private lateinit var standbyPortrait: FrameLayout
    private lateinit var standbyAvatar: ImageView
    private lateinit var standbyAvatarVideo: TextureView
    private lateinit var standbyTitle: TextView
    private var standbyClipAssets: AvatarAssets? = null
    private var loadedStillModified = 0L
    private var loadedStillLength = 0L
    private var loadedAssets: AvatarAssets? = null
    private var avatarJob: Job? = null
    private lateinit var callAvatarVideo: TextureView
    private var clipPlayer: MediaPlayer? = null
    private var clipTarget: TextureView? = null
    private var playingClip: File? = null
    private var playingAssets: AvatarAssets? = null
    private var resumed = false
    private var callLiveSurface: Surface? = null
    private var lastLiveVideoW: Int = 0
    private var lastLiveVideoH: Int = 0

    // Setup views
    private lateinit var setupStepHeader: TextView
    private lateinit var setupCloseBtn: TextView
    private lateinit var setupTitle: TextView
    private lateinit var setupStatus: TextView
    private lateinit var setupPrimaryBtn: TextView
    private lateinit var setupSecondaryBtn: TextView
    private lateinit var setupHelpTitle: TextView
    private lateinit var setupHelp: TextView

    // Settings views
    private lateinit var tokenStatus: TextView
    private lateinit var pairStatus: TextView
    private lateinit var wakeSwitch: android.widget.Switch
    private lateinit var layoutSwapSwitch: android.widget.Switch
    private lateinit var dlnaSwitch: android.widget.Switch
    private lateinit var dlnaHostButton: TextView
    private lateinit var modeButtons: Map<ConversationMode, TextView>
    private lateinit var sensitivityButtons: Map<WakeSensitivity, TextView>

    private var userScrolledUp = false
    private var lastAutoScrollResetJob: Job? = null
    private var lastRenderedTranscript = ""

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FMT = DateTimeFormatter.ofPattern("M月d日　EEEE", Locale.JAPANESE)
        private const val REQ_PERMISSIONS = 2001
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        ensureScreenUnlockedAndAwake()

        EchoMuseRuntime.initialize(this)
        EchoMuseService.start(this)

        buildLayout()
        wallpaperSettings.restore()
        window.applyImmersiveFullscreen()
        window.decorView.post { window.applyImmersiveFullscreen() }
        requestRuntimePermissionsIfNeeded()

        uiScope.launch {
            EchoMuseRuntime.state.collect { st ->
                renderState(st)
            }
        }
    }

    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        ensureScreenUnlockedAndAwake()
        window.applyImmersiveFullscreen()
    }

    private fun ensureScreenUnlockedAndAwake() {
        setShowWhenLocked(true)
        setTurnScreenOn(true)
        getSystemService(KeyguardManager::class.java)?.requestDismissKeyguard(this, null)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    override fun onResume() {
        super.onResume()
        resumed = true
        renderState(EchoMuseRuntime.state.value)
        window.applyImmersiveFullscreen()
        EchoMuseRuntime.refreshPermissions()
        val permissions = EchoMuseRuntime.commandPermissions
        permissions.openSettings = ::openCommandSettings
        val command = permissions.takeOnReturn() ?: return
        uiScope.launch {
            val message = withContext(Dispatchers.IO) {
                command.retry(SystemClock.elapsedRealtime()) { name, params, owner ->
                    EchoMuseRuntime.executeDeviceCommand(name, params, owner)
                }
            }
            showCommandResult(message)
        }
    }

    private fun openCommandSettings(command: CommandPermissions.Pending): Boolean {
        val intent = if (command.brightness) {
            Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:$packageName"))
        } else {
            Intent(Settings.ACTION_NOTIFICATION_LISTENER_DETAIL_SETTINGS).putExtra(
                Settings.EXTRA_NOTIFICATION_LISTENER_COMPONENT_NAME,
                ComponentName(this, MediaAccessService::class.java).flattenToString(),
            )
        }
        return try {
            startActivity(intent)
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    private fun showCommandResult(message: String) {
        commandBanner?.let { rootFrame.removeView(it) }
        val banner = label(message, 23, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 25f)
            setPadding(24, 12, 24, 12)
            maxWidth = 864
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        commandBanner = banner
        val layout = FrameLayout.LayoutParams(WRAP_CONTENT, WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL)
        layout.bottomMargin = 32
        rootFrame.addView(banner, layout)
        banner.postDelayed({
            if (commandBanner === banner) {
                rootFrame.removeView(banner)
                commandBanner = null
            }
        }, 5_000L)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        window.applyImmersiveFullscreen()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) window.applyImmersiveFullscreen()
        if (::motion.isInitialized) updateStandbyActivity(hasFocus)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) motion.touch(true)
        val handled = super.dispatchTouchEvent(event)
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            motion.touch(false)
        }
        return handled
    }

    private fun updateStandbyActivity(focused: Boolean = hasWindowFocus()) {
        val visible = resumed && focused &&
            settingsOverlay.visibility != View.VISIBLE && homeDialog == null
        wallpaperSettings.setVisible(visible && (standbyContainer.isShown || suspendedPanel.isShown))
        val active = visible && standbyContainer.isShown
        motion.setActive(active)
        val assets = standbyClipAssets
        if (active && assets != null && avatarJob?.isActive != true) {
            showClip(standbyAvatarVideo, assets.idleClip, assets)
        } else {
            if (clipTarget === standbyAvatarVideo) releaseClip()
            standbyAvatarVideo.visibility = View.GONE
        }
    }

    private fun closeSettings() {
        dlnaHostDialog?.dismiss()
        settingsOverlay.visibility = View.GONE
        updateStandbyActivity()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (::settingsOverlay.isInitialized && settingsOverlay.visibility == View.VISIBLE) {
            closeSettings()
            return
        }
        val st = EchoMuseRuntime.state.value
        when (st.effectiveStage) {
            ScreenStage.CALL -> {
                EchoMuseRuntime.hangupCall("back_button")
                return
            }
            ScreenStage.SETUP -> {
                if (st.setupOverrideStep != null && st.hasSdkToken && st.isPaired) {
                    EchoMuseRuntime.openSetupStep(null)
                    return
                }
            }
            ScreenStage.STANDBY -> {
                // Resident smart-display screen: ignore stray Back gestures so the UI stays visible.
                return
            }
        }
        @Suppress("DEPRECATION")
        super.onBackPressed()
    }

    override fun onPause() {
        EchoMuseRuntime.commandPermissions.openSettings = null
        resumed = false
        super.onPause()
        stopDashboard()
        releaseClip()
    }

    override fun onDestroy() {
        releaseClip()
        EchoMuseRuntime.attachVideoSurface(null)
        callLiveSurface?.release()
        callLiveSurface = null
        homeDialog?.dismiss()
        dlnaHostDialog?.dismiss()
        wallpaperSettings.dismiss()
        uiScope.cancel()
        super.onDestroy()
    }

    private fun requestRuntimePermissionsIfNeeded() {
        val required = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            add(Manifest.permission.ACCESS_FINE_LOCATION)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                add(Manifest.permission.BLUETOOTH_ADVERTISE)
                add(Manifest.permission.BLUETOOTH_CONNECT)
            }
        }
        val needed = required.filter { checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }

        if (needed.isNotEmpty()) {
            requestPermissions(needed.toTypedArray(), REQ_PERMISSIONS)
        } else {
            EchoMuseRuntime.refreshPermissions()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        EchoMuseRuntime.refreshPermissions()
    }

    @Deprecated("Activity result callback for the platform document picker")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == WallpaperSettings.PICK_IMAGE && resultCode == RESULT_OK) {
            data?.let { wallpaperSettings.preview(it) }
        }
    }

    private fun buildLayout() {
        rootFrame = FrameLayout(this).apply {
            setBackgroundColor(0xFF11172E.toInt())
        }

        standbyContainer = buildStandbyLayout()
        callContainer = buildCallLayout()
        setupContainer = buildSetupLayout()
        suspendedPanel = buildSuspendedLayout()
        wallpaperSettings = WallpaperSettings(this, uiScope, dashboardImage, suspendedImage, callImage)
        settingsOverlay = buildSettingsOverlay()

        perimeterView = PerimeterFrameView(this)
        dimScrimView = View(this).apply {
            setBackgroundColor(0x66000000)
            visibility = View.GONE
            isClickable = false
        }

        rootFrame.addView(standbyContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(callContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(setupContainer, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(suspendedPanel, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(settingsOverlay, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(perimeterView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))
        rootFrame.addView(dimScrimView, FrameLayout.LayoutParams(MATCH_PARENT, MATCH_PARENT))

        setContentView(rootFrame)
        updateClockText()
    }

    // Pixel coordinates match the fixed 960 x 480 Echo Show panel.
    private fun FrameLayout.place(view: View, x: Int, y: Int, w: Int, h: Int) {
        addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
    }

    private fun openSettings() {
        renderSettings(EchoMuseRuntime.state.value)
        settingsOverlay.visibility = View.VISIBLE
        updateStandbyActivity()
    }

    private fun buildNightButton() = roundButton(R.drawable.ic_moon, "夜間モード") {
        EchoMuseRuntime.toggleNightDim()
    }

    private fun TextView.updateNightButton(dim: Boolean) {
        if (tag == dim) return
        tag = dim
        icon(if (dim) R.drawable.ic_sun else R.drawable.ic_moon, 26)
        contentDescription = if (dim) "通常の明るさ" else "夜間モード"
    }

    private fun showHomeSettings() {
        if (homeDialog != null) return
        // Keep the caller underneath until dismissal, including the first frame of the dialog.
        homeDialog = homeSettings {
            homeDialog = null
            updateStandbyActivity()
        }.also { it.show() }
        updateStandbyActivity()
    }

    private fun museOrb(radius: Float) = GradientDrawable().apply {
        shape = GradientDrawable.OVAL
        gradientType = GradientDrawable.RADIAL_GRADIENT
        gradientRadius = radius
        setGradientCenter(.65f, .28f)
        colors = intArrayOf(0xFFD3FFF7.toInt(), 0xFF47C9D6.toInt(), 0xFF6158C7.toInt(), 0xFFFFABAF.toInt())
    }

    private fun buildSuspendedLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        suspendedImage = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        addView(suspendedImage, MATCH_PARENT, MATCH_PARENT)
        addView(View(context).apply { setBackgroundColor(0xB509152D.toInt()) }, MATCH_PARENT, MATCH_PARENT)
        place(label("ダッシュボードに戻る", 20, true).apply {
            setTextColor(mint)
            setOnClickListener {
                val state = EchoMuseRuntime.state.value
                dismissedSuspension = state.suspendedVmId
                renderState(state)
            }
        }, 28, 24, 238, 54)
        place(roundButton(R.drawable.ic_gear, "設定", ::openSettings), 866, 24, 54, 54)
        place(label("Muse は休止中です", 46, true), 0, 91, 960, 66)
        place(label("スマートフォンか PC で公式サイトを開いてください", 30), 0, 170, 960, 54)
        place(label("muse.ai", 88, true).apply { setTextColor(mint) }, 0, 230, 960, 114)
        place(label("同じアカウントでログインしてください。復帰後、自動で再接続します", 24), 0, 383, 960, 48)
    }

    private fun buildStandbyLayout() = FrameLayout(this).apply {
        dashboardImage = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        place(dashboardImage, -67, -34, WallpaperStore.WIDTH, WallpaperStore.HEIGHT)
        val shade = View(context).apply {
            background = GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(0x000A1536, 0x9E0A1536.toInt(), 0xBB0B1639.toInt()))
        }
        place(shade, 240, 0, 720, 480)
        homePanel = HomePanel(context, ::showHomeSettings, ::openSettings)
        place(homePanel, 0, 0, 960, 480)
        motion = StandbyMotion(homePanel, dashboardImage, shade) { EchoMuseRuntime.state.value.nightDimEnabled }
        val controls = homePanel.clockControls
        val clockPage = homePanel.clockPage
        val avatar = homePanel.avatarColumn
        clockTextView = label("", 134).apply {
            typeface = Typeface.create("sans-serif-light", Typeface.NORMAL)
            letterSpacing = -0.04f
            setOnClickListener { openSettings() }
        }
        clockPage.place(clockTextView, 40, 33, 400, 152)
        dateTextView = label("", 25)
        clockPage.place(dateTextView, 47, 184, 386, 42)
        pinnedNoticeView = label("", 17).apply {
            setShadowLayer(4f, 0f, 1f, Color.BLACK)
            maxLines = 3
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        avatar.place(pinnedNoticeView, 14, 264, 434, 72)
        talk = ImageView(context).apply {
            setPadding(20, 20, 20, 20)
            setOnClickListener {
                when (EchoMuseRuntime.state.value.errorSeverity) {
                    ErrorSeverity.AUTH_REQUIRED -> EchoMuseRuntime.openSetupStep(2)
                    ErrorSeverity.NETWORK_WARNING -> EchoMuseRuntime.reconnectNow()
                    else -> EchoMuseRuntime.startVoiceCall()
                }
            }
            setOnLongClickListener {
                if (EchoMuseRuntime.state.value.errorSeverity != ErrorSeverity.NETWORK_WARNING) false
                else {
                    startActivity(Intent(Settings.ACTION_WIFI_SETTINGS))
                    true
                }
            }
        }
        nightButton = buildNightButton()
        controls.place(nightButton, 63, 17, 54, 54)
        controls.place(talk, 196, 0, 88, 88)
        controls.place(roundButton(R.drawable.ic_gear, "設定", ::openSettings), 363, 17, 54, 54)
        standbyPortrait = object : FrameLayout(context) {
            private val circle = Path().apply { addCircle(142f, 142f, 142f, Path.Direction.CW) }

            override fun dispatchTouchEvent(event: MotionEvent): Boolean {
                if (event.actionMasked == MotionEvent.ACTION_DOWN &&
                    kotlin.math.hypot(event.x - 142f, event.y - 142f) > 142f) return false
                return super.dispatchTouchEvent(event)
            }

            override fun dispatchDraw(canvas: Canvas) {
                canvas.save()
                canvas.clipPath(circle)
                super.dispatchDraw(canvas)
                canvas.restore()
            }
        }.apply {
            background = museOrb(268f)
            outlineProvider = roundedOutline(142f)
            clipToOutline = true
            pivotX = 142f
            pivotY = 0f
            setOnClickListener {
                val state = EchoMuseRuntime.state.value
                if (state.suspendedVmId != null) {
                    dismissedSuspension = null
                    renderState(state)
                } else if (talk.isEnabled) talk.performClick()
            }
            setOnLongClickListener { talk.performLongClick() }
        }
        standbyAvatar = ImageView(context).apply { scaleType = ImageView.ScaleType.FIT_CENTER }
        standbyAvatarVideo = avatarVideo()
        standbyTitle = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(28, 64, 28, 64)
            setAutoSizeTextTypeUniformWithConfiguration(14, 20, 1, TypedValue.COMPLEX_UNIT_PX)
            breakStrategy = android.graphics.text.LineBreaker.BREAK_STRATEGY_BALANCED
        }
        standbyPortrait.addView(standbyAvatar, MATCH_PARENT, MATCH_PARENT)
        standbyPortrait.addView(standbyAvatarVideo, MATCH_PARENT, MATCH_PARENT)
        standbyPortrait.addView(standbyTitle, MATCH_PARENT, MATCH_PARENT)
        avatar.place(standbyPortrait, 89, 30, 284, 284)
    }

    private fun startDashboard() {
        if (!resumed || dashboardJob != null) return
        dashboardJob = uiScope.launch {
            launch {
                HomeAssistant.client.state.collect {
                    homePanel.render(it)
                    if (settingsOverlay.visibility == View.VISIBLE) renderDlnaHost(EchoMuseRuntime.state.value)
                }
            }
            while (isActive) {
                updateClockText()
                delay(60_000L - System.currentTimeMillis() % 60_000L)
            }
        }
    }

    private fun stopDashboard() {
        motion.setActive(false)
        homePanel.settlePage()
        wallpaperSettings.setVisible(false)
        dashboardJob?.cancel()
        dashboardJob = null
    }

    private fun buildCallLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        callImage = ImageView(context).apply {
            setImageResource(R.drawable.lake)
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        addView(callImage, MATCH_PARENT, MATCH_PARENT)
        callScrim = View(context)
        addView(callScrim, MATCH_PARENT, MATCH_PARENT)
        callName = label("", 24, true).apply {
            gravity = Gravity.CENTER_VERTICAL
            icon(R.drawable.ic_wave, 34, mint)
            visibility = View.GONE
        }
        place(callName, 36, 28, 276, 54)
        callMode = label("", 18).apply {
            setTextColor(0xFFB4C1DF.toInt())
            gravity = Gravity.END or Gravity.CENTER_VERTICAL
            visibility = View.GONE
        }
        place(callMode, 324, 28, 152, 54)
        callBodyFrame = FrameLayout(context).apply {
            outlineProvider = roundedOutline(210f)
            clipToOutline = true
        }
        place(callBodyFrame, 510, 30, 420, 420)
        callLiveVideoView = TextureView(context).apply {
            visibility = View.GONE
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                    callLiveSurface?.release()
                    val surf = Surface(st)
                    callLiveSurface = surf
                    EchoMuseRuntime.attachVideoSurface(surf)
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                    if (lastLiveVideoW > 0 && lastLiveVideoH > 0) {
                        applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
                    }
                }

                override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                    EchoMuseRuntime.attachVideoSurface(null)
                    callLiveSurface?.release()
                    callLiveSurface = null
                    return true
                }

                override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
            }
        }
        val videoBackdrop = View(context).apply { setBackgroundColor(Color.WHITE) }
        callBodyFrame.addView(videoBackdrop, MATCH_PARENT, MATCH_PARENT)
        callBodyFrame.place(callLiveVideoView, 35, 35, 350, 350)
        callAvatarImage = ImageView(context).apply {
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(Color.WHITE)
        }
        callBodyFrame.place(callAvatarImage, 19, 38, 382, 382)
        callAvatarVideo = avatarVideo()
        callBodyFrame.place(callAvatarVideo, 19, 38, 382, 382)
        stageVisualizer = StageVisualizerView(context).apply { background = museOrb(396f) }
        callBodyFrame.addView(stageVisualizer, MATCH_PARENT, MATCH_PARENT)
        callHeaderText = label("", 23, true).apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setTextColor(mint)
        }
        place(callHeaderText, 36, 28, 440, 58)
        captionScrollView = ScrollView(context).apply {
            setPadding(0, 6, 0, 6)
            isVerticalScrollBarEnabled = true
            setOnTouchListener { _, ev ->
                if (ev.action == MotionEvent.ACTION_MOVE || ev.action == MotionEvent.ACTION_DOWN) {
                    userScrolledUp = true
                    jumpLatestBtn.visibility = View.VISIBLE
                    scheduleAutoScrollResume()
                }
                false
            }
            captionTextView = TextView(context).apply {
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 24f)
                setLineSpacing(dp(6).toFloat(), 1.15f)
                setTextColor(0xFFFFFFFF.toInt())
                setShadowLayer(4f, 0f, 1f, 0xCC000000.toInt())
            }
            addView(captionTextView, FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        place(captionScrollView, 36, 88, 440, 278)
        jumpLatestBtn = TextView(context).apply {
            text = "↓ 最新へ"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(0xFF0B0E14.toInt())
            gravity = Gravity.CENTER
            setPadding(dp(14), dp(8), dp(14), dp(8))
            background = roundedBg(0xFF38BDF8.toInt(), dp(20).toFloat())
            visibility = View.GONE
            setOnClickListener {
                userScrolledUp = false
                visibility = View.GONE
                captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
            }
        }
        place(jumpLatestBtn, 316, 308, 160, 54)
        bargeInBtn = label("割り込む", 22, true).apply {
            setTextColor(ink)
            background = roundedBg(mint, 32f)
            setOnClickListener {
                if (EchoMuseRuntime.state.value.callPhase == CallPhase.SPEAKING) EchoMuseRuntime.bargeInCall()
            }
        }
        place(bargeInBtn, 36, 382, 190, 64)
        hangupBtn = label("終了", 23, true).apply {
            background = roundedBg(0xFFFA686D.toInt(), 32f)
            setTextColor(0xFF240D14.toInt())
            icon(R.drawable.ic_phone, 26, 0xFF240D14.toInt())
            setPadding(33, 0, 33, 0)
            setOnClickListener { EchoMuseRuntime.hangupCall() }
        }
        place(hangupBtn, 322, 382, 154, 64)
        applyCallSide(avatarLeft = false)
    }

    private fun applyCallSide(avatarLeft: Boolean) {
        if (callAvatarOnLeft == avatarLeft) return
        callAvatarOnLeft = avatarLeft
        callScrim.background = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            if (avatarLeft) intArrayOf(0x580A1224, 0xB80A1224.toInt(), 0xD80A1224.toInt())
            else intArrayOf(0xD80A1224.toInt(), 0xB80A1224.toInt(), 0x580A1224),
        )
        fun placeAtX(view: View, x: Int) {
            val lp = view.layoutParams as FrameLayout.LayoutParams
            if (lp.leftMargin != x) {
                lp.leftMargin = x
                view.requestLayout()
            }
        }
        val textX = if (avatarLeft) 484 else 36
        placeAtX(callBodyFrame, if (avatarLeft) 30 else 510)
        placeAtX(callHeaderText, textX)
        placeAtX(captionScrollView, textX)
        placeAtX(jumpLatestBtn, textX + 280)
        placeAtX(bargeInBtn, textX)
        placeAtX(hangupBtn, textX + 286)
    }

    private fun buildSetupLayout() = FrameLayout(this).apply {
        visibility = View.GONE
        setupStepHeader = label("", 30, true).apply { gravity = Gravity.CENTER_VERTICAL }
        place(setupStepHeader, 40, 28, 750, 54)
        setupCloseBtn = roundButton(R.drawable.ic_close, "待機へ戻る") { EchoMuseRuntime.openSetupStep(null) }
        place(setupCloseBtn, 866, 28, 54, 54)
        setupTitle = label("", 26, true)
        place(setupTitle, 40, 94, 880, 44)
        setupStatus = label("", 20).apply { setTextColor(mint) }
        place(setupStatus, 40, 140, 880, 74)
        setupHelpTitle = label("", 20, true)
        place(setupHelpTitle, 40, 218, 880, 36)
        setupHelp = label("", 19).apply {
            setTextColor(0xFFD4DAEF.toInt())
            setLineSpacing(6f, 1f)
        }
        place(setupHelp, 40, 256, 880, 108)
        val actions = LinearLayout(context).apply { gravity = Gravity.CENTER }
        setupSecondaryBtn = label("", 20, true).apply {
            background = roundedBg(0x12FFFFFF, 30f, 0x2BFFFFFF, 1)
            setPadding(26, 0, 26, 0)
        }
        actions.addView(setupSecondaryBtn, LinearLayout.LayoutParams(WRAP_CONTENT, 60).apply { marginEnd = 16 })
        setupPrimaryBtn = label("", 20, true).apply {
            setTextColor(ink)
            setPadding(30, 0, 30, 0)
        }
        actions.addView(setupPrimaryBtn, WRAP_CONTENT, 60)
        place(actions, 40, 380, 880, 60)
    }

    private fun buildSettingsOverlay() = FrameLayout(this).apply {
        setBackgroundColor(settingsBackground)
        visibility = View.GONE
        isClickable = true
        place(settingsTitle("設定"), 40, settingsTop, 200, 54)
        settingsNightButton = buildNightButton()
        place(settingsNightButton, 796, settingsTop, 54, 54)
        place(roundButton(R.drawable.ic_close, "閉じる", ::closeSettings), 866, settingsTop, 54, 54)

        val list = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(40, 0, 40, 12)
            dividerDrawable = GradientDrawable().apply {
                setColor(settingsRule)
                setSize(1, 1)
            }
            showDividers = LinearLayout.SHOW_DIVIDER_MIDDLE
        }
        val scroll = ScrollView(context).apply { addView(list, MATCH_PARENT, WRAP_CONTENT) }
        place(scroll, 0, 82, 960, 398)

        val rowHeight = 62
        fun row(title: String): LinearLayout {
            val line = LinearLayout(context).apply { gravity = Gravity.CENTER_VERTICAL }
            line.addView(label(title, 22).apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL },
                LinearLayout.LayoutParams(0, rowHeight, 1f))
            list.addView(line, MATCH_PARENT, rowHeight)
            return line
        }
        fun linkRow(title: String, action: () -> Unit) {
            val line = row(title).apply { setOnClickListener { action() } }
            (line.getChildAt(0) as TextView).setOnClickListener { action() }
            line.addView(label("›", 28, true).apply {
                setTextColor(settingsSecondary)
                gravity = Gravity.END or Gravity.CENTER_VERTICAL
                setPadding(16, 0, 6, 0)
            }, 48, rowHeight)
        }
        fun LinearLayout.option(name: String, action: () -> Unit): TextView {
            val button = choice(name).apply {
                setPadding(24, 0, 24, 0)
                setOnClickListener { action() }
            }
            addView(button, LinearLayout.LayoutParams(WRAP_CONTENT, 48).apply { marginStart = 14 })
            return button
        }
        linkRow("壁紙") { wallpaperSettings.show() }
        linkRow("Home Assistant") { showHomeSettings() }
        val modes = row("会話モード")
        modeButtons = ConversationMode.entries.associateWith { mode ->
            modes.option(mode.label) { EchoMuseRuntime.setConversationMode(mode) }
        }
        fun toggle(title: String, change: (Boolean) -> Unit): android.widget.Switch {
            val line = row(title)
            return android.widget.Switch(context).apply {
                contentDescription = title
                thumbTintList = android.content.res.ColorStateList(
                    arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()), intArrayOf(mint, Color.LTGRAY))
                switchMinWidth = 70
                setOnClickListener { change(isChecked) }
                line.addView(this, 80, 60)
            }
        }
        wakeSwitch = toggle("「Hey Muse」で呼び出す", EchoMuseRuntime::setWakeWordEnabled)
        val sensitivity = row("Hey Muse の感度")
        sensitivityButtons = mapOf(WakeSensitivity.LOW to "低", WakeSensitivity.DEFAULT to "標準",
            WakeSensitivity.HIGH to "高").mapValues { (level, name) ->
            sensitivity.option(name) { EchoMuseRuntime.setWakeSensitivity(level) }
        }
        layoutSwapSwitch = toggle("時計とアバターの自動入れ替え", EchoMuseRuntime::setLayoutSwap)
        dlnaSwitch = toggle("Echo Show を音楽スピーカーにする（DLNA）", EchoMuseRuntime::setDlnaRenderer)
        dlnaHostButton = row("DLNAの配信元").option("", ::showDlnaHostDialog).apply {
            maxWidth = 500
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val pairing = row("Bluetooth ペアリング")
        pairStatus = label("", 17).apply { setTextColor(settingsSecondary) }
        pairing.addView(pairStatus)
        pairing.option("再ペアリング") {
            confirmDialog(
                title = "再ペアリング",
                message = "Bluetooth のペアリングをやり直しますか？",
                confirmLabel = "再ペアリング",
            ) {
                closeSettings()
                EchoMuseRuntime.openSetupStep(2)
            }
        }
        val token = row("SDKトークン")
        tokenStatus = label("", 17).apply { setTextColor(settingsSecondary) }
        token.addView(tokenStatus)
        token.option("変更") {
            closeSettings()
            showTokenInputDialog()
        }
    }

    private fun showDlnaHostDialog() {
        if (dlnaHostDialog != null) return
        val input = EditText(this).apply {
            id = android.R.id.edit
            isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            typeface = Typeface.MONOSPACE
            hint = HomeAssistant.client.state.value.dlnaDiscovery?.address ?: "IPv4アドレスまたはホスト名"
            setText(EchoMuseRuntime.state.value.settings.dlnaHttpHost)
            setSelectAllOnFocus(true)
        }
        val container = FrameLayout(this).apply {
            setPadding(dp(20), dp(8), dp(20), dp(4))
            addView(input, MATCH_PARENT, WRAP_CONTENT)
        }
        val dialog = AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("DLNAの配信元")
            .setView(container)
            .setNeutralButton("自動") { _, _ ->
                EchoMuseRuntime.setDlnaHttpHost(null)
                renderSettings(EchoMuseRuntime.state.value)
            }
            .setNegativeButton("キャンセル", null)
            .setPositiveButton("保存", null)
            .create()
        dlnaHostDialog = dialog
        dialog.setOnDismissListener { dlnaHostDialog = null }
        dialog.show()
        dialog.window?.applyImmersiveFullscreen()
        val save = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        save.setOnClickListener {
            if (EchoMuseRuntime.setDlnaHttpHost(input.text.toString())) {
                renderSettings(EchoMuseRuntime.state.value)
                dialog.dismiss()
            } else {
                input.error = "IPv4アドレスまたはホスト名を入力してください"
            }
        }
        input.setOnEditorActionListener { _, action, _ ->
            action == EditorInfo.IME_ACTION_DONE && save.performClick()
        }
    }

    private fun showTokenInputDialog() {
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(18), dp(10), dp(18), dp(6))
        }
        val counterText = TextView(this).apply {
            text = "0 / 48 文字（先頭 mgst_）"
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTextColor(0xFF94A3B8.toInt())
        }
        val input = EditText(this).apply {
            hint = "mgst_..."
            setText("mgst_")
            setSelection(text.length)
            typeface = Typeface.MONOSPACE
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 16f)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_EXTRACT_UI or EditorInfo.IME_ACTION_DONE
            setSingleLine(true)
            addTextChangedListener(object : TextWatcher {
                override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
                override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
                override fun afterTextChanged(s: Editable?) {
                    val str = s?.toString()?.trim() ?: ""
                    val ok = GadgetStateStore.isValidSdkToken(str)
                    counterText.text = if (ok) "${str.length} / 48 文字 ✓ 有効な形式" else "${str.length} / 48 文字"
                    counterText.setTextColor(if (ok) 0xFF34D399.toInt() else 0xFF94A3B8.toInt())
                }
            })
        }
        container.addView(counterText)
        container.addView(input)

        AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Muse Gadget SDKトークンを入力")
            .setView(container)
            .setPositiveButton("保存") { _, _ ->
                val res = EchoMuseRuntime.setSdkToken(input.text.toString())
                if (res.isFailure) {
                    AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                        .setTitle("トークン形式エラー")
                        .setMessage(res.exceptionOrNull()?.message ?: "無効なトークンです")
                        .setPositiveButton("再入力") { _, _ -> showTokenInputDialog() }
                        .setNegativeButton("キャンセル", null)
                        .show()
                }
            }
            .setNegativeButton("キャンセル", null)
            .show()
    }

    private fun updateClockText() {
        if (!::clockTextView.isInitialized) return
        val now = LocalDateTime.now()
        val timeText = TIME_FMT.format(now)
        val dateText = DATE_FMT.format(now)
        if (clockTextView.text.toString() != timeText) {
            clockTextView.text = timeText
            clockTextView.contentDescription = "$timeText、設定を開く"
        }
        val compactDate = DateTimeFormatter.ofPattern("M/d (E)", Locale.JAPANESE).format(now)
        homePanel.updateClock("$compactDate $timeText")
        if (dateTextView.text.toString() != dateText) {
            dateTextView.text = dateText
        }
    }

    private fun scheduleAutoScrollResume() {
        lastAutoScrollResetJob?.cancel()
        lastAutoScrollResetJob = uiScope.launch {
            delay(4000L)
            userScrolledUp = false
            jumpLatestBtn.visibility = View.GONE
            captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
    }

    private var lastAppliedDimBrightness: Boolean? = null
    private var lastRenderedStage: ScreenStage? = null

    private fun renderState(st: EchoMuseUiState) {
        motion.setSwapEnabled(st.settings.layoutSwap)
        val stage = st.effectiveStage
        if (stage != lastRenderedStage) {
            lastRenderedStage = stage
            window.applyImmersiveFullscreen()
            if (stage == ScreenStage.CALL) {
                applyCallSide(motion.isSwapped)
                homeDialog?.dismiss()
                dlnaHostDialog?.dismiss()
                wallpaperSettings.dismiss()
                // Always dismiss settings overlay when a call starts so the Hang-up button is never covered.
                settingsOverlay.visibility = View.GONE
                userScrolledUp = false
                jumpLatestBtn.visibility = View.GONE
                lastLiveVideoW = 0
                lastLiveVideoH = 0
            }
        }
        val applyLowBrightness = st.nightDimEnabled && stage != ScreenStage.CALL
        dimScrimView.visibility = if (applyLowBrightness) View.VISIBLE else View.GONE
        if (lastAppliedDimBrightness != applyLowBrightness) {
            lastAppliedDimBrightness = applyLowBrightness
            val lp = window.attributes
            lp.screenBrightness = if (applyLowBrightness) 0.02f else WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
            window.attributes = lp
        }

        // Perimeter frame signal
        val sig = when {
            st.callPhase == CallPhase.CONNECTING || st.callPhase == CallPhase.WAKING_VM ->
                PerimeterFrameView.SignalMode.CONNECTING
            st.callPhase == CallPhase.LISTENING -> PerimeterFrameView.SignalMode.LISTENING
            st.callPhase == CallPhase.THINKING -> PerimeterFrameView.SignalMode.THINKING
            st.callPhase == CallPhase.SPEAKING -> PerimeterFrameView.SignalMode.SPEAKING
            st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> PerimeterFrameView.SignalMode.ERROR
            st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> PerimeterFrameView.SignalMode.WARNING
            else -> PerimeterFrameView.SignalMode.OFF
        }
        perimeterView.setSignal(sig, applyLowBrightness)
        perimeterView.setCountdown(if (sig == PerimeterFrameView.SignalMode.LISTENING) st.hangupSeconds else 0)

        if (st.suspendedVmId != dismissedSuspension) dismissedSuspension = null
        val suspended = stage == ScreenStage.STANDBY && st.suspendedVmId != null && dismissedSuspension == null
        suspendedPanel.visibility = if (suspended) View.VISIBLE else View.GONE
        standbyContainer.visibility = if (stage == ScreenStage.STANDBY && !suspended) View.VISIBLE else View.GONE
        callContainer.visibility = if (stage == ScreenStage.CALL) View.VISIBLE else View.GONE
        setupContainer.visibility = if (stage == ScreenStage.SETUP) View.VISIBLE else View.GONE

        updateAvatar(st.avatarAssets.takeIf { stage != ScreenStage.SETUP && it.ownerKey == st.pairedOwnerKey })
        if (stage != ScreenStage.STANDBY || suspended) {
            stopDashboard()
            if (suspended) updateStandbyActivity()
            standbyClipAssets = null
            standbyAvatarVideo.visibility = View.GONE
        }
        // Local clips and the live H.264 stream share the hardware decoder.
        if (suspended || stage == ScreenStage.SETUP || (stage == ScreenStage.CALL && st.activeVideoCall)) releaseClip()
        when (stage) {
            ScreenStage.STANDBY -> if (!suspended) {
                if (clipTarget === callAvatarVideo) releaseClip()
                startDashboard()
                renderStandby(st)
                updateStandbyActivity()
            }
            ScreenStage.CALL -> renderCall(st)
            ScreenStage.SETUP -> renderSetup(st)
        }
        if (settingsOverlay.visibility == View.VISIBLE) renderSettings(st)
    }

    private fun renderStandby(st: EchoMuseUiState) {
        nightButton.updateNightButton(st.nightDimEnabled)
        val muted = st.hardwareMicMuted
        val blocked = st.suspendedVmId != null || (muted && st.errorSeverity == ErrorSeverity.NONE)
        talk.isEnabled = !blocked
        val action = when {
            st.suspendedVmId != null -> "Muse は休止中です"
            blocked -> "マイクがオフです。本体上部のボタンでオンにできます"
            st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> "再ペアリングを開始"
            st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> "再接続"
            else -> "Muse と話す"
        }
        if (talk.contentDescription != action) {
            talk.contentDescription = action
            talk.setImageResource(when {
                blocked -> R.drawable.ic_muted
                st.errorSeverity == ErrorSeverity.AUTH_REQUIRED -> R.drawable.ic_gear
                st.errorSeverity == ErrorSeverity.NETWORK_WARNING -> android.R.drawable.ic_popup_sync
                else -> R.drawable.ic_mic
            })
            talk.setColorFilter(if (blocked) 0xFFFF949A.toInt() else ink)
            talk.background = roundedBg(if (blocked) 0x24FF949A else mint, 44f)
        }
        val warning = st.errorSeverity == ErrorSeverity.NETWORK_WARNING
        val error = st.errorSeverity != ErrorSeverity.NONE
        standbyPortrait.isEnabled = !blocked || st.suspendedVmId != null
        standbyPortrait.isLongClickable = warning
        standbyPortrait.contentDescription = when {
            st.suspendedVmId != null -> "Muse の復帰方法を表示"
            warning -> "再接続。長押しで Wi-Fi 設定を開きます"
            else -> action
        }
        standbyClipAssets = st.avatarAssets.takeIf {
            !error && st.suspendedVmId == null && it.ownerKey == st.pairedOwnerKey && it.idleClip != null
        }
        standbyAvatar.visibility = if (error) View.GONE else View.VISIBLE
        val title = when {
            warning -> st.errorMessage.ifBlank { "接続できません" } + "\nタップで再接続\n長押しで Wi-Fi 設定"
            error -> st.errorMessage.ifBlank { action } + "\nタップで再ペアリング"
            else -> st.museName
        }
        if (standbyTitle.text != title) standbyTitle.text = title
        standbyTitle.visibility = if (error || (standbyAvatar.drawable == null && standbyClipAssets == null))
            View.VISIBLE else View.GONE
        val notice = when {
            st.suspendedVmId != null -> "Muse は休止中です。アバターをタップすると復帰方法を確認できます。"
            st.pinnedNotice.isNotBlank() -> st.pinnedNotice
            muted && !error -> "本体上部のボタンでマイクをオンにできます"
            !error && st.errorMessage.isNotBlank() -> st.errorMessage
            !st.linkConnected -> st.linkStatusText
            else -> ""
        }
        if (pinnedNoticeView.text != notice) {
            pinnedNoticeView.text = notice
            val scale = if (notice.isEmpty()) 1f else 0.8f
            standbyPortrait.scaleX = scale
            standbyPortrait.scaleY = scale
        }
    }

    private fun renderCall(st: EchoMuseUiState) {
        callName.text = st.museName
        callMode.text = when {
            !st.activeVideoCall -> st.activeMode.label
            st.liveVideoActive -> "映像通話  •  LIVE"
            else -> "映像通話"
        }
        val countdown = st.callPhase == CallPhase.LISTENING && st.hangupSeconds > 0
        callHeaderText.setTextColor(if (countdown) 0xFFFFD38A.toInt() else mint)
        callHeaderText.text = when (st.callPhase) {
            CallPhase.CONNECTING -> "接続中"
            CallPhase.WAKING_VM -> "起動しています（通常5〜15秒）"
            CallPhase.LISTENING -> if (countdown) "あと${st.hangupSeconds}秒で終了　話すと続きます" else "聞いています"
            CallPhase.THINKING -> "考えています"
            CallPhase.SPEAKING -> "${st.museName} が話しています"
            CallPhase.IDLE -> ""
        }
        // Keep the surface attached while waiting for the first live frame.
        val live = st.activeVideoCall && st.liveVideoActive
        callLiveVideoView.visibility = when {
            live -> View.VISIBLE
            st.activeVideoCall -> View.INVISIBLE
            else -> View.GONE
        }
        if (live && st.liveVideoWidth > 0 && st.liveVideoHeight > 0 &&
            (st.liveVideoWidth != lastLiveVideoW || st.liveVideoHeight != lastLiveVideoH)) {
            lastLiveVideoW = st.liveVideoWidth
            lastLiveVideoH = st.liveVideoHeight
            applyAspectFitMatrix(callLiveVideoView, lastLiveVideoW, lastLiveVideoH)
        }
        val assets = st.avatarAssets
        val clip = if (st.activeVideoCall || assets.ownerKey != st.pairedOwnerKey) null else when (st.callPhase) {
            CallPhase.CONNECTING, CallPhase.WAKING_VM -> assets.wakingClip
            CallPhase.THINKING -> assets.workingClip
            else -> assets.idleClip
        }
        showClip(callAvatarVideo, clip, assets)
        val still = !live && callAvatarImage.drawable != null
        callAvatarImage.visibility = if (still) View.VISIBLE else View.GONE
        val visualize = !live && !still && clip == null
        stageVisualizer.visibility = if (visualize) View.VISIBLE else View.GONE
        if (visualize) stageVisualizer.updateState(st.callPhase, st.micRms)
        val transcript = st.transcriptText.ifBlank {
            if (st.callPhase == CallPhase.LISTENING) "どうぞ、お話しください。" else ""
        }
        if (transcript != lastRenderedTranscript) {
            lastRenderedTranscript = transcript
            captionTextView.text = transcript
            if (!userScrolledUp) captionScrollView.post { captionScrollView.fullScroll(View.FOCUS_DOWN) }
        }
        bargeInBtn.visibility = if (st.callPhase == CallPhase.SPEAKING) View.VISIBLE else View.GONE
    }

    private fun renderSetup(st: EchoMuseUiState) {
        val step = st.effectiveSetupStep
        setupCloseBtn.visibility = if (st.hasSdkToken && st.isPaired) View.VISIBLE else View.GONE

        setupPrimaryBtn.background = roundedBg(if (step == 2 && st.pairingWindowOpen) 0xFFF59E0B.toInt() else mint, 30f)
        when (step) {
            1 -> {
                setupStepHeader.text = "SDKトークン"
                setupTitle.text = "トークンの登録"
                setupStatus.text = if (st.hasSdkToken) {
                    "登録済み: ${st.sdkTokenMasked}\n(${st.sdkTokenFingerprint})"
                } else {
                    "gadgets.muse.ai の Settings > SDK tokens で発行した 48文字のトークン（mgst_...）を登録してください。"
                }
                if (st.hasSdkToken) {
                    setupPrimaryBtn.text = "次へ：ペアリング ▶"
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(2) }
                    setupSecondaryBtn.visibility = View.VISIBLE
                    setupSecondaryBtn.text = "変更"
                    setupSecondaryBtn.setOnClickListener { showTokenInputDialog() }
                } else {
                    setupPrimaryBtn.text = "画面でトークンを入力"
                    setupPrimaryBtn.setOnClickListener { showTokenInputDialog() }
                    setupSecondaryBtn.visibility = View.GONE
                }

                setupHelpTitle.text = "PCから登録する場合"
                setupHelp.text = "USBで接続し、リポジトリ直下で次のコマンドを実行します。\npwsh scripts/set-sdk-token.ps1 mgst_..."
            }
            2 -> {
                setupStepHeader.text = "Bluetooth ペアリング"
                setupTitle.text = "${st.bleName}"
                if (st.pairingWindowOpen) {
                    val mm = st.pairingRemainingSec / 60
                    val ss = st.pairingRemainingSec % 60
                    setupStatus.text = "📡 受付中（残り %02d:%02d）\n%s".format(mm, ss, st.pairingStatusText)
                    setupPrimaryBtn.text = "受付を停止"

                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.stopBlePairing() }
                } else {
                    setupStatus.text = st.pairingStatusText.ifEmpty { "受付を開始すると、10分間接続できます。" }
                    setupPrimaryBtn.text = "受付を開始（10分間）"
                    setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.startBlePairing() }
                }
                setupSecondaryBtn.visibility = View.VISIBLE
                setupSecondaryBtn.text = "◀ トークン"
                setupSecondaryBtn.setOnClickListener {
                    EchoMuseRuntime.stopBlePairing()
                    EchoMuseRuntime.openSetupStep(1)
                }

                setupHelpTitle.text = "スマホの Muse アプリで接続"
                setupHelp.text = "Settings → Devices → Developer mode で「Allow community devices」を有効にします。\n" +
                    "「Add Device」から上のデバイスを選び、表示されたWi-Fiに接続してください。"
            }
            else -> {
                setupStepHeader.text = "接続完了"
                setupTitle.text = "✓ ${st.museName} とペアリング完了"
                setupStatus.text = "ノードID: ${st.nodeId}\n状態: ${st.linkStatusText}"
                setupPrimaryBtn.text = "スマートディスプレイを開始 ▶"

                setupPrimaryBtn.setOnClickListener { EchoMuseRuntime.openSetupStep(null) }
                setupSecondaryBtn.visibility = View.GONE

                setupHelpTitle.text = "使い方"
                setupHelp.text = "・「Hey Muse」と話しかけるか、待機画面のマイクを押すとリアルタイム音声対話が始まります。\n" +
                    "・「さようなら」と言うか右下の「終了」を押すとダッシュボードに戻ります。"
            }
        }
    }

    private fun renderDlnaHost(st: EchoMuseUiState) {
        val discovery = HomeAssistant.client.state.value.dlnaDiscovery
        val label = st.settings.dlnaHttpHost ?: when {
            !st.settings.dlnaRenderer || discovery == null -> "自動"
            discovery.address != null -> "自動  ${discovery.address}"
            discovery.permissionDenied -> "自動  権限不足"
            else -> "自動  取得失敗"
        }
        if (dlnaHostButton.text != label) dlnaHostButton.text = label
    }

    private fun renderSettings(st: EchoMuseUiState) {
        settingsNightButton.updateNightButton(st.nightDimEnabled)
        wakeSwitch.isChecked = st.wakeWordEnabled
        layoutSwapSwitch.isChecked = st.settings.layoutSwap
        dlnaSwitch.isChecked = st.settings.dlnaRenderer
        renderDlnaHost(st)
        sensitivityButtons.forEach { (level, button) -> button.selectOption(level == st.wakeSensitivity) }
        modeButtons.forEach { (mode, button) -> button.selectOption(mode == st.settings.mode) }
        tokenStatus.text = if (st.hasSdkToken) "登録済み" else "未登録"
        pairStatus.text = st.bleName + " ・ " + if (st.isPaired) st.linkStatusText else "未接続"
    }

    // Share a bounded still between standby and calls. Detect in-place sync updates.
    private fun updateAvatar(assets: AvatarAssets?) {
        if (assets == loadedAssets && lastRenderedStage == ScreenStage.CALL) return
        val source = assets?.stillFile ?: assets?.idleClip
        val modified = source?.lastModified() ?: 0L
        val length = source?.length() ?: 0L
        if (assets == loadedAssets && modified == loadedStillModified && length == loadedStillLength) return
        loadedAssets = assets
        loadedStillModified = modified
        loadedStillLength = length
        avatarJob?.cancel()
        callAvatarImage.setImageDrawable(null)
        standbyAvatar.setImageDrawable(null)
        standbyPortrait.background = museOrb(268f)
        if (assets == null || source == null) return
        avatarJob = uiScope.launch {
            val bitmap = withContext(Dispatchers.IO) { loadPortrait(assets) }
            if (loadedAssets != assets) return@launch
            // Finish extracting a fallback frame before starting the standby decoder.
            avatarJob = null
            if (lastRenderedStage == ScreenStage.STANDBY) updateStandbyActivity()
            if (bitmap == null) return@launch
            standbyPortrait.background = roundedBg(Color.WHITE, 142f)
            if (standbyAvatar.visibility == View.VISIBLE) standbyTitle.visibility = View.GONE
            standbyAvatar.setImageBitmap(bitmap)
            callAvatarImage.setImageBitmap(bitmap)
            if (lastRenderedStage == ScreenStage.CALL && callLiveVideoView.visibility != View.VISIBLE) {
                callAvatarImage.visibility = View.VISIBLE
                stageVisualizer.visibility = View.GONE
            }
        }
    }

    private fun loadPortrait(assets: AvatarAssets): Bitmap? {
        val size = 382 // The larger of the two avatar views is in the call screen.
        assets.stillFile?.takeIf { it.isFile }?.let { file ->
            try {
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)) { decoder, info, _ ->
                    val scale = size.toFloat() / maxOf(info.size.width, info.size.height)
                    if (scale < 1f) decoder.setTargetSize(
                        (info.size.width * scale).toInt().coerceAtLeast(1),
                        (info.size.height * scale).toInt().coerceAtLeast(1),
                    )
                    decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                }
            } catch (_: Exception) {
                // Keep the idle clip or name visible while a still is being synced.
            }
        }
        val clip = assets.idleClip?.takeIf { it.isFile } ?: return null
        return try {
            MediaMetadataRetriever().use { retriever ->
                retriever.setDataSource(clip.absolutePath)
                retriever.getScaledFrameAtTime(0L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, size, size)
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun avatarVideo() = TextureView(this).apply {
        visibility = View.GONE
        isOpaque = false
        val view = this
        surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, w: Int, h: Int) {
                if (resumed && view.isShown) renderState(EchoMuseRuntime.state.value)
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, w: Int, h: Int) {
                if (view === clipTarget) clipPlayer?.let { applyAspectFitMatrix(view, it.videoWidth, it.videoHeight) }
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                if (view === clipTarget) releaseClip()
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) {}
        }
    }

    private fun showClip(view: TextureView, file: File?, assets: AvatarAssets) {
        view.visibility = if (file == null) View.GONE else View.VISIBLE
        if (view === clipTarget && playingClip == file && playingAssets == assets) return
        releaseClip()
        if (!resumed || file == null) return
        val texture = view.surfaceTexture ?: return
        val player = MediaPlayer()
        clipPlayer = player
        clipTarget = view
        playingClip = file
        playingAssets = assets
        try {
            player.setDataSource(file.absolutePath)
            val surface = Surface(texture)
            try {
                player.setSurface(surface)
            } finally {
                surface.release()
            }
            player.setVolume(0f, 0f)
            player.isLooping = true
            player.setOnVideoSizeChangedListener { mp, w, h ->
                if (mp === clipPlayer) applyAspectFitMatrix(view, w, h)
            }
            player.setOnPreparedListener { if (it === clipPlayer) it.start() }
            player.setOnErrorListener { mp, _, _ ->
                if (mp === clipPlayer) clipFailed(view)
                true
            }
            player.prepareAsync()
        } catch (_: Exception) {
            clipFailed(view)
        }
    }

    private fun clipFailed(view: TextureView) {
        releaseClip()
        view.visibility = View.GONE
        if (view === standbyAvatarVideo && standbyAvatar.drawable == null) standbyTitle.visibility = View.VISIBLE
    }

    private fun releaseClip() {
        val player = clipPlayer
        clipPlayer = null
        clipTarget = null
        playingClip = null
        playingAssets = null
        player?.release()
    }

    private fun applyAspectFitMatrix(view: TextureView, videoW: Int, videoH: Int) {
        val vw = view.width.toFloat()
        val vh = view.height.toFloat()
        if (vw <= 0f || vh <= 0f || videoW <= 0 || videoH <= 0) return
        val videoAspect = videoW.toFloat() / videoH.toFloat()
        val viewAspect = vw / vh
        val scaleX: Float
        val scaleY: Float
        if (videoAspect > viewAspect) {
            scaleX = 1f
            scaleY = viewAspect / videoAspect
        } else {
            scaleX = videoAspect / viewAspect
            scaleY = 1f
        }
        val m = Matrix()
        m.setScale(scaleX, scaleY, vw / 2f, vh / 2f)
        view.setTransform(m)
    }

    private fun roundedOutline(radiusPx: Float): ViewOutlineProvider = object : ViewOutlineProvider() {
        override fun getOutline(view: View, outline: Outline) {
            outline.setRoundRect(0, 0, view.width, view.height, radiusPx)
        }
    }

    private fun dp(v: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v.toFloat(), resources.displayMetrics).toInt()
}

internal fun Window.applyImmersiveFullscreen() {
    insetsController?.let { controller ->
        controller.hide(WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars())
        controller.systemBarsBehavior = WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
    }
}
