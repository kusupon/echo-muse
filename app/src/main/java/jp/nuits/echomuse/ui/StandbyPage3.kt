package jp.nuits.echomuse.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewOutlineProvider
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import jp.nuits.echomuse.home.Entity
import jp.nuits.echomuse.home.HomeAssistant
import jp.nuits.echomuse.home.HomeState
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

private val musicSecondary = 0xFFD0DCF0.toInt()
private val musicMuted = 0xFF95A8C4.toInt()
private val musicGlass = 0x720B1324.toInt()

private fun TextView.musicShadow() {
    setShadowLayer(6f, 0f, 2f, 0xCC000000.toInt())
}

private fun TextView.enableMarquee() {
    setSingleLine()
    ellipsize = TextUtils.TruncateAt.MARQUEE
    marqueeRepeatLimit = -1
    isHorizontalFadingEdgeEnabled = true
}

private fun TextView.updateLabel(value: String) {
    // Volume and other state updates must not restart a scrolling title.
    if (!TextUtils.equals(text, value)) text = value
}

private fun FrameLayout.placeView(view: View, x: Int, y: Int, w: Int, h: Int) {
    addView(view, FrameLayout.LayoutParams(w, h).apply { leftMargin = x; topMargin = y })
}

private enum class TransportIcon { PREV, PLAY, PAUSE, NEXT }

// Crisp vector-drawn transport button with frosted glass styling and press feedback.
private class TransportButton(
    context: Context,
    initialIcon: TransportIcon,
    cornerRadiusPx: Float?,
    private val iconScale: Float = 1f,
    private val onClick: () -> Unit,
) : View(context) {
    private val compact = cornerRadiusPx == null
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
    }
    var icon: TransportIcon = initialIcon
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    init {
        if (cornerRadiusPx != null) background = darkControlBackground(cornerRadiusPx)
        setOnClickListener { onClick() }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (isEnabled) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> animate().scaleX(0.92f).scaleY(0.92f).setDuration(80).start()
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    animate().scaleX(1f).scaleY(1f).setDuration(130).start()
            }
        }
        return super.onTouchEvent(event)
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        paint.color = if (compact && icon == TransportIcon.PAUSE) mint else 0xE6FFFFFF.toInt()
        val s = 12f * iconScale
        when (icon) {
            TransportIcon.PLAY -> {
                val p = Path().apply {
                    moveTo(cx - s * 0.55f, cy - s * 0.85f)
                    lineTo(cx + s * 0.88f, cy)
                    lineTo(cx - s * 0.55f, cy + s * 0.85f)
                    close()
                }
                canvas.drawPath(p, paint)
            }
            TransportIcon.PAUSE -> {
                val bw = s * 0.36f
                val bh = s * 1.55f
                val gap = s * 0.30f
                canvas.drawRoundRect(cx - gap - bw, cy - bh / 2f, cx - gap, cy + bh / 2f, 3f, 3f, paint)
                canvas.drawRoundRect(cx + gap, cy - bh / 2f, cx + gap + bw, cy + bh / 2f, 3f, 3f, paint)
            }
            TransportIcon.PREV -> {
                val barW = s * 0.24f
                val h = s * 1.25f
                canvas.drawRoundRect(cx - s * 0.88f, cy - h / 2f, cx - s * 0.88f + barW, cy + h / 2f, 2f, 2f, paint)
                val p = Path().apply {
                    moveTo(cx + s * 0.82f, cy - h / 2f)
                    lineTo(cx - s * 0.52f, cy)
                    lineTo(cx + s * 0.82f, cy + h / 2f)
                    close()
                }
                canvas.drawPath(p, paint)
            }
            TransportIcon.NEXT -> {
                val barW = s * 0.24f
                val h = s * 1.25f
                canvas.drawRoundRect(cx + s * 0.88f - barW, cy - h / 2f, cx + s * 0.88f, cy + h / 2f, 2f, 2f, paint)
                val p = Path().apply {
                    moveTo(cx - s * 0.82f, cy - h / 2f)
                    lineTo(cx + s * 0.52f, cy)
                    lineTo(cx - s * 0.82f, cy + h / 2f)
                    close()
                }
                canvas.drawPath(p, paint)
            }
        }
    }
}

