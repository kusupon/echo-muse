package jp.nuits.echomuse.ui

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Insets
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.os.Looper
import android.provider.Settings
import android.view.TextureView
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowInsetsController
import android.view.WindowManager
import android.widget.ImageView
import android.widget.EditText
import android.widget.ScrollView
import android.widget.Spinner
import android.widget.TextView
import jp.nuits.echomuse.R
import jp.nuits.echomuse.home.Entity
import jp.nuits.echomuse.home.HomeConfig
import jp.nuits.echomuse.home.HomeState
import jp.nuits.echomuse.home.Link
import jp.nuits.echomuse.home.Slot
import jp.nuits.echomuse.service.CallPhase
import jp.nuits.echomuse.service.ConversationMode
import jp.nuits.echomuse.service.EchoMuseRuntime
import jp.nuits.echomuse.service.EchoMuseUiState
import jp.nuits.echomuse.service.ErrorSeverity
import jp.nuits.muse.protocol.AvatarAssets
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.util.DataSource
import org.robolectric.util.ReflectionHelpers
import org.robolectric.util.ReflectionHelpers.ClassParameter
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [30], qualifiers = "ja-rJP-w960dp-h480dp-land-mdpi")
class StandbyLayoutTest {
    private lateinit var activity: MainActivity
    private lateinit var state: MutableStateFlow<EchoMuseUiState>
    private lateinit var initial: EchoMuseUiState
    private val paired = EchoMuseUiState(hasSdkToken = true, isPaired = true, pairedOwnerKey = "owner", linkConnected = true)

