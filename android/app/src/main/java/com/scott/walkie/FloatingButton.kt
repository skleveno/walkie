package com.scott.walkie

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.drawable.GradientDrawable
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.Settings
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Small over-other-apps button. Tap it to pick a friend, hold it to talk.
 * It also pops up when a one-to-one call comes in while the app is hidden.
 */
class FloatingButtonController(
    context: Context,
    private val vm: AppViewModel,
) {
    private val appContext = context.applicationContext
    private val windowManager = appContext.getSystemService(Context.WINDOW_SERVICE) as WindowManager
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private var job: Job? = null
    private var buttonRoot: LinearLayout? = null
    private var circle: View? = null
    private var label: TextView? = null
    private var pickerRoot: LinearLayout? = null

    private var targetId = ""
    private var targetName = ""
    private var popped = false
    private var holding = false
    private var holdRunnable: Runnable? = null
    private var downAt = 0L
    private var lastState: UiState? = null

    fun start() {
        if (job != null) return
        job = scope.launch {
            vm.state.collect { state -> render(state) }
        }
    }

    fun stop() {
        job?.cancel()
        job = null
        cancelHold()
        closePicker()
        hideButton()
    }

    fun render(state: UiState) {
        lastState = state
        val ptt = state.ptt
        if (ptt is PttState.Listening && ptt.groupId == null && ptt.roomKey == null && ptt.peerId.isNotBlank()) {
            if (targetId != ptt.peerId) targetId = ptt.peerId
            val caller = ptt.callerName.ifBlank {
                state.selected?.takeIf { it.id == ptt.peerId }?.username.orEmpty()
            }
            if (caller.isNotBlank()) targetName = caller
            if (state.floatingPopup) popped = true
        }

        val visible = state.stage == Stage.MAIN &&
            !state.appVisible &&
            Settings.canDrawOverlays(appContext) &&
            (state.floatingButton || popped)

        if (!visible) {
            popped = false
            closePicker()
            hideButton()
            return
        }

        ensureButton()
        val transmitting = ptt is PttState.Transmitting && ptt.peerId == targetId && targetId.isNotBlank()
        val listening = ptt is PttState.Listening && ptt.groupId == null && ptt.roomKey == null &&
            ptt.peerId == targetId && targetId.isNotBlank()
        val text = when {
            transmitting -> "Talking..."
            listening -> "Listening..."
            targetName.isNotBlank() -> "@$targetName"
            else -> "Tap to pick"
        }
        label?.text = text
        val color = when {
            transmitting -> COLOR_TALK
            listening -> COLOR_LISTEN
            state.status == "busy" -> COLOR_BUSY
            else -> COLOR_READY
        }
        (circle?.background as? GradientDrawable)?.setColor(color)
    }

    private fun ensureButton() {
        if (buttonRoot != null) return
        val root = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
        }
        val size = dp(62)
        val frame = FrameLayout(appContext).apply {
            layoutParams = LinearLayout.LayoutParams(size, size)
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(COLOR_READY)
                setStroke(dp(2), 0x99FFFFFF.toInt())
            }
            elevation = dp(6).toFloat()
        }
        val icon = ImageView(appContext).apply {
            setImageResource(android.R.drawable.ic_btn_speak_now)
            setColorFilter(Color.WHITE)
            layoutParams = FrameLayout.LayoutParams(dp(30), dp(30), Gravity.CENTER)
        }
        frame.addView(icon)
        frame.setOnTouchListener { _, event ->
            handleTouch(event)
            true
        }
        val text = TextView(appContext).apply {
            setTextColor(Color.WHITE)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            setShadowLayer(4f, 0f, 0f, Color.BLACK)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            text = "Tap to pick"
            setPadding(dp(4), dp(2), dp(4), 0)
        }
        root.addView(frame)
        root.addView(text)
        circle = frame
        label = text

        val params = WindowManager.LayoutParams(
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.TOP or Gravity.END
            x = dp(10)
            y = dp(150)
        }
        runCatching { windowManager.addView(root, params) }.onSuccess { buttonRoot = root }
    }

    private fun hideButton() {
        val root = buttonRoot ?: return
        buttonRoot = null
        circle = null
        label = null
        runCatching { windowManager.removeView(root) }
    }

    @SuppressLint("ClickableViewAccessibility")
    private fun handleTouch(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                if (targetId.isBlank()) {
                    openPicker()
                    return
                }
                downAt = SystemClock.uptimeMillis()
                holding = false
                cancelHold()
                val runnable = Runnable {
                    if (targetId.isNotBlank()) {
                        holding = true
                        startTalk()
                    }
                }
                holdRunnable = runnable
                handler.postDelayed(runnable, HOLD_MS)
            }
            MotionEvent.ACTION_UP -> {
                cancelHold()
                if (holding) {
                    holding = false
                    vm.stopPtt()
                } else if (SystemClock.uptimeMillis() - downAt < HOLD_MS) {
                    openPicker()
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                cancelHold()
                if (holding) {
                    holding = false
                    vm.stopPtt()
                }
            }
        }
    }

    private fun cancelHold() {
        holdRunnable?.let { handler.removeCallbacks(it) }
        holdRunnable = null
    }

    private fun startTalk() {
        val state = lastState ?: return
        val peer = findPeer(state, targetId) ?: return
        vm.startFloatingPtt(peer)
    }

    private fun findPeer(state: UiState, id: String): Peer? {
        val known = state.friends.firstOrNull { it.id == id }
            ?: state.recent.firstOrNull { it.id == id }
            ?: state.selected?.takeIf { it.id == id }
            ?: state.searchResults.firstOrNull { it.id == id }
            ?: state.groups.flatMap { it.members }.firstOrNull { it.id == id }
            ?: state.room?.members?.firstOrNull { it.id == id }
        if (known != null) return known.copy(online = true)
        val ptt = state.ptt
        if (ptt is PttState.Listening && ptt.peerId == id) {
            return Peer(id = id, username = ptt.callerName, name = ptt.callerName, online = true)
        }
        return null
    }

    private fun openPicker() {
        if (pickerRoot != null) closePicker()
        val state = lastState ?: return
        val panel = LinearLayout(appContext).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(0xFF141816.toInt())
                cornerRadius = dp(14).toFloat()
                setStroke(dp(1), 0xFF2A332E.toInt())
            }
            setPadding(dp(14), dp(12), dp(14), dp(10))
        }
        panel.addView(TextView(appContext).apply {
            text = "TALK TO"
            setTextColor(0xFF8C968F.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10f)
            letterSpacing = 0.12f
            setPadding(0, 0, 0, dp(6))
        })

        val friends = state.friends.sortedWith(
            compareByDescending<Peer> { it.online }.thenBy { it.username.lowercase() },
        ).take(10)
        if (friends.isEmpty()) {
            panel.addView(TextView(appContext).apply {
                text = "Add friends in the app first."
                setTextColor(0xFFCBD2CC.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 13f)
                setPadding(0, dp(4), 0, dp(8))
            })
        }
        val scroll = ScrollView(appContext)
        val list = LinearLayout(appContext).apply { orientation = LinearLayout.VERTICAL }
        friends.forEach { peer ->
            val row = LinearLayout(appContext).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, dp(9), 0, dp(9))
                setOnClickListener {
                    targetId = peer.id
                    targetName = peer.username
                    closePicker()
                    lastState?.let { render(it) }
                }
            }
            val name = TextView(appContext).apply {
                text = "@${peer.username}"
                setTextColor(if (peer.online) 0xFFEFF2ED.toInt() else 0xFF8C968F.toInt())
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val status = TextView(appContext).apply {
                text = when {
                    !peer.online -> "Offline"
                    peer.busy -> "Busy"
                    else -> "Online"
                }
                setTextColor(
                    when {
                        !peer.online -> 0xFF8C968F.toInt()
                        peer.busy -> 0xFFE0A020.toInt()
                        else -> 0xFF19C37D.toInt()
                    },
                )
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11f)
            }
            row.addView(name)
            row.addView(status)
            list.addView(row)
        }
        scroll.addView(list)
        if (friends.size > 6) {
            scroll.layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                dp(260),
            )
        }
        panel.addView(scroll)
        panel.addView(TextView(appContext).apply {
            text = "CANCEL"
            setTextColor(0xFF8C968F.toInt())
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12f)
            gravity = Gravity.CENTER
            setPadding(0, dp(10), 0, dp(2))
            setOnClickListener { closePicker() }
        })

        val params = WindowManager.LayoutParams(
            dp(250),
            WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE,
            PixelFormat.TRANSLUCENT,
        ).apply {
            gravity = Gravity.CENTER
        }
        runCatching { windowManager.addView(panel, params) }.onSuccess { pickerRoot = panel }
    }

    private fun closePicker() {
        val panel = pickerRoot ?: return
        pickerRoot = null
        runCatching { windowManager.removeView(panel) }
    }

    private fun dp(value: Int): Int = (value * appContext.resources.displayMetrics.density).toInt()

    companion object {
        private const val HOLD_MS = 300L
        private const val COLOR_READY = 0xFF19C37D.toInt()
        private const val COLOR_BUSY = 0xFFE0A020.toInt()
        private const val COLOR_TALK = 0xFFE5484D.toInt()
        private const val COLOR_LISTEN = 0xFF2F6FED.toInt()
    }
}