// Compact mini-player sitting next to the two square light tiles on Standby Page 1 (220 x 88 px).
internal class MiniMusicPlayer(
    context: Context,
    openMusicPage: () -> Unit,
) : FrameLayout(context) {
    private val idleBackground = darkControlBackground(26f)
    private val playingBackground = darkControlBackground(26f, playing = true)
    private val titleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
        setTextColor(Color.WHITE)
        musicShadow()
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        enableMarquee()
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setOnClickListener { openMusicPage() }
    }
    private val prevBtn = TransportButton(context, TransportIcon.PREV, null, 0.78f) {
        HomeAssistant.client.mediaPrevious()
    }.apply {
        contentDescription = "前の曲"
    }
    private val playPauseBtn = TransportButton(context, TransportIcon.PLAY, null, 0.88f) {
        HomeAssistant.client.toggleMediaPlayPause()
    }.apply {
        contentDescription = "再生または一時停止"
    }
    private val nextBtn = TransportButton(context, TransportIcon.NEXT, null, 0.78f) {
        HomeAssistant.client.mediaNext()
    }.apply {
        contentDescription = "次の曲"
    }
    private var lastEntity: Entity? = null
    private var lastLink: Link? = null

    init {
        background = idleBackground
        // WRAP_CONTENT defers Android's first marquee until the measured width is available.
        titleView.minHeight = 26
        placeView(titleView, 16, 10, 188, LayoutParams.WRAP_CONTENT)
        placeView(prevBtn, 12, 38, 62, 44)
        placeView(playPauseBtn, 79, 38, 62, 44)
        placeView(nextBtn, 146, 38, 62, 44)
        setOnClickListener { openMusicPage() }
    }

    fun setMarqueeActive(active: Boolean) {
        titleView.isSelected = active
    }

    fun render(state: HomeState) {
        val id = state.config?.ids?.get(Slot.MEDIA_PLAYER)
        val entity = id?.let(state.entities::get)
        if (lastEntity == entity && lastLink == state.link) return
        lastEntity = entity
        lastLink = state.link

        val online = state.link == Link.ONLINE && entity?.available == true
        val playing = online && entity?.isPlaying == true
        background = if (playing) playingBackground else idleBackground
        titleView.setTextColor(if (playing) Color.WHITE else musicSecondary)
        val track = entity?.mediaTitle?.takeIf { it.isNotBlank() }
        val artist = entity?.mediaArtist?.takeIf { it.isNotBlank() }
        titleView.updateLabel(when {
            !online -> "♪ 未接続"
            track != null && artist != null -> "♪ $track — $artist"
            track != null -> "♪ $track"
            else -> entity?.friendlyName?.takeIf { it.isNotBlank() }?.let { "♪ $it" } ?: "♪"
        })

        playPauseBtn.icon = if (playing) TransportIcon.PAUSE else TransportIcon.PLAY
        playPauseBtn.contentDescription = if (playing) "一時停止" else "再生"

        val interactive = online
        prevBtn.isEnabled = interactive
        playPauseBtn.isEnabled = interactive
        nextBtn.isEnabled = interactive
        val buttonAlpha = if (interactive) 1f else 0.4f
        prevBtn.alpha = buttonAlpha
        playPauseBtn.alpha = buttonAlpha
        nextBtn.alpha = buttonAlpha
    }
}