    @Before fun setup() {
        // Build just the UI. Do not start the real service, microphone or pairing loops.
        activity = Robolectric.buildActivity(MainActivity::class.java).get()
        state = ReflectionHelpers.getField(EchoMuseRuntime, "_state")
        initial = state.value
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "buildLayout")
    }

    @After fun restoreState() {
        state.value = initial
    }

    private fun render(next: EchoMuseUiState) {
        state.value = next
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "renderState",
            ClassParameter.from(EchoMuseUiState::class.java, next))
    }

    private fun view(name: String): View = ReflectionHelpers.getField(activity, name)

    private fun AlertDialog.action(name: String): View {
        val found = arrayListOf<View>()
        window!!.decorView.findViewsWithText(found, name, View.FIND_VIEWS_WITH_TEXT or View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
        return found.single { it.isClickable }
    }

    @Test fun modeAndNightChangesApplyAfterTheCurrentCall() {
        val voice = paired.copy(callPhase = CallPhase.LISTENING)
        render(voice)
        val updated = voice.settings.copy(mode = ConversationMode.VIDEO, nightMode = true, wakeWord = false)
        render(voice.copy(settings = updated))
        assertEquals("音声通話", (view("callMode") as TextView).text)
        assertEquals(View.GONE, view("callName").visibility)
        assertEquals(View.GONE, view("callMode").visibility)
        val captionParams = view("captionScrollView").layoutParams as android.widget.FrameLayout.LayoutParams
        val avatarParams = (view("callAvatarImage").parent as View).layoutParams as android.widget.FrameLayout.LayoutParams
        assertTrue(captionParams.leftMargin < avatarParams.leftMargin)
        assertEquals(View.GONE, view("dimScrimView").visibility)
        assertEquals(View.GONE, view("callLiveVideoView").visibility)
        render(paired.copy(settings = updated))
        assertEquals(View.VISIBLE, view("dimScrimView").visibility)
        assertTrue(view("talk").isEnabled)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "openSettings")
        assertFalse((view("wakeSwitch") as android.widget.Switch).isChecked)
        render(voice.copy(settings = updated, activeMode = ConversationMode.VIDEO))
        assertEquals("映像通話", (view("callMode") as TextView).text)
    }

    @Test fun layoutSwapSwitchChangesOnlySwappingAndReflectsRemoteChanges() {
        render(paired)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "openSettings")
        val toggle = view("layoutSwapSwitch") as android.widget.Switch
        assertTrue(toggle.isChecked)
        toggle.performClick()
        assertEquals(paired.settings.copy(layoutSwap = false), state.value.settings)
        render(state.value)
        assertFalse(toggle.isChecked)
        render(paired)
        assertTrue(toggle.isChecked)
    }

    @Test fun dlnaHostEditorValidatesSavesAndClosesForCalls() {
        render(paired)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "openSettings")
        val button = view("dlnaHostButton") as TextView
        assertEquals("自動", button.text)
        button.performClick()
        val dialog = ShadowAlertDialog.getLatestAlertDialog()
        val input = dialog.findViewById<EditText>(android.R.id.edit)
        assertEquals("", input.text.toString())
        input.setText("http://192.168.1.5:8097")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        assertNotNull(input.error)
        assertTrue(dialog.isShowing)
        assertEquals(paired.settings, state.value.settings)
        input.setText(" 192.168.1.5 ")
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        assertEquals("192.168.1.5", button.text)
        assertEquals(paired.settings.copy(dlnaHttpHost = "192.168.1.5"), state.value.settings)
        button.performClick()
        val reopened = ShadowAlertDialog.getLatestAlertDialog()
        assertTrue(reopened.isShowing)
        assertEquals("192.168.1.5", reopened.findViewById<EditText>(android.R.id.edit).text.toString())
        reopened.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
        shadowOf(Looper.getMainLooper()).idle()
        assertNull(state.value.settings.dlnaHttpHost)
        assertEquals("自動", button.text)
        button.performClick()
        val draft = ShadowAlertDialog.getLatestAlertDialog()
        draft.findViewById<EditText>(android.R.id.edit).setText("192.168.1.6")
        render(state.value.copy(callPhase = CallPhase.LISTENING))
        assertFalse(draft.isShowing)
        assertNull(state.value.settings.dlnaHttpHost)
    }

    private fun openWallpapers(): AlertDialog {
        render(paired)
        ReflectionHelpers.callInstanceMethod<Unit>(activity, "openSettings")
        val settings = view("settingsOverlay") as ViewGroup
        val matches = arrayListOf<View>()
        settings.findViewsWithText(matches, "壁紙", View.FIND_VIEWS_WITH_TEXT)
        val button = matches.filterIsInstance<TextView>().single { it.text == "壁紙" }
        button.performClick()
        return ShadowAlertDialog.getLatestAlertDialog()
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun intervalAndThumbnailRemovalAreDraftsUntilSaved() {
        val store = WallpaperStore.shared(activity.filesDir)
        val photos = List(2) { store.stage(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888)) }
        store.commit(store.snapshot(), photos, 60)
        val dialog = openWallpapers()
        try {
            val decor = dialog.window!!.decorView
            fun layout() {
                shadowOf(Looper.getMainLooper()).idle()
                decor.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, 960, 480)
            }
            layout()
            val matches = arrayListOf<View>()
            decor.findViewsWithText(matches, "壁紙の切り替え間隔", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val picker = matches.single() as Spinner
            assertEquals(wallpaperIntervals.size, picker.count)
            assertEquals("1時間", picker.selectedItem)
            assertFalse(dialog.action("保存").isEnabled)
            picker.setSelection(wallpaperIntervals.indexOf(15))
            layout()
            assertTrue(dialog.action("保存").isEnabled)
            val second = dialog.action("壁紙の2枚目")
            second.performClick()
            val remove = dialog.action("壁紙の2枚目を外す")
            val thumbLocation = IntArray(2)
            val removeLocation = IntArray(2)
            second.getLocationInWindow(thumbLocation)
            remove.getLocationInWindow(removeLocation)
            assertTrue(removeLocation[0] in thumbLocation[0] until thumbLocation[0] + second.width)
            assertTrue(removeLocation[1] + remove.height / 2 in thumbLocation[1] until thumbLocation[1] + second.height)
            remove.performClick()
            assertEquals(View.GONE, second.visibility)
            assertFalse(picker.isEnabled)
            dialog.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(photos, store.snapshot().files)
            assertEquals(60, store.snapshot().minutes)
        } finally {
            dialog.dismiss()
            store.save(null)
        }
    }

    @Test fun wallpaperPickerUsesTheDocumentProviderAndYieldsToCalls() {
        val dialog = openWallpapers()
        val settings = view("settingsOverlay")
        assertTrue(dialog.isShowing)
        assertFalse(dialog.action("保存").isEnabled)
        assertFalse(dialog.action("標準に戻す").isEnabled)
        dialog.action("写真を選ぶ").performClick()
        val request = shadowOf(activity).nextStartedActivityForResult
        assertEquals(WallpaperSettings.PICK_IMAGE, request.requestCode)
        assertEquals(Intent.ACTION_OPEN_DOCUMENT, request.intent.action)
        assertTrue(request.intent.getBooleanExtra(Intent.EXTRA_ALLOW_MULTIPLE, false))
        assertEquals("image/*", request.intent.type)
        assertTrue(request.intent.hasCategory(Intent.CATEGORY_OPENABLE))
        render(paired.copy(callPhase = CallPhase.LISTENING))
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(dialog.isShowing)
        assertEquals(View.GONE, settings.visibility)
        assertEquals(View.VISIBLE, view("callContainer").visibility)
    }

    @Test fun homeSettingsKeepTheCallingScreenUntilDismissalUnlessACallStarts() {
        render(paired)
        val settings = view("settingsOverlay")
        fun openHome(): AlertDialog {
            ReflectionHelpers.callInstanceMethod<Unit>(activity, "showHomeSettings")
            return ReflectionHelpers.getField(activity, "homeDialog")
        }
        fun idle() = shadowOf(Looper.getMainLooper()).idle()

        ReflectionHelpers.callInstanceMethod<Unit>(activity, "openSettings")
        val dialog = openHome()
        assertEquals(View.VISIBLE, settings.visibility)
        idle()
        assertEquals(View.VISIBLE, settings.visibility)
        assertEquals(0, dialog.window!!.attributes.windowAnimations)
        dialog.action("閉じる").performClick()
        idle()
        assertFalse(dialog.isShowing)
        assertEquals(View.VISIBLE, settings.visibility)

        ReflectionHelpers.callInstanceMethod<Unit>(activity, "closeSettings")
        openHome().cancel()
        idle()
        assertEquals(View.GONE, settings.visibility)

        ReflectionHelpers.callInstanceMethod<Unit>(activity, "openSettings")
        val interrupted = openHome()
        render(paired.copy(callPhase = CallPhase.LISTENING))
        idle()
        assertFalse(interrupted.isShowing)
        assertEquals(View.GONE, settings.visibility)
        assertEquals(View.VISIBLE, view("callContainer").visibility)
    }

    @Test fun homeSettingsFillDisplayAndRestoreAllRowsAfterKeyboardCloses() {
        val dialog = activity.homeSettings {}
        val window = requireNotNull(dialog.window)
        // The initial request must already be pending when the dialog is shown.
        assertEquals(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE,
            window.insetsController?.systemBarsBehavior)
        dialog.show()
        try {
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(window.isFloating)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.attributes.width)
            assertEquals(ViewGroup.LayoutParams.MATCH_PARENT, window.attributes.height)
            assertTrue(window.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
            val decor = window.decorView
            val matches = arrayListOf<View>()
            decor.findViewsWithText(matches, "モニターライトのアイコンを変更", View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION)
            val form = matches.single().parent.parent as ViewGroup
            val scroll = form.parent as ScrollView
            val content = window.requireViewById<View>(android.R.id.content)
            val save = dialog.action("保存")
            fun layout(keyboardHeight: Int) {
                content.dispatchApplyWindowInsets(WindowInsets.Builder()
                    .setInsets(WindowInsets.Type.ime(), Insets.of(0, 0, 0, keyboardHeight)).build())
                decor.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
                decor.layout(0, 0, 960, 480)
                val position = IntArray(2)
                save.getLocationInWindow(position)
                assertTrue(position[1] + save.height <= 480 - keyboardHeight)
            }
            layout(0)
            assertEquals(10, form.childCount)
            val fullHeight = scroll.height
            assertTrue(fullHeight > 0 && form.height > 0)
            layout(279)
            assertTrue(scroll.height in 1 until fullHeight)
            layout(0)
            assertEquals(fullHeight, scroll.height)
        } finally {
            dialog.dismiss()
        }
    }

    @Test fun lakeAndOwnerMatchedIdleClipReturnAfterCall() {
        val media = AvatarAssets(ownerKey = "owner", idleClip = File(activity.cacheDir, "idle.mp4"))
        val standby = paired.copy(avatarAssets = media)
        render(standby)
        val container = view("standbyContainer") as ViewGroup
        val lake = container.getChildAt(0) as ImageView
        assertEquals(R.drawable.lake, shadowOf(lake.drawable).createdFromResId)
        assertEquals(55f, lake.translationX)
        assertEquals(media, ReflectionHelpers.getField<AvatarAssets>(activity, "standbyClipAssets"))
        render(standby.copy(callPhase = CallPhase.LISTENING))
        assertEquals(View.GONE, container.visibility)
        assertEquals(View.GONE, view("standbyAvatarVideo").visibility)
        assertNull(ReflectionHelpers.getField<AvatarAssets?>(activity, "standbyClipAssets"))
        render(standby)
        assertEquals(View.VISIBLE, container.visibility)
        assertEquals(media, ReflectionHelpers.getField<AvatarAssets>(activity, "standbyClipAssets"))
        render(standby.copy(pairedOwnerKey = "other"))
        assertNull(ReflectionHelpers.getField<AvatarAssets?>(activity, "standbyClipAssets"))
    }

    @Test fun idleVideoLoopsSilentlyAndReleasesDecoderWhenSettingsOpen() {
        val file = File(activity.cacheDir, "idle.mp4")
        val media = AvatarAssets(ownerKey = "owner", idleClip = file)
        ShadowMediaPlayer.addMediaInfo(DataSource.toDataSource(file.absolutePath),
            ShadowMediaPlayer.MediaInfo(2_000, 0))
        // Give the dashboard a visible window without starting the background service.
        val host = Robolectric.buildActivity(Activity::class.java).setup()
        val root = view("rootFrame")
        (root.parent as ViewGroup).removeView(root)
        host.get().setContentView(root)
        val surface = SurfaceTexture(0)
        val video = view("standbyAvatarVideo") as TextureView
        video.setSurfaceTexture(surface)
        ReflectionHelpers.setField(activity, "loadedAssets", media)
        render(paired.copy(avatarAssets = media))
        ReflectionHelpers.setField(activity, "resumed", true)
        activity.onWindowFocusChanged(true)
        shadowOf(Looper.getMainLooper()).idle()
        val player = ReflectionHelpers.getField<MediaPlayer>(activity, "clipPlayer")
        assertEquals(View.VISIBLE, video.visibility)
        assertTrue(player.isLooping)
        assertTrue(player.isPlaying)
        assertEquals(0f, shadowOf(player).leftVolume)
        assertEquals(0f, shadowOf(player).rightVolume)
        view("clockTextView").performClick()
        assertNull(ReflectionHelpers.getField<MediaPlayer?>(activity, "clipPlayer"))
        assertEquals(View.GONE, video.visibility)
        surface.release()
        host.pause().stop().destroy()
    }

    @Test fun suspensionGuideCanBeDismissedAndReopenedUntilRecovery() {
        val asleep = paired.copy(suspendedVmId = "vm", linkConnected = false)
        render(asleep)
        val guide = view("suspendedPanel") as ViewGroup
        assertEquals(View.VISIBLE, guide.visibility)
        val back = (0 until guide.childCount).map { guide.getChildAt(it) }
            .filterIsInstance<TextView>().single { it.text == "ダッシュボードに戻る" }
        assertTrue(back.performClick())
        assertEquals(View.GONE, guide.visibility)
        assertEquals(View.VISIBLE, view("standbyContainer").visibility)
        assertFalse(view("talk").isEnabled)
        assertTrue(view("standbyPortrait").performClick())
        assertEquals(View.VISIBLE, guide.visibility)
        render(paired)
        assertEquals(View.GONE, guide.visibility)
        assertTrue(view("talk").isEnabled)
    }

    @Test fun networkWarningSupportsWifiShortcutAndPreservesPinnedText() {
        render(paired.copy(errorSeverity = ErrorSeverity.NETWORK_WARNING, pinnedNotice = "テスト通知"))
        val portrait = view("standbyPortrait")
        assertEquals("テスト通知", (view("pinnedNoticeView") as TextView).text.toString())
        val corner = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 1f, 1f, 0)
        assertFalse(portrait.dispatchTouchEvent(corner))
        corner.recycle()
        assertTrue(portrait.performLongClick())
        assertEquals(Settings.ACTION_WIFI_SETTINGS, shadowOf(activity).nextStartedActivity.action)
        render(paired.copy(hardwareMicMuted = true))
        assertFalse(portrait.isLongClickable)
        assertFalse(portrait.isEnabled)
        assertFalse(view("talk").isEnabled)
        assertTrue((view("pinnedNoticeView") as TextView).text.contains("本体上部"))
    }

    @Test fun verticalSwipeSwitchesLeftAndRightBottomWhileKeepingAvatarFixed() {
        render(paired)
        val panel = view("homePanel") as HomePanel
        panel.measure(
            View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY),
        )
        panel.layout(0, 0, 960, 480)
        val portrait = view("standbyPortrait")
        val initialAvatarTop = portrait.top + portrait.translationY

        val now = java.time.ZonedDateTime.now()
        val start = now.plusMinutes(20).toOffsetDateTime().toString()
        val end = now.plusMinutes(60).toOffsetDateTime().toString()
        val config = jp.nuits.echomuse.home.HomeConfig(
            "https://ha.example/api/websocket",
            mapOf(
                jp.nuits.echomuse.home.Slot.CALENDAR to "calendar.family",
                jp.nuits.echomuse.home.Slot.WEATHER to "weather.home",
            ),
        )
        panel.render(jp.nuits.echomuse.home.HomeState(
            config = config,
            link = jp.nuits.echomuse.home.Link.ONLINE,
            entities = mapOf(
                "weather.home" to jp.nuits.echomuse.home.Entity("sunny", temperature = 14.5, temperatureUnit = "°C"),
            ),
            events = listOf(jp.nuits.echomuse.home.CalendarEvent("夕食の買い出し", start, end, "スーパー")),
            eventsLoaded = true,
            forecast = jp.nuits.echomuse.home.WeatherForecast(16.0, 5.0, 10),
        ))

        assertEquals(0, panel.currentPage)
        // Swipe up from mid-screen -> switches to Page 1.
        val down = MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, 200f, 300f, 0)
        val move = MotionEvent.obtain(0, 40, MotionEvent.ACTION_MOVE, 200f, 120f, 0)
        val up = MotionEvent.obtain(0, 80, MotionEvent.ACTION_UP, 200f, 100f, 0)
        panel.dispatchTouchEvent(down)
        panel.dispatchTouchEvent(move)
        panel.dispatchTouchEvent(up)
        down.recycle(); move.recycle(); up.recycle()

        assertEquals(1, panel.currentPage)
        assertEquals(initialAvatarTop, portrait.top + portrait.translationY, 0.01f)

        val found = arrayListOf<View>()
        panel.findViewsWithText(found, "夕食の買い出し", View.FIND_VIEWS_WITH_TEXT)
        assertEquals(1, found.size)
        val weatherFound = arrayListOf<View>()
        panel.findViewsWithText(weatherFound, "14.5°C", View.FIND_VIEWS_WITH_TEXT)
        assertEquals(1, weatherFound.size)
        val unwantedHeader = arrayListOf<View>()
        panel.findViewsWithText(unwantedHeader, "今日の予定", View.FIND_VIEWS_WITH_TEXT)
        assertTrue(unwantedHeader.isEmpty())

        // Swipe down -> returns to Page 0.
        val down2 = MotionEvent.obtain(100, 100, MotionEvent.ACTION_DOWN, 200f, 120f, 0)
        val move2 = MotionEvent.obtain(100, 140, MotionEvent.ACTION_MOVE, 200f, 300f, 0)
        val up2 = MotionEvent.obtain(100, 180, MotionEvent.ACTION_UP, 200f, 320f, 0)
        panel.dispatchTouchEvent(down2)
        panel.dispatchTouchEvent(move2)
        panel.dispatchTouchEvent(up2)
        down2.recycle(); move2.recycle(); up2.recycle()
        assertEquals(0, panel.currentPage)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun wallpaperResetRequiresConfirmationWithoutCrashing() {
        val store = WallpaperStore.shared(activity.filesDir)
        val photo = store.stage(Bitmap.createBitmap(200, 100, Bitmap.Config.ARGB_8888))
        store.commit(store.snapshot(), listOf(photo), 30)
        val dialog = openWallpapers()
        try {
            val reset = dialog.action("標準に戻す")
            assertTrue(reset.isEnabled)
            reset.performClick()
            val confirm = ShadowAlertDialog.getLatestAlertDialog()
            assertNotSame(dialog, confirm)
            assertTrue(confirm.isShowing)
            confirm.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(dialog.action("標準に戻す").isEnabled)
            reset.performClick()
            val confirm2 = ShadowAlertDialog.getLatestAlertDialog()
            confirm2.getButton(AlertDialog.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse(dialog.action("標準に戻す").isEnabled)
        } finally {
            dialog.dismiss()
        }
    }

    @Test fun allEndedEventsRenderUniformlyWithoutPrimaryHighlight() {
        val now = java.time.ZonedDateTime.parse("2026-12-25T21:30:00+09:00")
        val page = CalendarPage(activity, {}, {}, clock = { now })
        val config = jp.nuits.echomuse.home.HomeConfig(
            "https://ha.example/api/websocket",
            mapOf(jp.nuits.echomuse.home.Slot.CALENDAR to "calendar.family"),
        )
        page.render(jp.nuits.echomuse.home.HomeState(
            config = config,
            link = jp.nuits.echomuse.home.Link.ONLINE,
            events = listOf(
                jp.nuits.echomuse.home.CalendarEvent("朝会", "2026-12-25T10:00:00+09:00", "2026-12-25T10:30:00+09:00"),
                jp.nuits.echomuse.home.CalendarEvent("夕食", "2026-12-25T19:00:00+09:00", "2026-12-25T20:00:00+09:00"),
            ),
            eventsLoaded = true,
        ))
        val primaryCard = ReflectionHelpers.getField<View>(page, "primaryCard")
        assertEquals(View.GONE, primaryCard.visibility)
        val rows = ReflectionHelpers.getField<List<View>>(page, "secondaryRows")
        assertEquals(View.VISIBLE, rows[0].visibility)
        assertEquals(View.VISIBLE, rows[1].visibility)
        assertEquals(View.GONE, rows[2].visibility)
    }

    @Test fun widgetsAlignWithPortraitAndFitTheirContent() {
        val panel = view("homePanel") as HomePanel
        val calendar = ReflectionHelpers.getField<CalendarPage>(panel, "calendarPage")
        val music = ReflectionHelpers.getField<MusicPage>(panel, "musicPage")
        val now = java.time.ZonedDateTime.parse("2026-12-25T21:30:00+09:00")
        ReflectionHelpers.setField(calendar, "clock", { now })
        val playerId = "media_player.echo"
        panel.render(HomeState(
            config = HomeConfig("https://ha.example/api/websocket", mapOf(
                Slot.CALENDAR to "calendar.family", Slot.MEDIA_PLAYER to playerId,
            )),
            link = Link.ONLINE,
            entities = mapOf(playerId to Entity("playing", mediaTitle = "曲名")),
            eventsLoaded = true,
            events = (1..4).map {
                val start = now.minusHours(it.toLong())
                jp.nuits.echomuse.home.CalendarEvent("予定$it", start.toString(), start.plusMinutes(30).toString())
            },
        ))
        panel.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
        panel.layout(0, 0, 960, 480)
        val portrait = view("standbyPortrait")
        val dots = ReflectionHelpers.getField<View>(panel, "pageDots")
        for (page in listOf(calendar, music)) {
            val frame = ReflectionHelpers.getField<View>(page, "frame")
            assertEquals(portrait.top, frame.top)
            assertEquals(portrait.bottom, frame.bottom)
            assertEquals(frame.top.toFloat(), page.x + frame.left)
            assertEquals(frame.top / 2f, dots.x + dots.width / 2f)
            panel.positionForSwap(1f)
            assertEquals(frame.top.toFloat(), panel.clockColumn.width - page.x - frame.right)
            assertEquals(frame.top / 2f, panel.clockColumn.width - dots.x - dots.width / 2f)
            panel.positionForSwap(0f)
        }
        val rows = ReflectionHelpers.getField<List<View>>(calendar, "secondaryRows")
        assertEquals(4, rows.count { it.visibility == View.VISIBLE })
        assertTrue(rows.last().bottom <= (rows.last().parent as View).height)
        val cover = ReflectionHelpers.getField<View>(music, "artworkFrame")
        assertEquals(24, cover.left)
        assertEquals(cover.left, cover.top)
        assertEquals(164, cover.width)
        assertEquals(cover.width, cover.height)
        val clock = ReflectionHelpers.getField<View>(music, "miniClockView")
        val info = ReflectionHelpers.getField<ViewGroup>(music, "infoColumn")
        assertTrue(cover.right < info.left)
        assertEquals(cover.top, clock.top)
        assertEquals(clock.bottom, info.top)
        assertEquals(cover.bottom, info.bottom)
        val controls = ReflectionHelpers.getField<ViewGroup>(music, "controlsRow")
        val frame = cover.parent as View
        assertTrue(cover.bottom < controls.top)
        assertEquals(3, controls.childCount)
        val previous = controls.getChildAt(0)
        val playPause = controls.getChildAt(1)
        val next = controls.getChildAt(2)
        assertEquals(frame.width / 2, controls.left + playPause.left + playPause.width / 2)
        assertEquals(playPause.left - previous.right, next.left - playPause.right)
        for (button in listOf(previous, playPause, next)) {
            assertEquals(12, controls.top + button.top - cover.bottom)
            assertEquals(18, frame.height - controls.top - button.bottom)
        }

        val mic = view("talk")
        fun micCenter() = panel.clockControls.x + mic.x + mic.width / 2f
        for (progress in listOf(0f, 0.5f, 1f)) {
            panel.positionForSwap(progress)
            val playCenter = music.x + frame.x + controls.x + playPause.x + playPause.width / 2f
            for (page in listOf(0, 1, 2, 1, 0)) {
                panel.setPage(page, animate = false)
                assertEquals(playCenter, micCenter())
            }
        }
    }

    @Test fun callScreenMatchesStandbyAvatarSide() {
        val motion = ReflectionHelpers.getField<StandbyMotion>(activity, "motion")
        val caption = view("captionScrollView")
        val avatar = view("callBodyFrame")
        val header = view("callHeaderText")
        val bargeIn = view("bargeInBtn")
        val hangup = view("hangupBtn")
        val jumpLatest = view("jumpLatestBtn")
        fun leftOf(v: View) = (v.layoutParams as android.widget.FrameLayout.LayoutParams).leftMargin

        // Default (not swapped): standby avatar is on the right -> call avatar on right, caption on left.
        ReflectionHelpers.setField(motion, "swapped", false)
        render(paired.copy(callPhase = CallPhase.LISTENING))
        assertEquals(510, leftOf(avatar))
        assertEquals(36, leftOf(header))
        assertEquals(36, leftOf(caption))
        assertEquals(36, leftOf(bargeIn))
        assertEquals(322, leftOf(hangup))
        assertEquals(316, leftOf(jumpLatest))

        // Swapped: standby avatar is on the left -> call avatar on left, caption on right.
        render(paired)
        ReflectionHelpers.setField(motion, "swapped", true)
        render(paired.copy(callPhase = CallPhase.LISTENING))
        assertEquals(30, leftOf(avatar))
        assertEquals(484, leftOf(header))
        assertEquals(484, leftOf(caption))
        assertEquals(484, leftOf(bargeIn))
        assertEquals(770, leftOf(hangup))
        assertEquals(764, leftOf(jumpLatest))
    }

    @Test fun mediaPlayerSplitsLightRowForMiniPlayerAndSupportsThirdPage() {
        val homePanel = ReflectionHelpers.getField<HomePanel>(activity, "homePanel")
        val miniPlayer = ReflectionHelpers.getField<View>(homePanel, "miniMusicPlayer")
        val lights = ReflectionHelpers.getField<List<View>>(homePanel, "lights")
        val musicPage = ReflectionHelpers.getField<MusicPage>(homePanel, "musicPage")

        // Without media_player: wide 210px light tiles and hidden mini-player.
        val noMusic = jp.nuits.echomuse.home.HomeState(
            config = jp.nuits.echomuse.home.HomeConfig(
                "https://ha.example/api/websocket",
                mapOf(jp.nuits.echomuse.home.Slot.LIGHT to "light.room"),
            ),
            link = jp.nuits.echomuse.home.Link.ONLINE,
        )
        homePanel.render(noMusic)
        assertEquals(View.GONE, miniPlayer.visibility)
        assertEquals(210, (lights[0].layoutParams as android.widget.FrameLayout.LayoutParams).width)
        assertEquals(226, (lights[1].layoutParams as android.widget.FrameLayout.LayoutParams).leftMargin)

        // With media_player: compact 96px light tiles and visible mini-player.
        val withMusic = jp.nuits.echomuse.home.HomeState(
            config = jp.nuits.echomuse.home.HomeConfig(
                "https://ha.example/api/websocket",
                mapOf(
                    jp.nuits.echomuse.home.Slot.LIGHT to "light.room",
                    jp.nuits.echomuse.home.Slot.MEDIA_PLAYER to "media_player.echo_muse",
                ),
            ),
            link = jp.nuits.echomuse.home.Link.ONLINE,
            entities = mapOf(
                "media_player.echo_muse" to jp.nuits.echomuse.home.Entity(
                    state = "playing",
                    friendlyName = "Echo Muse",
                    mediaTitle = "夜に駆ける",
                    mediaArtist = "YOASOBI",
                    mediaAlbum = "THE BOOK",
                    volumeLevel = 0.45,
                ),
            ),
        )
        homePanel.render(withMusic)
        assertEquals(View.VISIBLE, miniPlayer.visibility)
        assertEquals(96, (lights[0].layoutParams as android.widget.FrameLayout.LayoutParams).width)
        assertEquals(106, (lights[1].layoutParams as android.widget.FrameLayout.LayoutParams).leftMargin)
        assertEquals("♪ 夜に駆ける — YOASOBI", ReflectionHelpers.getField<TextView>(miniPlayer, "titleView").text.toString())

        // Tapping mini-player title jumps directly to Page 3 (index 2).
        ReflectionHelpers.getField<View>(miniPlayer, "titleView").performClick()
        assertEquals(2, homePanel.currentPage)
        assertEquals("夜に駆ける", ReflectionHelpers.getField<TextView>(musicPage, "trackTitleView").text.toString())
        assertEquals("YOASOBI", ReflectionHelpers.getField<TextView>(musicPage, "artistView").text.toString())
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun scrollingIsLimitedToTheVisibleMusicPage() {
        val host = Robolectric.setupActivity(Activity::class.java)
        val panel = HomePanel(host) {}
        host.setContentView(panel)
        val playerId = "media_player.echo"
        val media = Entity(
            state = "playing",
            mediaTitle = "星降る夜の散歩道 〜海辺の小さな街まで〜",
            mediaArtist = "東京楽団",
            mediaAlbum = "夜空をめぐる旅 〜コンサートホールでのライブ録音〜",
            friendlyName = "Echo Show 5 - リビングルームのミュージックプレイヤー",
        )
        val demo = HomeState(
            config = HomeConfig("https://ha.example/api/websocket", mapOf(Slot.MEDIA_PLAYER to playerId)),
            link = Link.ONLINE,
            entities = mapOf(playerId to media),
        )
        panel.render(demo)
        val mini = ReflectionHelpers.getField<View>(panel, "miniMusicPlayer")
        val full = ReflectionHelpers.getField<View>(panel, "musicPage")
        val volume = ReflectionHelpers.getField<View>(panel, "volumeCard")
        val summary = ReflectionHelpers.getField<TextView>(mini, "titleView")
        val labels = listOf("trackTitleView", "artistView", "albumView").map {
            ReflectionHelpers.getField<TextView>(full, it)
        } + ReflectionHelpers.getField<TextView>(volume, "nameView")

        fun scrolling(label: TextView): Boolean {
            val marquee = ReflectionHelpers.getField<Any?>(label, "mMarquee") ?: return false
            return !ReflectionHelpers.callInstanceMethod<Boolean>(marquee, "isStopped")
        }

        val canvas = android.graphics.Canvas(Bitmap.createBitmap(960, 480, Bitmap.Config.ARGB_8888))
        fun drawPanel() {
            panel.measure(View.MeasureSpec.makeMeasureSpec(960, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(480, View.MeasureSpec.EXACTLY))
            panel.layout(0, 0, 960, 480)
            panel.draw(canvas)
        }

        drawPanel()
        assertTrue("Mini player", scrolling(summary))
        assertTrue(labels.none(::scrolling))
        panel.setPage(2, animate = false)
        drawPanel()
        assertFalse(scrolling(summary))
        assertEquals(View.GONE, ReflectionHelpers.getField<View>(full, "statusLabel").visibility)
        for (label in labels) {
            assertEquals(label.text.toString(), label.layout.getLineWidth(0) > label.width, scrolling(label))
        }
        assertTrue(scrolling(labels.first()))
        assertFalse(scrolling(labels[1]))

        panel.render(demo.copy(entities = mapOf(playerId to media.copy(volumeLevel = 0.5))))
        assertTrue(scrolling(labels.first()))
        val titleTop = labels.first().top
        panel.render(demo.copy(entities = mapOf(playerId to media.copy(state = "paused"))))
        drawPanel()
        assertEquals(View.GONE, ReflectionHelpers.getField<View>(full, "statusLabel").visibility)
        assertEquals(titleTop, labels.first().top)
        assertEquals("再生", ReflectionHelpers.getField<View>(full, "playPauseBtn").contentDescription)
        panel.setPage(1, animate = false)
        assertFalse(scrolling(summary))
        assertTrue(labels.none(::scrolling))
    }
}
