@file:OptIn(UnstableApi::class)

package com.opentv.app.player

import android.content.ComponentCallbacks
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.provider.Settings
import android.text.TextUtils
import android.view.Gravity
import android.view.LayoutInflater
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.TextView
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.opentv.app.R
import com.opentv.app.data.Prefs

/**
 * The small floating video window: the channel that plays keeps showing, on top of the app's other screens and of
 * other apps, and can be dragged around. Tapping it opens the big player, the "✕" stops the channel.
 *
 * It is an Android "overlay" window, which Android allows only after the viewer has switched on
 * "Display over other apps" for this app ([canDraw]). Main thread only.
 */
class FloatingPlayer(
    context: Context,
    private val prefs: Prefs,
    private val player: Player,
    private val onOpen: () -> Unit,
    private val onClose: () -> Unit,
) {
    private val app = context.applicationContext
    private val windowManager = app.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val density = app.resources.displayMetrics.density

    private var root: FrameLayout? = null
    private var playerView: PlayerView? = null
    private var titleView: TextView? = null
    private var params: WindowManager.LayoutParams? = null

    private val widthPx: Int get() = (FloatingRules.WIDTH_DP * density).toInt()
    private val heightPx: Int get() = (FloatingRules.HEIGHT_DP * density).toInt()
    private val screenW: Int get() = app.resources.displayMetrics.widthPixels
    private val screenH: Int get() = app.resources.displayMetrics.heightPixels

    val isShowing: Boolean get() = root != null

    /** "Display over other apps" is switched on for this app. */
    fun canDraw(): Boolean = Settings.canDrawOverlays(app)

    private val configCallbacks = object : ComponentCallbacks {
        override fun onConfigurationChanged(newConfig: Configuration) {
            keepInsideScreen()
        }

        override fun onLowMemory() {
        }
    }

    /** Puts the window on screen (or just updates its title when it is there already). False if Android refused. */
    fun show(title: String): Boolean {
        if (root != null) {
            updateTitle(title)
            return true
        }
        if (!canDraw()) return false
        val box = buildViews(title)
        val lp = WindowManager.LayoutParams(
            widthPx,
            heightPx,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // Hardware accelerated: the video is drawn on a TextureView, which shows nothing without it.
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN or
                WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED,
            PixelFormat.TRANSLUCENT,
        )
        lp.gravity = Gravity.TOP or Gravity.START
        val (x, y) = startPosition()
        lp.x = x
        lp.y = y
        lp.title = "OpenTV"
        try {
            windowManager.addView(box, lp)
        } catch (e: RuntimeException) {
            // Not allowed (the permission was taken back, or this phone refuses overlays): carry on without it.
            playerView?.player = null
            playerView = null
            titleView = null
            return false
        }
        root = box
        params = lp
        app.registerComponentCallbacks(configCallbacks)
        return true
    }

    fun updateTitle(title: String) {
        titleView?.text = title
    }

    fun hide() {
        val box = root ?: return
        playerView?.player = null
        try {
            windowManager.removeViewImmediate(box)
        } catch (e: RuntimeException) {
            // already gone
        }
        try {
            app.unregisterComponentCallbacks(configCallbacks)
        } catch (e: RuntimeException) {
            // never registered
        }
        root = null
        playerView = null
        titleView = null
        params = null
    }

    // ---- the views ---------------------------------------------------------------------------------
    private fun dp(value: Int): Int = (value * density).toInt()

    private fun buildViews(title: String): FrameLayout {
        val box = FrameLayout(app)
        box.background = GradientDrawable().apply {
            setColor(Color.BLACK)
            cornerRadius = dp(10).toFloat()
            setStroke(dp(1), 0x55FFFFFF)
        }
        box.clipToOutline = true // rounded corners, also for the video

        val view = LayoutInflater.from(app).inflate(R.layout.player_view, box, false) as PlayerView
        view.resizeMode = AspectRatioFrameLayout.RESIZE_MODE_FIT
        view.keepScreenOn = false // the big player keeps the screen on; a small window must not
        view.player = player
        box.addView(view, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        playerView = view

        // A transparent layer on top of the video takes the finger: a tap opens the app, a drag moves the window.
        val touch = View(app)
        touch.setOnTouchListener(DragListener())
        box.addView(touch, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))

        // Text only, with a soft shadow (no background), like the other labels over the picture.
        val label = TextView(app)
        label.text = title
        label.setTextColor(Color.WHITE)
        label.textSize = 11f
        label.typeface = Typeface.DEFAULT_BOLD
        label.maxLines = 1
        label.ellipsize = TextUtils.TruncateAt.END
        label.setShadowLayer(dp(3).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        label.setPadding(dp(8), 0, dp(40), dp(5))
        box.addView(label, FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.START))
        titleView = label

        val close = TextView(app)
        close.text = "✕"
        close.setTextColor(Color.WHITE)
        close.textSize = 16f
        close.typeface = Typeface.DEFAULT_BOLD
        close.gravity = Gravity.CENTER
        close.setShadowLayer(dp(4).toFloat(), 0f, dp(1).toFloat(), Color.BLACK)
        close.contentDescription = "Close the small window and stop the channel"
        close.setOnClickListener { onClose() }
        box.addView(close, FrameLayout.LayoutParams(dp(40), dp(40), Gravity.TOP or Gravity.END))
        return box
    }

    // ---- position ----------------------------------------------------------------------------------
    private fun startPosition(): Pair<Int, Int> {
        val savedX = prefs.floatX
        val savedY = prefs.floatY
        return if (savedX >= 0 && savedY >= 0) {
            FloatingRules.restore(savedX, savedY, screenW, screenH, widthPx, heightPx)
        } else {
            FloatingRules.startPosition(screenW, screenH, widthPx, heightPx, margin = dp(12), bottomReserve = dp(96))
        }
    }

    private fun keepInsideScreen() {
        val lp = params ?: return
        val box = root ?: return
        lp.x = FloatingRules.clamp(lp.x, widthPx, screenW)
        lp.y = FloatingRules.clamp(lp.y, heightPx, screenH)
        try {
            windowManager.updateViewLayout(box, lp)
        } catch (e: RuntimeException) {
            // gone
        }
    }

    private inner class DragListener : View.OnTouchListener {
        private val slop = ViewConfiguration.get(app).scaledTouchSlop.toFloat()
        private var downX = 0f
        private var downY = 0f
        private var startX = 0
        private var startY = 0
        private var dragging = false

        override fun onTouch(v: View, e: MotionEvent): Boolean {
            val lp = params ?: return false
            val box = root ?: return false
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX
                    downY = e.rawY
                    startX = lp.x
                    startY = lp.y
                    dragging = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    val dy = e.rawY - downY
                    if (!dragging && !FloatingRules.isTap(dx, dy, slop)) dragging = true
                    if (dragging) {
                        lp.x = FloatingRules.clamp(startX + dx.toInt(), widthPx, screenW)
                        lp.y = FloatingRules.clamp(startY + dy.toInt(), heightPx, screenH)
                        try {
                            windowManager.updateViewLayout(box, lp)
                        } catch (ex: RuntimeException) {
                            // gone
                        }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragging) {
                        prefs.floatX = lp.x
                        prefs.floatY = lp.y
                    } else {
                        v.performClick()
                        onOpen()
                    }
                }
                MotionEvent.ACTION_CANCEL -> dragging = false
            }
            return true
        }
    }

    companion object {
        /** Opens Android's "Display over other apps" page for this app (a normal app cannot switch it on by itself). */
        fun permissionIntent(context: Context): Intent =
            Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + context.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    }
}