// Standby Page 3 left panel (480 x 336 px): full Music Assistant player card with artwork & controls.
internal class MusicPage(
    context: Context,
    openHomeSettings: () -> Unit,
    openAppSettings: () -> Unit,
) : FrameLayout(context) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var artworkJob: Job? = null
    private var loadedArtworkUrl: String? = null

    private val frame = addWidgetFrame()
    private val miniClockView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 18f)
        setTextColor(0xCCFFFFFF.toInt())
        includeFontPadding = false
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        musicShadow()
        setOnClickListener { openAppSettings() }
    }
    private val artworkPlaceholder = MusicNotePlaceholder(context)
    private val artworkImage = ImageView(context).apply {
        scaleType = ImageView.ScaleType.CENTER_CROP
        visibility = View.GONE
    }
    private val artworkFrame = FrameLayout(context).apply {
        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, 18f)
            }
        }
        clipToOutline = true
        addView(artworkPlaceholder, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        addView(artworkImage, LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
    }
    private val statusLabel = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 14f)
        setTextColor(musicMuted)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        musicShadow()
    }
    private val trackTitleView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        includeFontPadding = false
        enableMarquee()
        musicShadow()
    }
    private val artistView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 16f)
        setTextColor(musicSecondary)
        includeFontPadding = false
        enableMarquee()
        musicShadow()
    }
    private val albumView = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 13f)
        setTextColor(musicMuted)
        includeFontPadding = false
        enableMarquee()
        musicShadow()
    }
    private val infoColumn = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER_VERTICAL
        addView(statusLabel, LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = 4 })
        addView(trackTitleView, LinearLayout.LayoutParams(-1, -2))
        addView(artistView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4 })
        addView(albumView, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 4 })
    }
    private val prevBtn = TransportButton(context, TransportIcon.PREV, 22f, 1.0f) {
        HomeAssistant.client.mediaPrevious()
    }.apply { contentDescription = "前の曲" }
    private val playPauseBtn = TransportButton(context, TransportIcon.PLAY, 24f, 1.2f) {
        HomeAssistant.client.toggleMediaPlayPause()
    }.apply { contentDescription = "再生または一時停止" }
    private val nextBtn = TransportButton(context, TransportIcon.NEXT, 22f, 1.0f) {
        HomeAssistant.client.mediaNext()
    }.apply { contentDescription = "次の曲" }
    private val controlsRow = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER
        addView(prevBtn, LinearLayout.LayoutParams(68, LayoutParams.MATCH_PARENT))
        addView(playPauseBtn, LinearLayout.LayoutParams(86, LayoutParams.MATCH_PARENT).apply {
            marginStart = 18
            marginEnd = 18
        })
        addView(nextBtn, LinearLayout.LayoutParams(68, LayoutParams.MATCH_PARENT))
    }
    private val emptyTitle = TextView(context).apply {
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 21f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        musicShadow()
    }
    private val setupButton = TextView(context).apply {
        text = "Home Assistant の設定から追加"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 17f)
        setTextColor(ink)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.CENTER
        background = roundedBg(mint, 24f)
        setPadding(24, 0, 24, 0)
        setOnClickListener { openHomeSettings() }
    }
    private val emptyBox = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        gravity = Gravity.CENTER
        addView(emptyTitle, LinearLayout.LayoutParams(-1, -2))
        addView(setupButton, LinearLayout.LayoutParams(-2, 48).apply { topMargin = 16 })
    }

    private var lastEntity: Entity? = null
    private var lastLink: Link? = null
    private var lastConfigured: Boolean? = null

    init {
        val inset = 24
        val bottomInset = 18
        val artworkSize = 164
        val clockHeight = 28
        val controlsHeight = 66
        val contentBottom = frame.layoutParams.height - bottomInset
        frame.placeView(artworkFrame, inset, inset, artworkSize, artworkSize)
        frame.placeView(miniClockView, 204, inset, 216, clockHeight)
        frame.placeView(infoColumn, 204, inset + clockHeight, 216, artworkSize - clockHeight)
        frame.placeView(controlsRow, inset, contentBottom - controlsHeight, 396, controlsHeight)
        frame.placeView(emptyBox, inset, inset + clockHeight, 396, contentBottom - inset - clockHeight)
        render(HomeState())
    }

    fun setMarqueeActive(active: Boolean) {
        trackTitleView.isSelected = active
        artistView.isSelected = active
        albumView.isSelected = active
    }

    fun updateClock(timeText: String) {
        if (miniClockView.text.toString() != timeText) {
            miniClockView.text = timeText
            miniClockView.contentDescription = "$timeText、設定を開く"
        }
    }

    fun render(state: HomeState) {
        val id = state.config?.ids?.get(Slot.MEDIA_PLAYER)
        val configured = id != null
        val entity = id?.let(state.entities::get)
        if (lastConfigured == configured && lastLink == state.link && lastEntity == entity) return
        lastConfigured = configured
        lastLink = state.link
        lastEntity = entity

        if (!configured) {
            setPlayerContentVisible(false)
            emptyBox.visibility = View.VISIBLE
            emptyTitle.text = "音楽プレイヤーが未設定です"
            setupButton.visibility = View.VISIBLE
            clearArtwork()
            return
        }
        if (state.link != Link.ONLINE) {
            setPlayerContentVisible(false)
            emptyBox.visibility = View.VISIBLE
            emptyTitle.text = state.link.label
            setupButton.visibility = View.GONE
            clearArtwork()
            return
        }

        emptyBox.visibility = View.GONE
        setPlayerContentVisible(true)

        val playing = entity?.isPlaying == true
        val hasTrack = playing || entity?.isPaused == true
        statusLabel.visibility = if (hasTrack) View.GONE else View.VISIBLE
        if (!hasTrack) {
            statusLabel.text = if (entity?.available == true) "待機中" else "オフライン"
        }

        val title = entity?.mediaTitle?.takeIf { it.isNotBlank() }
        trackTitleView.updateLabel(title ?: if (hasTrack) "曲名不明" else "再生中の曲はありません")
        trackTitleView.setTextColor(if (title != null) Color.WHITE else musicSecondary)

        val artist = entity?.mediaArtist?.takeIf { it.isNotBlank() }.orEmpty()
        artistView.updateLabel(artist.ifEmpty { entity?.friendlyName.orEmpty() })
        artistView.visibility = if (artistView.text.isEmpty()) View.GONE else View.VISIBLE

        val album = entity?.mediaAlbum?.takeIf { it.isNotBlank() }.orEmpty()
        albumView.updateLabel(album)
        albumView.visibility = if (album.isEmpty()) View.GONE else View.VISIBLE

        playPauseBtn.icon = if (playing) TransportIcon.PAUSE else TransportIcon.PLAY
        playPauseBtn.contentDescription = if (playing) "一時停止" else "再生"

        val interactive = entity?.available == true
        listOf(prevBtn, playPauseBtn, nextBtn).forEach { btn ->
            btn.isEnabled = interactive
            btn.alpha = if (interactive) 1f else 0.4f
        }

        updateArtwork(entity?.entityPicture)
    }

    private fun setPlayerContentVisible(visible: Boolean) {
        val v = if (visible) View.VISIBLE else View.GONE
        artworkFrame.visibility = v
        infoColumn.visibility = v
        controlsRow.visibility = v
    }

    private fun clearArtwork() {
        artworkJob?.cancel()
        artworkJob = null
        loadedArtworkUrl = null
        artworkImage.setImageDrawable(null)
        artworkImage.visibility = View.GONE
    }

    private fun updateArtwork(pictureUrl: String?) {
        val target = pictureUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (target == null) {
            clearArtwork()
            return
        }
        if (target == loadedArtworkUrl) return
        loadedArtworkUrl = target
        artworkJob?.cancel()
        artworkJob = scope.launch {
            val bytes = HomeAssistant.client.fetchArtwork(target)
            if (loadedArtworkUrl != target) return@launch
            val bmp = bytes?.let { data ->
                withContext(Dispatchers.IO) { decodeBoundedBitmap(data, 232) }
            }
            if (loadedArtworkUrl != target) return@launch
            if (bmp != null) {
                artworkImage.setImageBitmap(bmp)
                artworkImage.visibility = View.VISIBLE
            } else {
                artworkImage.setImageDrawable(null)
                artworkImage.visibility = View.GONE
            }
        }
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        artworkJob?.cancel()
        scope.cancel()
    }
}

