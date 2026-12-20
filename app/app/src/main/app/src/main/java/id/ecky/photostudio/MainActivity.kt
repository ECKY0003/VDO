package id.ecky.photostudio

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.*
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.OpenableColumns
import android.text.TextUtils
import android.view.*
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

class MainActivity : ComponentActivity() {

    private data class VideoItem(
        val uri: String,
        val name: String,
        val durationMs: Long = 0L,
        val resolution: String = "VIDEO",
        val width: Int = 0,
        val height: Int = 0
    )

    private val prefsName = "lvc_glass_player"
    private val keyHistory = "recent_videos"

    private val textPrimary = "#F8FAFC"
    private val textMuted = "#CBD5E1"
    private val textDim = "#94A3B8"
    private val accentCyan = "#38BDF8"
    private val accentViolet = "#A78BFA"
    private val accentGold = "#FBBF24"

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var audioManager: AudioManager

    private var isPlayerScreen = false
    private var currentUri: Uri? = null
    private var currentTitle = "Video"
    private var currentSizeBytes = -1L

    private var mediaPlayer: MediaPlayer? = null
    private var isPrepared = false
    private var resumePositionMs = 0
    private var videoWidth = 0
    private var videoHeight = 0
    private var currentSpeed = 1.0f
    private var aspectMode = "FIT"
    private var isLocked = false
    private var isSeeking = false
    private var controlsVisible = true
    private var isLandscape = false

    private var surfaceView: SurfaceView? = null
    private var videoContainer: FrameLayout? = null
    private var topOverlay: LinearLayout? = null
    private var bottomOverlay: LinearLayout? = null
    private var centerPlayBtn: FrameLayout? = null
    private var unlockOnlyBtn: FrameLayout? = null
    private var playPauseIcon: IconView? = null
    private var centerPlayIcon: IconView? = null
    private var qualityBadge: TextView? = null
    private var speedChip: TextView? = null
    private var aspectChip: TextView? = null
    private var seekBar: SeekBar? = null
    private var currentTimeTv: TextView? = null
    private var totalTimeTv: TextView? = null
    private var hudBox: LinearLayout? = null
    private var hudIcon: IconView? = null
    private var hudText: TextView? = null
    private var loadingText: TextView? = null
    private var historyContainer: LinearLayout? = null

    private var activeGesture = "NONE"
    private var dragStartBrightness = 0.5f
    private var dragStartVolume = 0

    private val hideHudRunnable = Runnable {
        hudBox?.animate()?.alpha(0f)?.setDuration(180)?.withEndAction {
            hudBox?.visibility = View.GONE
        }?.start()
    }

    private val hideControlsRunnable = Runnable {
        if (isPlayerScreen && isPlayingSafe() && !isSeeking && !isLocked) {
            setControlsVisible(false)
        }
    }

    private val progressRunnable = object : Runnable {
        override fun run() {
            if (isPlayerScreen && isPrepared && !isSeeking) {
                val pos = safeCurrentPosition()
                val dur = safeDuration()
                if (dur > 0) {
                    seekBar?.max = dur
                    seekBar?.progress = pos.coerceIn(0, dur)
                    currentTimeTv?.text = formatTime(pos.toLong())
                    totalTimeTv?.text = formatTime(dur.toLong())
                }
            }
            if (isPlayerScreen) {
                handler.postDelayed(this, 350L)
            }
        }
    }