private fun decodeBoundedBitmap(bytes: ByteArray, maxDim: Int): Bitmap? = runCatching {
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, bounds)
    var sample = 1
    val largest = maxOf(bounds.outWidth, bounds.outHeight)
    while (largest / (sample * 2) >= maxDim) sample *= 2
    val opts = BitmapFactory.Options().apply { inSampleSize = sample }
    BitmapFactory.decodeByteArray(bytes, 0, bytes.size, opts)
}.getOrNull()

private class MusicNotePlaceholder(context: Context) : View(context) {
    private val bg = GradientDrawable(
        GradientDrawable.Orientation.TL_BR,
        intArrayOf(0xCC1E2F54.toInt(), 0xCC121A32.toInt()),
    )
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA95CBFF.toInt()
        style = Paint.Style.FILL
    }
    private val stemPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xAA95CBFF.toInt()
        style = Paint.Style.STROKE
        strokeWidth = 5f
        strokeCap = Paint.Cap.ROUND
    }

    init {
        background = bg
    }

    override fun onDraw(canvas: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        canvas.drawCircle(cx - 12f, cy + 16f, 10f, paint)
        canvas.drawCircle(cx + 16f, cy + 10f, 10f, paint)
        canvas.drawLine(cx - 4f, cy + 14f, cx - 4f, cy - 20f, stemPaint)
        canvas.drawLine(cx + 24f, cy + 8f, cx + 24f, cy - 26f, stemPaint)
        val beam = Path().apply {
            moveTo(cx - 6f, cy - 20f)
            lineTo(cx + 26f, cy - 26f)
            lineTo(cx + 26f, cy - 17f)
            lineTo(cx - 6f, cy - 11f)
            close()
        }
        canvas.drawPath(beam, paint)
    }
}

// Standby Page 3 right-bottom card (436 x 88 px): player name and volume controls.
internal class VolumeCard(
    context: Context,
    openHomeSettings: () -> Unit,
) : FrameLayout(context) {
    private val bg = GradientDrawable().apply {
        cornerRadius = 26f
        setColor(musicGlass)
    }
    private val nameView = TextView(context).apply {
        text = "音楽プレイヤー"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
        setTextColor(musicSecondary)
        includeFontPadding = false
        enableMarquee()
        musicShadow()
    }
    private val percentView = TextView(context).apply {
        text = "—"
        setTextSize(TypedValue.COMPLEX_UNIT_PX, 15f)
        setTextColor(Color.WHITE)
        typeface = Typeface.DEFAULT_BOLD
        gravity = Gravity.END or Gravity.CENTER_VERTICAL
        includeFontPadding = false
        musicShadow()
    }
    private val downBtn = volumeStepButton(context, "−", "音量を下げる") { adjustVolume(-0.05) }
    private val upBtn = volumeStepButton(context, "＋", "音量を上げる") { adjustVolume(0.05) }
    private val bar = VolumeBarView(context) { fraction ->
        currentLevel = fraction
        percentView.text = "${(fraction * 100.0).roundToInt()}%"
        HomeAssistant.client.setMediaVolume(fraction)
    }

    private var currentLevel: Double = 0.5
    private var configured = false
    private var online = false

    init {
        background = bg
        nameView.minHeight = 22
        placeView(nameView, 22, 12, 290, LayoutParams.WRAP_CONTENT)
        placeView(percentView, 320, 12, 94, 22)
        placeView(downBtn, 18, 40, 58, 36)
        placeView(bar, 88, 40, 260, 36)
        placeView(upBtn, 360, 40, 58, 36)
        setOnClickListener { if (!configured) openHomeSettings() }
    }

    fun setMarqueeActive(active: Boolean) {
        nameView.isSelected = active
    }

    private fun adjustVolume(delta: Double) {
        if (!online) return
        val next = (currentLevel + delta).coerceIn(0.0, 1.0)
        currentLevel = next
        bar.setLevel(next)
        percentView.text = "${(next * 100.0).roundToInt()}%"
        HomeAssistant.client.setMediaVolume(next)
    }

    fun render(state: HomeState) {
        val id = state.config?.ids?.get(Slot.MEDIA_PLAYER)
        configured = id != null
        val entity = id?.let(state.entities::get)
        online = configured && state.link == Link.ONLINE && entity?.available == true

        nameView.updateLabel(when {
            !configured -> "音楽プレイヤー未設定"
            !online -> entity?.friendlyName?.ifBlank { "音楽プレイヤー" } ?: state.link.label
            else -> entity?.friendlyName?.ifBlank { "音楽プレイヤー" } ?: "音楽プレイヤー"
        })

        val vol = entity?.volumeLevel
        if (vol != null) {
            currentLevel = vol.coerceIn(0.0, 1.0)
        }
        bar.setLevel(if (online && vol != null) currentLevel else 0.0)
        percentView.text = when {
            !online -> "—"
            entity?.isVolumeMuted == true -> "消音"
            vol != null -> "${(currentLevel * 100.0).roundToInt()}%"
            else -> "—"
        }

        val enabled = online
        downBtn.isEnabled = enabled
        upBtn.isEnabled = enabled
        bar.isEnabled = enabled
        val a = if (enabled) 1f else 0.4f
        downBtn.alpha = a
        upBtn.alpha = a
        bar.alpha = a
    }

    private fun volumeStepButton(context: Context, symbol: String, desc: String, onClick: () -> Unit) =
        TextView(context).apply {
            text = symbol
            contentDescription = desc
            setTextSize(TypedValue.COMPLEX_UNIT_PX, 22f)
            setTextColor(Color.WHITE)
            typeface = Typeface.DEFAULT_BOLD
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                cornerRadius = 18f
                setColor(0x26FFFFFF)
            }
            setOnClickListener { onClick() }
        }
}