    private val videoPicker =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                try {
                    contentResolver.takePersistableUriPermission(
                        uri,
                        Intent.FLAG_GRANT_READ_URI_PERMISSION
                    )
                } catch (_: Exception) {
                }
                openPlayer(uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        window.statusBarColor = Color.TRANSPARENT
        window.navigationBarColor = Color.TRANSPARENT
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (isPlayerScreen) {
                    if (isLocked) {
                        toast("Buka kunci layar terlebih dahulu")
                    } else {
                        showHome()
                    }
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                }
            }
        })

        val incoming = intent
        if (incoming?.action == Intent.ACTION_VIEW && incoming.data != null) {
            openPlayer(incoming.data!!)
        } else {
            showHome()
        }
    }

    override fun onPause() {
        super.onPause()
        if (isPlayerScreen) {
            resumePositionMs = safeCurrentPosition()
            if (isPlayingSafe()) {
                try {
                    mediaPlayer?.pause()
                } catch (_: Exception) {
                }
                updatePlayIcons(false)
            }
        }
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        super.onDestroy()
    }

    private fun dp(value: Int): Int {
        return (value * resources.displayMetrics.density).toInt()
    }

    private fun dpF(value: Float): Float {
        return value * resources.displayMetrics.density
    }

    private fun toast(msg: String) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun glassBg(
        topHex: String = "#2AFFFFFF",
        bottomHex: String = "#10FFFFFF",
        strokeHex: String = "#44FFFFFF",
        radiusDp: Float = 20f
    ): GradientDrawable {
        return GradientDrawable(
            GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor(topHex), Color.parseColor(bottomHex))
        ).apply {
            cornerRadius = dpF(radiusDp)
            setStroke(max(1, dp(1)), Color.parseColor(strokeHex))
        }
    }

    private fun glassRipple(
        topHex: String = "#2AFFFFFF",
        bottomHex: String = "#10FFFFFF",
        strokeHex: String = "#44FFFFFF",
        radiusDp: Float = 20f
    ): RippleDrawable {
        val mask = GradientDrawable().apply {
            cornerRadius = dpF(radiusDp)
            setColor(Color.WHITE)
        }
        return RippleDrawable(
            ColorStateList.valueOf(Color.parseColor("#35FFFFFF")),
            glassBg(topHex, bottomHex, strokeHex, radiusDp),
            mask
        )
    }

    private fun applySystemBarPadding(
        view: View,
        hPadDp: Int,
        topPadDp: Int,
        bottomPadDp: Int
    ) {
        view.setOnApplyWindowInsetsListener { v, insets ->
            val topInset: Int
            val bottomInset: Int
            val leftInset: Int
            val rightInset: Int
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val sys = insets.getInsets(
                    WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout()
                )
                topInset = sys.top
                bottomInset = sys.bottom
                leftInset = sys.left
                rightInset = sys.right
            } else {
                @Suppress("DEPRECATION")
                topInset = insets.systemWindowInsetTop
                @Suppress("DEPRECATION")
                bottomInset = insets.systemWindowInsetBottom
                @Suppress("DEPRECATION")
                leftInset = insets.systemWindowInsetLeft
                @Suppress("DEPRECATION")
                rightInset = insets.systemWindowInsetRight
            }
            v.setPadding(
                leftInset + dp(hPadDp),
                topInset + dp(topPadDp),
                rightInset + dp(hPadDp),
                bottomInset + dp(bottomPadDp)
            )
            insets
        }
        view.requestApplyInsets()
    }

    private fun setImmersive(enabled: Boolean) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            window.insetsController?.let { controller ->
                if (enabled) {
                    controller.hide(
                        WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                    )
                    controller.systemBarsBehavior =
                        WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                } else {
                    controller.show(
                        WindowInsets.Type.statusBars() or WindowInsets.Type.navigationBars()
                    )
                }
            }
        } else {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility = if (enabled) {
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                    View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                    View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
            } else {
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                    View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            }
        }
    }

    private fun resetBrightness() {
        val lp = window.attributes
        lp.screenBrightness = WindowManager.LayoutParams.BRIGHTNESS_OVERRIDE_NONE
        window.attributes = lp
    }

    private fun makeGlassIconButton(
        icon: String,
        sizeDp: Int = 40,
        iconPadDp: Int = 10,
        topHex: String = "#66141C30",
        bottomHex: String = "#400D1322",
        strokeHex: String = "#48FFFFFF",
        tint: Int = Color.WHITE,
        onClick: () -> Unit
    ): Pair<FrameLayout, IconView> {
        val iv = IconView(this, icon, tint, 2f)
        val box = FrameLayout(this).apply {
            background = glassRipple(topHex, bottomHex, strokeHex, sizeDp / 2f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
            addView(
                iv,
                FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    Gravity.CENTER
                ).apply {
                    setMargins(dp(iconPadDp), dp(iconPadDp), dp(iconPadDp), dp(iconPadDp))
                }
            )
        }
        return box to iv
    }

    private fun makeGlassChip(
        text: String,
        textColor: String = textPrimary,
        topHex: String = "#66141C30",
        bottomHex: String = "#400D1322",
        strokeHex: String = "#44FFFFFF",
        onClick: () -> Unit
    ): TextView {
        return TextView(this).apply {
            this.text = text
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor(textColor))
            gravity = Gravity.CENTER
            setPadding(dp(12), dp(7), dp(12), dp(7))
            background = glassRipple(topHex, bottomHex, strokeHex, 99f)
            isClickable = true
            isFocusable = true
            setOnClickListener { onClick() }
        }
    }

    private fun showHome() {
        handler.removeCallbacksAndMessages(null)
        releasePlayer()
        isPlayerScreen = false
        isLocked = false
        isLandscape = false
        requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        resetBrightness()
        setImmersive(false)

        val root = FrameLayout(this)

        val bg = GlassOrbBackground(this)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            bg.setRenderEffect(RenderEffect.createBlurEffect(65f, 65f, Shader.TileMode.CLAMP))
        }
        root.addView(
            bg,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        val scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
        }
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
        }
        applySystemBarPadding(body, 18, 16, 24)
        scroll.addView(body)
        root.addView(
            scroll,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        )

        body.addView(TextView(this).apply {
            text = "4K ULTRA HD  •  GLASS UI"
            textSize = 11f
            letterSpacing = 0.12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(accentCyan))
            setPadding(dp(13), dp(6), dp(13), dp(6))
            background = glassBg("#3338BDF8", "#140EA5E9", "#6638BDF8", 99f)
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(16) })

        body.addView(TextView(this).apply {
            text = "LVC Glass Player"
            textSize = 31f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textPrimary))
        })

        body.addView(TextView(this).apply {
            text = "Pemutar video modern dengan akselerasi hardware 4K, kontrol gestur halus, dan tampilan kaca transparan."
            textSize = 13.5f
            setLineSpacing(dpF(3f), 1f)
            setTextColor(Color.parseColor(textMuted))
            setPadding(0, dp(6), 0, dp(20))
        })

        val heroCard = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(20), dp(20), dp(20))
            background = glassRipple("#38FFFFFF", "#12FFFFFF", "#5CFFFFFF", 24f)
            isClickable = true
            isFocusable = true
            setOnClickListener { videoPicker.launch(arrayOf("video/*")) }
        }

        val heroTop = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val playBadge = FrameLayout(this).apply {
            background = glassBg("#5538BDF8", "#338B5CF6", "#88FFFFFF", 18f)
            addView(
                IconView(this@MainActivity, "play", Color.WHITE, 2f),
                FrameLayout.LayoutParams(dp(24), dp(24), Gravity.CENTER)
            )
        }
        heroTop.addView(playBadge, LinearLayout.LayoutParams(dp(54), dp(54)).apply {
            marginEnd = dp(14)
        })

        val heroText = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        heroText.addView(TextView(this).apply {
            text = "Pilih Video dari HP"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textPrimary))
        })
        heroText.addView(TextView(this).apply {
            text = "Dukung MP4, MKV, WebM hingga 4K UHD"
            textSize = 12.5f
            setTextColor(Color.parseColor(textMuted))
            setPadding(0, dp(3), 0, 0)
        })
        heroTop.addView(heroText, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        heroCard.addView(heroTop)

        heroCard.addView(View(this).apply {
            background = GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(
                    Color.TRANSPARENT,
                    Color.parseColor("#55FFFFFF"),
                    Color.TRANSPARENT
                )
            )
        }, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            dp(1)
        ).apply {
            topMargin = dp(16)
            bottomMargin = dp(14)
        })

        val featRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        listOf("4K UHD", "Gesture", "Speed 2x", "Lock").forEach { tag ->
            featRow.addView(TextView(this).apply {
                text = tag
                textSize = 11f
                gravity = Gravity.CENTER
                typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
                setTextColor(Color.parseColor(textPrimary))
                setPadding(dp(10), dp(5), dp(10), dp(5))
                background = glassBg("#26FFFFFF", "#0EFFFFFF", "#38FFFFFF", 99f)
            }, LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { marginEnd = dp(7) })
        }
        heroCard.addView(featRow)
        body.addView(heroCard, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(14) })

        val infoRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        infoRow.addView(
            makeMiniGlassStat("Kecerahan", "Geser sisi kiri layar", accentGold),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = dp(6)
            }
        )
        infoRow.addView(
            makeMiniGlassStat("Volume", "Geser sisi kanan layar", accentViolet),
            LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginStart = dp(6)
            }
        )
        body.addView(infoRow, LinearLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = dp(22) })

        val histHeader = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(2), 0, dp(2), dp(10))
        }
        histHeader.addView(TextView(this).apply {
            text = "TERAKHIR DIPUTAR"
            textSize = 11.5f
            letterSpacing = 0.08f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.parseColor(textDim))
        }, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))

        histHeader.addView(TextView(this).apply {
            text = "Bersihkan"
            textSize = 12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(Color.parseColor(accentCyan))
            setPadding(dp(8), dp(4), dp(4), dp(4))
            setOnClickListener {
                saveHistory(emptyList())
                renderHistoryList()
                toast("Riwayat dibersihkan")
            }
        })
        body.addView(histHeader)

        historyCon