private class VolumeBarView(
    context: Context,
    private val onSelect: (Double) -> Unit,
) : View(context) {
    private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x33FFFFFF }
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = mint }
    private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
    private var level = 0.0

    fun setLevel(value: Double) {
        val clamped = value.coerceIn(0.0, 1.0)
        if (level == clamped) return
        level = clamped
        invalidate()
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (!isEnabled || width <= 0) return false
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                updateFromX(event.x, commit = false)
                return true
            }
            MotionEvent.ACTION_MOVE -> {
                updateFromX(event.x, commit = false)
                return true
            }
            MotionEvent.ACTION_UP -> {
                updateFromX(event.x, commit = true)
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
            MotionEvent.ACTION_CANCEL -> {
                parent?.requestDisallowInterceptTouchEvent(false)
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun updateFromX(x: Float, commit: Boolean) {
        val pad = 10f
        val usable = (width - pad * 2f).coerceAtLeast(1f)
        val fraction = ((x - pad) / usable).toDouble().coerceIn(0.0, 1.0)
        setLevel(fraction)
        if (commit) onSelect(fraction)
    }

    override fun onDraw(canvas: Canvas) {
        val pad = 10f
        val cy = height / 2f
        val barH = 8f
        val left = pad
        val right = width - pad
        canvas.drawRoundRect(left, cy - barH / 2f, right, cy + barH / 2f, barH / 2f, barH / 2f, trackPaint)
        val fillRight = left + ((right - left) * level).toFloat()
        if (fillRight > left) {
            canvas.drawRoundRect(left, cy - barH / 2f, fillRight, cy + barH / 2f, barH / 2f, barH / 2f, fillPaint)
        }
        canvas.drawCircle(fillRight.coerceIn(left, right), cy, 9f, thumbPaint)
    }
}
