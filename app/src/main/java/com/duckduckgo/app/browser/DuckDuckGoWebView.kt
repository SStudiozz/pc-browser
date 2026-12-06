/*
 * Copyright (c) 2017 DuckDuckGo
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.duckduckgo.app.browser

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Paint
import android.graphics.Path
import android.os.Message
import android.os.SystemClock
import android.net.Uri
import android.print.PrintDocumentAdapter
import android.util.AttributeSet
import android.util.SparseArray
import android.view.ActionMode
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.WindowInsets
import android.view.autofill.AutofillValue
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.webkit.DownloadListener
import android.webkit.WebBackForwardList
import android.webkit.WebChromeClient
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.core.graphics.Insets
import androidx.core.view.NestedScrollingChild3
import androidx.core.view.NestedScrollingChildHelper
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.webkit.JavaScriptReplyProxy
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewCompat.WebMessageListener
import com.duckduckgo.app.browser.navigation.safeCopyBackForwardList
import com.duckduckgo.app.browser.uilock.BrowserUiLockFeature
import com.duckduckgo.codegen.annotations.InjectWith
import com.duckduckgo.common.utils.DispatcherProvider
import com.duckduckgo.di.android.support.AndroidSupportInjection
import com.duckduckgo.di.scopes.ViewScope
import com.duckduckgo.duckchat.api.DuckAiTextSelectionDecorator
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import logcat.LogPriority.ERROR
import logcat.asLog
import logcat.logcat
import javax.inject.Inject

/**
 * WebView subclass which allows the WebView to
 *   - hide the toolbar when placed in a CoordinatorLayout
 *   - add the flag so that users' typing isn't used for personalisation
 *
 * Originally based on https://github.com/takahirom/webview-in-coordinatorlayout for scrolling behaviour
 */
@InjectWith(ViewScope::class)
class DuckDuckGoWebView :
    WebView,
    NestedScrollingChild3 {
    enum class InputMode { MOUSE, CONTROLLER, AUTO }

    private val pcSettingsName = "pc_browser_settings"
    private var pcInputMode = InputMode.MOUSE
    private var pcControllerActive = false
    private var pcPageSupportsGamepad = false
    private var lastClampedTopY: Boolean = true // when created we are always at the top
    private var contentAllowsSwipeToRefresh: Boolean = true
    private var enableSwipeRefreshCallback: ((Boolean) -> Unit)? = null
    private var hasGestureFinished = true
    private var canSwipeToRefresh = true
    private var systemAutofillCallback: (() -> Unit)? = null
    private var bottomPullListener: BottomPullListener? = null
    private var pullPointerId = MotionEvent.INVALID_POINTER_ID
    private val bottomPull = BottomPullTracker(
        touchSlopPx = ViewConfiguration.get(context).scaledTouchSlop,
        longPressTimeoutMs = ViewConfiguration.getLongPressTimeout().toLong(),
    )

    private var lastY: Int = 0
    private var lastDeltaY: Int = 0
    private val scrollOffset = IntArray(2)
    private val scrollConsumed = IntArray(2)
    private var nestedOffsetY: Int = 0
    private var nestedScrollHelper: NestedScrollingChildHelper = NestedScrollingChildHelper(this)
    private val helper = CoordinatorLayoutHelper()

    private var isDestroyed: Boolean = false
    private var isSafeWebViewEnabled: Boolean = true
    private var stripImeInsetsEnabled: Boolean = false

    // Drawn inside the browser window rather than as an Android system overlay.
    private var pcCursorX = -1f
    private var pcCursorY = -1f
    private var pcCursorVisible = false
    private var pcPointerDown = false
    private var pcDirectGesture = false
    private var pcMultiTouchActive = false
    private var pcMoved = false
    private var pcDownX = 0f
    private var pcDownY = 0f
    private var pcLastFingerX = 0f
    private var pcLastFingerY = 0f
    private var pcCursorScale = 0.52f
    private var pcCursorSpeed = 1.35f
    private var pcCursorBitmap: Bitmap? = null
    private var pcPagePointerLocked = false
    private var pagePointerLockStateListener: ((Boolean) -> Unit)? = null
    private val pcTouchSlop = ViewConfiguration.get(context).scaledTouchSlop
    private val pcHoldDelayMs = 1_100L
    private val pcHoldRunnable = Runnable {
        if (!pcDirectGesture && !pcMoved && pcCursorVisible) {
            pcPointerDown = true
            dispatchVirtualEvent(MotionEvent.ACTION_DOWN, pcCursorX, pcCursorY)
        }
    }
    private val pagePointerLockPoller = object : Runnable {
        override fun run() {
            if (isDestroyed) return
            evaluateJavascript("(document.pointerLockElement !== null).toString()") { result ->
                val locked = result == "true" || result == "\"true\""
                if (locked != pcPagePointerLocked) {
                    pcPagePointerLocked = locked
                    if (pcInputMode == InputMode.AUTO) {
                        pcControllerActive = locked
                        if (locked) {
                            pcCursorVisible = false
                            pcPointerDown = false
                            pcDirectGesture = false
                            removeCallbacks(pcHoldRunnable)
                            invalidate()
                        }
                        pagePointerLockStateListener?.invoke(locked)
                    }
                }
            }
            postDelayed(this, 250L)
        }
    }
    private val pcCursorOutlinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xff0f172a.toInt()
        style = Paint.Style.FILL
    }
    private val pcCursorFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xfff8fafc.toInt()
        style = Paint.Style.FILL
    }

    @Inject
    lateinit var dispatcherProvider: DispatcherProvider

    @Inject
    lateinit var browserUiLockFeature: BrowserUiLockFeature

    @Inject
    lateinit var duckAiTextSelectionDecorator: DuckAiTextSelectionDecorator

    constructor(context: Context) : this(context, null)
    constructor(
        context: Context,
        attrs: AttributeSet?,
    ) : super(context, attrs) {
        isNestedScrollingEnabled = true
        setLayerType(View.LAYER_TYPE_HARDWARE, null)
        overScrollMode = View.OVER_SCROLL_NEVER
        val preferences = context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE)
        pcInputMode = preferences.getString("input_mode", InputMode.MOUSE.name)
            ?.let { runCatching { InputMode.valueOf(it) }.getOrDefault(InputMode.MOUSE) }
            ?: InputMode.MOUSE
        pcCursorScale = preferences
            .getFloat("cursor_scale", 0.52f)
        settings.textZoom = preferences.getInt("resolution_percent", 100)
        pcCursorSpeed = preferences
            .getFloat("cursor_speed", 1.35f)
        preferences.getString("cursor_image_uri", null)?.let { uri ->
            pcCursorBitmap = runCatching {
                context.contentResolver.openInputStream(Uri.parse(uri)).use { BitmapFactory.decodeStream(it) }
            }.getOrNull()
        }
    }

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? =
        super.startActionMode(decorate(callback))

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? =
        super.startActionMode(decorate(callback), type)

    private fun decorate(callback: ActionMode.Callback?): ActionMode.Callback? =
        if (::duckAiTextSelectionDecorator.isInitialized) duckAiTextSelectionDecorator.decorate(callback, pageUrl = url) else callback

    override fun onAttachedToWindow() {
        AndroidSupportInjection.inject(this)
        super.onAttachedToWindow()
        helper.onViewAttached(this)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        val adjustedInsets = if (stripImeInsetsEnabled) stripImeInsets(insets) else insets
        return super.onApplyWindowInsets(adjustedInsets)
    }

    // Zero any IME inset passed to the WebView to avoid double-padding if the IME padding is handled by the surrounding layout.
    // Reference https://developer.android.com/develop/ui/views/layout/webapps/understand-window-insets
    private fun stripImeInsets(insets: WindowInsets): WindowInsets {
        val windowInsetsCompat = WindowInsetsCompat.toWindowInsetsCompat(insets, this)

        if (windowInsetsCompat.getInsets(WindowInsetsCompat.Type.ime()) == Insets.NONE) return insets

        return WindowInsetsCompat.Builder(windowInsetsCompat)
            .setInsets(WindowInsetsCompat.Type.ime(), Insets.NONE)
            .build()
            .toWindowInsets() ?: insets
    }

    override fun destroy() {
        isDestroyed = true && isSafeWebViewEnabled
        removeCallbacks(pagePointerLockPoller)
        super.destroy()
    }

    override fun stopLoading() {
        if (!isDestroyed) {
            super.stopLoading()
        }
    }

    override fun onPause() {
        if (!isDestroyed) {
            super.onPause()
        }
    }

    override fun onResume() {
        if (!isDestroyed) {
            super.onResume()
        }
    }

    override fun loadUrl(url: String) {
        if (!isDestroyed) {
            super.loadUrl(url)
        }
    }

    override fun loadUrl(
        url: String,
        additionalHttpHeaders: Map<String, String>,
    ) {
        if (!isDestroyed) {
            super.loadUrl(url, additionalHttpHeaders)
        }
    }

    override fun reload() {
        if (!isDestroyed) {
            super.reload()
        }
    }

    override fun goForward() {
        if (!isDestroyed) {
            super.goForward()
        }
    }

    override fun goBackOrForward(steps: Int) {
        if (!isDestroyed) {
            super.goBackOrForward(steps)
        }
    }

    override fun findAllAsync(find: String) {
        if (!isDestroyed) {
            super.findAllAsync(find)
        }
    }

    override fun findNext(forward: Boolean) {
        if (!isDestroyed) {
            super.findNext(forward)
        }
    }

    override fun clearSslPreferences() {
        if (!isDestroyed) {
            super.clearSslPreferences()
        }
    }

    override fun setDownloadListener(listener: DownloadListener?) {
        if (!isDestroyed) {
            super.setDownloadListener(listener)
        }
    }

    override fun requestFocusNodeHref(hrefMsg: Message?) {
        if (!isDestroyed) {
            super.requestFocusNodeHref(hrefMsg)
        }
    }

    override fun setWebChromeClient(client: WebChromeClient?) {
        if (!isDestroyed) {
            super.setWebChromeClient(client)
        }
    }

    override fun setWebViewClient(client: WebViewClient) {
        if (!isDestroyed) {
            super.setWebViewClient(client)
        }
    }

    override fun setFindListener(listener: FindListener?) {
        if (!isDestroyed) {
            super.setFindListener(listener)
        }
    }

    override fun autofill(value: AutofillValue?) {
        if (!isDestroyed) {
            super.autofill(value)
            systemAutofillCallback?.invoke()
        }
    }

    override fun autofill(values: SparseArray<AutofillValue?>) {
        if (!isDestroyed) {
            super.autofill(values)
            systemAutofillCallback?.invoke()
        }
    }

    override fun getUrl(): String? {
        if (isDestroyed) return null
        return super.getUrl()
    }

    fun safeCopyBackForwardList(): WebBackForwardList? {
        if (isDestroyed) return null
        return (this as WebView).safeCopyBackForwardList()
    }

    fun createSafePrintDocumentAdapter(documentName: String): PrintDocumentAdapter? {
        if (isDestroyed) return null
        return createPrintDocumentAdapter(documentName)
    }

    val safeSettings: WebSettings?
        get() {
            if (isDestroyed) return null
            return getSettings()
        }

    val safeHitTestResult: HitTestResult?
        get() {
            if (isDestroyed) return null
            return getHitTestResult()
        }

    fun setBottomMatchingBehaviourEnabled(value: Boolean) {
        helper.setBottomMatchingBehaviourEnabled(value)
    }

    /**
     * Enable when the surrounding layout already resizes for the keyboard, so IME insets are
     * zeroed out before reaching the WebView and it does not additionally shrink its visual
     * viewport for them.
     */
    fun setStripImeInsetsEnabled(value: Boolean) {
        stripImeInsetsEnabled = value
    }

    override fun onCreateInputConnection(outAttrs: EditorInfo): InputConnection? {
        val inputConnection = super.onCreateInputConnection(outAttrs) ?: return null

        addNoPersonalisedFlag(outAttrs)

        return inputConnection
    }

    private fun addNoPersonalisedFlag(outAttrs: EditorInfo) {
        outAttrs.imeOptions = outAttrs.imeOptions or IME_FLAG_NO_PERSONALIZED_LEARNING
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (!pcCursorVisible || pcCursorX < 0f || pcCursorY < 0f) return

        val density = resources.displayMetrics.density
        val s = pcCursorScale * density
        pcCursorBitmap?.let { bitmap ->
            val size = 32f * s
            canvas.drawBitmap(bitmap, null, android.graphics.RectF(pcCursorX, pcCursorY, pcCursorX + size, pcCursorY + size), null)
            return
        }
        val pointer = Path().apply {
            moveTo(pcCursorX, pcCursorY)
            lineTo(pcCursorX, pcCursorY + 22f * s)
            lineTo(pcCursorX + 6f * s, pcCursorY + 17f * s)
            lineTo(pcCursorX + 12f * s, pcCursorY + 29f * s)
            lineTo(pcCursorX + 17f * s, pcCursorY + 26f * s)
            lineTo(pcCursorX + 11f * s, pcCursorY + 14f * s)
            lineTo(pcCursorX + 20f * s, pcCursorY + 14f * s)
            close()
        }
        canvas.drawPath(pointer, pcCursorOutlinePaint)
        val inset = 1.5f * density
        pointer.offset(inset, inset)
        canvas.drawPath(pointer, pcCursorFillPaint)
    }

    /** Cycles through compact, normal, and large pointer sizes and persists the choice. */
    fun cycleCursorSize(): Float {
        pcCursorScale = when {
            pcCursorScale < 0.58f -> 0.68f
            pcCursorScale < 0.76f -> 0.88f
            else -> 0.52f
        }
        context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE)
            .edit()
            .putFloat("cursor_scale", pcCursorScale)
            .apply()
        invalidate()
        return pcCursorScale
    }

    fun setCursorScale(scale: Float) {
        pcCursorScale = scale.coerceIn(0.35f, 1.8f)
        context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE)
            .edit()
            .putFloat("cursor_scale", pcCursorScale)
            .apply()
        invalidate()
    }

    fun setCursorSpeed(speed: Float) {
        pcCursorSpeed = speed.coerceIn(0.5f, 3.0f)
        context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE)
            .edit()
            .putFloat("cursor_speed", pcCursorSpeed)
            .apply()
    }

    fun setResolution(percent: Int) {
        settings.textZoom = percent.coerceIn(70, 140)
        context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE)
            .edit().putInt("resolution_percent", percent.coerceIn(70, 140)).apply()
    }

    fun setCursorImage(uri: Uri?) {
        pcCursorBitmap = uri?.let {
            runCatching { context.contentResolver.openInputStream(it).use { stream -> BitmapFactory.decodeStream(stream) } }.getOrNull()
        }
        context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE).edit()
            .putString("cursor_image_uri", uri?.toString()).apply()
        invalidate()
    }

    fun cycleInputMode(): InputMode {
        pcInputMode = when (pcInputMode) {
            InputMode.MOUSE -> InputMode.CONTROLLER
            InputMode.CONTROLLER -> InputMode.AUTO
            InputMode.AUTO -> InputMode.MOUSE
        }
        pcControllerActive = when (pcInputMode) {
            InputMode.CONTROLLER -> true
            InputMode.AUTO -> pcPagePointerLocked
            InputMode.MOUSE -> false
        }
        if (pcControllerActive) pcCursorVisible = false
        context.getSharedPreferences(pcSettingsName, Context.MODE_PRIVATE)
            .edit()
            .putString("input_mode", pcInputMode.name)
            .apply()
        if (pcInputMode != InputMode.CONTROLLER) {
            pcPointerDown = false
            pcDirectGesture = false
            removeCallbacks(pcHoldRunnable)
        }
        invalidate()
        return pcInputMode
    }

    fun currentInputMode(): InputMode = pcInputMode

    /** Monitors the page Pointer Lock API so AUTO can replace a captured mouse with the pad. */
    fun startPagePointerLockMonitoring(listener: (Boolean) -> Unit) {
        pagePointerLockStateListener = listener
        removeCallbacks(pagePointerLockPoller)
        post(pagePointerLockPoller)
    }

    /** Called after navigation; Auto mode only enables controller handling on gamepad-capable pages. */
    fun detectControllerSupport() {
        evaluateJavascript(
            "(typeof navigator.getGamepads === 'function' && navigator.getGamepads().length > 0).toString()",
        ) { result ->
            pcPageSupportsGamepad = result == "true" || result == "\"true\""
        }
    }

    private fun controllerModeActive(): Boolean =
        pcInputMode == InputMode.CONTROLLER ||
            (pcInputMode == InputMode.AUTO && pcControllerActive)

    private fun isControllerKey(event: KeyEvent): Boolean =
        (event.source and (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)) != 0 ||
            event.keyCode in setOf(
                KeyEvent.KEYCODE_BUTTON_A,
                KeyEvent.KEYCODE_BUTTON_B,
                KeyEvent.KEYCODE_BUTTON_X,
                KeyEvent.KEYCODE_BUTTON_Y,
                KeyEvent.KEYCODE_BUTTON_L1,
                KeyEvent.KEYCODE_BUTTON_R1,
                KeyEvent.KEYCODE_BUTTON_START,
                KeyEvent.KEYCODE_DPAD_UP,
                KeyEvent.KEYCODE_DPAD_DOWN,
                KeyEvent.KEYCODE_DPAD_LEFT,
                KeyEvent.KEYCODE_DPAD_RIGHT,
            )

    private fun controllerFallbackKey(keyCode: Int): Int? = when (keyCode) {
        KeyEvent.KEYCODE_BUTTON_A -> KeyEvent.KEYCODE_ENTER
        KeyEvent.KEYCODE_BUTTON_B -> KeyEvent.KEYCODE_ESCAPE
        KeyEvent.KEYCODE_BUTTON_X -> KeyEvent.KEYCODE_SPACE
        KeyEvent.KEYCODE_BUTTON_Y -> KeyEvent.KEYCODE_TAB
        KeyEvent.KEYCODE_BUTTON_L1 -> KeyEvent.KEYCODE_PAGE_UP
        KeyEvent.KEYCODE_BUTTON_R1 -> KeyEvent.KEYCODE_PAGE_DOWN
        KeyEvent.KEYCODE_BUTTON_START -> KeyEvent.KEYCODE_ESCAPE
        KeyEvent.KEYCODE_DPAD_UP -> KeyEvent.KEYCODE_DPAD_UP
        KeyEvent.KEYCODE_DPAD_DOWN -> KeyEvent.KEYCODE_DPAD_DOWN
        KeyEvent.KEYCODE_DPAD_LEFT -> KeyEvent.KEYCODE_DPAD_LEFT
        KeyEvent.KEYCODE_DPAD_RIGHT -> KeyEvent.KEYCODE_DPAD_RIGHT
        else -> null
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        if (isControllerKey(event) && (pcInputMode == InputMode.CONTROLLER || pcInputMode == InputMode.AUTO)) {
            pcControllerActive = true
            pcCursorVisible = false
            if (keyCode in dpadKeys) {
                if (keyCode == KeyEvent.KEYCODE_DPAD_LEFT) adjustPageZoom(-10)
                if (keyCode == KeyEvent.KEYCODE_DPAD_RIGHT) adjustPageZoom(10)
                return true
            }
            controllerFallbackKey(keyCode)?.let { mapped ->
                val mappedEvent = KeyEvent(
                    event.downTime,
                    event.eventTime,
                    KeyEvent.ACTION_DOWN,
                    mapped,
                    event.repeatCount,
                    event.metaState,
                    event.deviceId,
                    event.scanCode,
                    event.flags,
                    event.source,
                )
                return super.onKeyDown(mapped, mappedEvent)
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        if (isControllerKey(event) && (pcInputMode == InputMode.CONTROLLER || pcInputMode == InputMode.AUTO)) {
            if (keyCode in dpadKeys) {
                return true
            }
            controllerFallbackKey(keyCode)?.let { mapped ->
                val mappedEvent = KeyEvent(
                    event.downTime,
                    event.eventTime,
                    KeyEvent.ACTION_UP,
                    mapped,
                    event.repeatCount,
                    event.metaState,
                    event.deviceId,
                    event.scanCode,
                    event.flags,
                    event.source,
                )
                return super.onKeyUp(mapped, mappedEvent)
            }
        }
        return super.onKeyUp(keyCode, event)
    }

    private fun dispatchControllerKeyToPage(keyCode: Int, action: Int) {
        val key = when (keyCode) {
            KeyEvent.KEYCODE_DPAD_UP -> "ArrowUp"
            KeyEvent.KEYCODE_DPAD_DOWN -> "ArrowDown"
            KeyEvent.KEYCODE_DPAD_LEFT -> "ArrowLeft"
            KeyEvent.KEYCODE_DPAD_RIGHT -> "ArrowRight"
            else -> return
        }
        val type = if (action == KeyEvent.ACTION_DOWN) "keydown" else "keyup"
        evaluateJavascript("document.dispatchEvent(new KeyboardEvent('$type',{key:'$key',code:'$key',keyCode:$keyCode,which:$keyCode,bubbles:true,cancelable:true}))", null)
    }

    private val dpadKeys = setOf(
        KeyEvent.KEYCODE_DPAD_UP,
        KeyEvent.KEYCODE_DPAD_DOWN,
        KeyEvent.KEYCODE_DPAD_LEFT,
        KeyEvent.KEYCODE_DPAD_RIGHT,
    )

    private fun adjustPageZoom(delta: Int) {
        settings.textZoom = (settings.textZoom + delta).coerceIn(70, 180)
        invalidate()
    }

    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if ((event.source and (InputDevice.SOURCE_GAMEPAD or InputDevice.SOURCE_JOYSTICK)) != 0) {
            if (pcInputMode == InputMode.AUTO || pcInputMode == InputMode.CONTROLLER) {
                pcControllerActive = true
                pcCursorVisible = false
                invalidate()
            }
        }
        return super.onGenericMotionEvent(event)
    }

    private fun updatePcCursor(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                // A tap never teleports the mouse. The first touch creates the pointer at the
                // centre of the page; subsequent touches operate like a trackpad and move it
                // only by the distance the finger is dragged.
                if (!pcCursorVisible) {
                    pcCursorX = width / 2f
                    pcCursorY = height / 2f
                    pcCursorVisible = true
                }
                pcLastFingerX = event.x
                pcLastFingerY = event.y
                invalidate()
            }
            MotionEvent.ACTION_MOVE -> {
                if (!pcCursorVisible) return
                val dx = event.x - pcLastFingerX
                val dy = event.y - pcLastFingerY
                pcCursorX = (pcCursorX + dx * pcCursorSpeed).coerceIn(0f, width.toFloat())
                pcCursorY = (pcCursorY + dy * pcCursorSpeed).coerceIn(0f, height.toFloat())
                pcLastFingerX = event.x
                pcLastFingerY = event.y
                pcCursorVisible = true
                invalidate()
            }
        }
    }

    private fun dispatchVirtualEvent(action: Int, x: Float, y: Float, source: MotionEvent? = null) {
        val now = SystemClock.uptimeMillis()
        val properties = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = MotionEvent.TOOL_TYPE_MOUSE
        }
        val coords = MotionEvent.PointerCoords().apply {
            this.x = x
            this.y = y
            pressure = 1f
            size = 1f
        }
        val event = MotionEvent.obtain(
            source?.downTime ?: now,
            now,
            action,
            1,
            arrayOf(properties),
            arrayOf(coords),
            source?.metaState ?: 0,
            if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) 0 else MotionEvent.BUTTON_PRIMARY,
            1f,
            1f,
            source?.deviceId ?: -1,
            0,
            InputDevice.SOURCE_MOUSE,
            0,
        )
        super.onTouchEvent(event)
        event.recycle()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(ev: MotionEvent): Boolean {
        // P.C. Browser is intentionally not a mobile touch surface. Consume the complete
        // multi-pointer stream before WebView sees it, preventing native scroll and pinch zoom.
        if (pcMultiTouchActive || ev.pointerCount > 1 || ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            if (ev.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                pcMultiTouchActive = true
                removeCallbacks(pcHoldRunnable)
                if (pcPointerDown) {
                    dispatchVirtualEvent(MotionEvent.ACTION_CANCEL, pcCursorX, pcCursorY, ev)
                    pcPointerDown = false
                }
            }
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                pcMultiTouchActive = false
                pcMoved = false
                pcDirectGesture = false
            }
            return true
        }
        if (pcInputMode == InputMode.AUTO && ev.actionMasked == MotionEvent.ACTION_DOWN) {
            // Touch input is the explicit signal to return from a controller-capable page to mouse mode.
            pcControllerActive = false
        }
        if (controllerModeActive()) {
            pcPointerDown = false
            pcDirectGesture = false
            removeCallbacks(pcHoldRunnable)
            return super.onTouchEvent(ev)
        }
        updatePcCursor(ev)
        parent.requestDisallowInterceptTouchEvent(true)

        // P.C. Browser uses one finger as a virtual mouse. Do not pass its movement to WebView,
        // otherwise WebView interprets the cursor movement as page scrolling. A two-finger
        // gesture is deliberately passed through so users retain native WebView scrolling and
        // pinch zoom.
        if (!pcDirectGesture && !pcPointerDown) {
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    pcDownX = ev.x
                    pcDownY = ev.y
                    pcMoved = false
                    pcDirectGesture = false
                    removeCallbacks(pcHoldRunnable)
                    postDelayed(pcHoldRunnable, pcHoldDelayMs)
                    return true
                }

                MotionEvent.ACTION_MOVE -> {
                    if (kotlin.math.hypot((ev.x - pcDownX).toDouble(), (ev.y - pcDownY).toDouble()) > pcTouchSlop) {
                        pcMoved = true
                        removeCallbacks(pcHoldRunnable)
                    }
                    return true
                }

                MotionEvent.ACTION_UP -> {
                    removeCallbacks(pcHoldRunnable)
                    if (!pcMoved) {
                        // A tap clicks the current virtual cursor, never the finger location.
                        dispatchVirtualEvent(MotionEvent.ACTION_DOWN, pcCursorX, pcCursorY, ev)
                        dispatchVirtualEvent(MotionEvent.ACTION_UP, pcCursorX, pcCursorY, ev)
                    }
                    invalidate()
                    return true
                }

                MotionEvent.ACTION_CANCEL -> {
                    removeCallbacks(pcHoldRunnable)
                    invalidate()
                    return true
                }
            }
        }

        if (pcDirectGesture) {
            val handled = super.onTouchEvent(ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                pcDirectGesture = false
                pcMoved = false
            }
            return handled
        }

        if (pcPointerDown) {
            val action = when (ev.actionMasked) {
                MotionEvent.ACTION_MOVE -> MotionEvent.ACTION_MOVE
                MotionEvent.ACTION_UP -> MotionEvent.ACTION_UP
                MotionEvent.ACTION_CANCEL -> MotionEvent.ACTION_CANCEL
                else -> ev.actionMasked
            }
            dispatchVirtualEvent(action, pcCursorX, pcCursorY, ev)
            if (ev.actionMasked == MotionEvent.ACTION_UP || ev.actionMasked == MotionEvent.ACTION_CANCEL) {
                pcPointerDown = false
                pcMoved = false
            }
            return true
        }

        val returnValue: Boolean

        val event = MotionEvent.obtain(ev)
        val action = event.actionMasked
        if (action == MotionEvent.ACTION_DOWN) {
            nestedOffsetY = 0
        }
        val viewTop = (event.rawY - event.y).toInt()
        trackBottomPull(event, viewTop)
        val pullOffset = bottomPull.touchOffset(viewTop)
        val eventY = event.y.toInt() + pullOffset
        event.offsetLocation(0f, (nestedOffsetY + pullOffset).toFloat())

        when (action) {
            MotionEvent.ACTION_UP -> {
                hasGestureFinished = true
                returnValue = super.onTouchEvent(event)
                stopNestedScroll()
            }

            MotionEvent.ACTION_MOVE -> {
                var deltaY = lastY - eventY

                lastClampedTopY = deltaY <= 0

                if (dispatchNestedPreScroll(0, deltaY, scrollConsumed, scrollOffset)) {
                    deltaY -= scrollConsumed[1]
                    lastY = eventY - scrollOffset[1]
                    event.offsetLocation(0f, (-scrollOffset[1]).toFloat())
                    nestedOffsetY += scrollOffset[1]
                }

                returnValue = super.onTouchEvent(event)

                if (dispatchNestedScroll(0, scrollOffset[1], 0, deltaY, scrollOffset)) {
                    event.offsetLocation(0f, scrollOffset[1].toFloat())
                    nestedOffsetY += scrollOffset[1]
                    lastY -= scrollOffset[1]
                }

                lastDeltaY = deltaY
            }

            MotionEvent.ACTION_DOWN -> {
                hasGestureFinished = false
                // disable swipeRefresh until we can be sure it should be enabled
                enableSwipeRefresh(false)

                returnValue = super.onTouchEvent(event)
                lastY = eventY
                startNestedScroll(ViewCompat.SCROLL_AXIS_VERTICAL)
            }

            else -> {
                returnValue = super.onTouchEvent(event)
                stopNestedScroll()
            }
        }

        return returnValue
    }

    private fun trackBottomPull(event: MotionEvent, viewTop: Int) {
        val wasPulling = bottomPull.isPulling
        val timeMs = event.eventTime
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                pullPointerId = event.getPointerId(0)
                bottomPull.onDown(event.screenY(0), timeMs)
            }
            MotionEvent.ACTION_MOVE -> if (bottomPull.onMove(event.pullPointerScreenY(), timeMs, viewTop)) {
                bottomPullListener?.onPull(bottomPull.distance)
            }
            MotionEvent.ACTION_POINTER_UP -> if (event.getPointerId(event.actionIndex) == pullPointerId) {
                val nextIndex = if (event.actionIndex == 0) 1 else 0
                pullPointerId = event.getPointerId(nextIndex)
                bottomPull.onPointerChanged(event.screenY(nextIndex), timeMs)
            }
            MotionEvent.ACTION_UP -> if (wasPulling) {
                bottomPull.onUp(event.pullPointerScreenY(), timeMs)
                bottomPullListener?.onPullReleased(bottomPull.releaseVelocity())
            }
            MotionEvent.ACTION_CANCEL -> {
                bottomPull.freeze()
                if (wasPulling) bottomPullListener?.onPullCancelled()
            }
        }
    }

    private fun MotionEvent.pullPointerScreenY(): Int = screenY(findPointerIndex(pullPointerId).coerceAtLeast(0))

    // every pointer shares the view's offset on screen.
    private fun MotionEvent.screenY(pointerIndex: Int): Int = (getY(pointerIndex) + rawY - y).toInt()

    override fun setNestedScrollingEnabled(enabled: Boolean) {
        nestedScrollHelper.isNestedScrollingEnabled = enabled
    }

    override fun stopNestedScroll() {
        nestedScrollHelper.stopNestedScroll()
    }

    override fun isNestedScrollingEnabled(): Boolean = nestedScrollHelper.isNestedScrollingEnabled

    override fun startNestedScroll(
        axes: Int,
        type: Int,
    ): Boolean = nestedScrollHelper.startNestedScroll(axes)

    override fun startNestedScroll(axes: Int): Boolean = nestedScrollHelper.startNestedScroll(axes)

    override fun stopNestedScroll(type: Int) {
        nestedScrollHelper.stopNestedScroll()
    }

    override fun hasNestedScrollingParent(): Boolean = nestedScrollHelper.hasNestedScrollingParent()

    override fun dispatchNestedScroll(
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        offsetInWindow: IntArray?,
        type: Int,
        consumed: IntArray,
    ) {
        nestedScrollHelper.dispatchNestedScroll(dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow)
    }

    override fun hasNestedScrollingParent(type: Int): Boolean = nestedScrollHelper.hasNestedScrollingParent()

    override fun dispatchNestedScroll(
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        offsetInWindow: IntArray?,
        type: Int,
    ): Boolean = nestedScrollHelper.dispatchNestedScroll(dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow)

    override fun dispatchNestedScroll(
        dxConsumed: Int,
        dyConsumed: Int,
        dxUnconsumed: Int,
        dyUnconsumed: Int,
        offsetInWindow: IntArray?,
    ): Boolean = nestedScrollHelper.dispatchNestedScroll(dxConsumed, dyConsumed, dxUnconsumed, dyUnconsumed, offsetInWindow)

    override fun dispatchNestedPreScroll(
        dx: Int,
        dy: Int,
        consumed: IntArray?,
        offsetInWindow: IntArray?,
        type: Int,
    ): Boolean = nestedScrollHelper.dispatchNestedPreScroll(dx, dy, consumed, offsetInWindow)

    override fun dispatchNestedPreScroll(
        dx: Int,
        dy: Int,
        consumed: IntArray?,
        offsetInWindow: IntArray?,
    ): Boolean = nestedScrollHelper.dispatchNestedPreScroll(dx, dy, consumed, offsetInWindow)

    override fun dispatchNestedFling(
        velocityX: Float,
        velocityY: Float,
        consumed: Boolean,
    ): Boolean = nestedScrollHelper.dispatchNestedFling(velocityX, velocityY, consumed)

    override fun dispatchNestedPreFling(
        velocityX: Float,
        velocityY: Float,
    ): Boolean = nestedScrollHelper.dispatchNestedPreFling(velocityX, velocityY)

    override fun onOverScrolled(
        scrollX: Int,
        scrollY: Int,
        clampedX: Boolean,
        clampedY: Boolean,
    ) {
        // taking into account lastDeltaY since we are only interested whether we clamped at the top
        lastClampedTopY = clampedY && lastDeltaY <= 0

        if (!lastClampedTopY) {
            canSwipeToRefresh = false // disable because user scrolled down so we need a new gesture
        }

        if (lastClampedTopY && hasGestureFinished) {
            canSwipeToRefresh = true // only enable if at the top and gestured finished
        }

        enableSwipeRefresh(canSwipeToRefresh && clampedY && scrollY == 0 && (lastDeltaY <= 0 || nestedOffsetY == 0))
        bottomPull.onOverScrolled(clampedY, canScrollDown = canScrollVertically(1)) { bottomPullListener?.canStartPull() == true }
        super.onOverScrolled(scrollX, scrollY, clampedX, clampedY)
    }

    fun setBottomPullListener(listener: BottomPullListener) {
        bottomPullListener = listener
    }

    fun removeBottomPullListener() {
        bottomPullListener = null
    }

    fun setEnableSwipeRefreshCallback(callback: (Boolean) -> Unit) {
        enableSwipeRefreshCallback = callback
    }

    fun removeEnableSwipeRefreshCallback() {
        enableSwipeRefreshCallback = null
    }

    fun setSystemAutofillCallback(callback: () -> Unit) {
        systemAutofillCallback = callback
    }

    fun removeSystemAutofillCallback() {
        systemAutofillCallback = null
    }

    private fun enableSwipeRefresh(enable: Boolean) {
        enableSwipeRefreshCallback?.invoke(enable && contentAllowsSwipeToRefresh)
    }

    internal fun setContentAllowsSwipeToRefresh(allowed: Boolean) {
        contentAllowsSwipeToRefresh = allowed
        if (!allowed || (::browserUiLockFeature.isInitialized && browserUiLockFeature.self().isEnabled())) {
            enableSwipeRefresh(allowed)
        }
    }

    fun isDestroyed(): Boolean = isDestroyed

    @SuppressLint("RequiresFeature", "AddWebMessageListenerUsage")
    suspend fun safeAddWebMessageListener(
        jsObjectName: String,
        allowedOriginRules: Set<String>,
        listener: WebMessageListener,
    ) = runCatching {
        if (!isDestroyed) {
            if (::dispatcherProvider.isInitialized) {
                withContext(dispatcherProvider.main()) {
                    if (!isActive) return@withContext
                    WebViewCompat.addWebMessageListener(
                        this@DuckDuckGoWebView,
                        jsObjectName,
                        allowedOriginRules,
                        listener,
                    )
                }
            }
        }
    }.getOrElse { exception ->
        logcat(ERROR) { "Error adding WebMessageListener: $jsObjectName: ${exception.asLog()}" }
    }

    @SuppressLint("RequiresFeature", "RemoveWebMessageListenerUsage")
    suspend fun safeRemoveWebMessageListener(jsObjectName: String) =
        runCatching {
            if (!isDestroyed) {
                if (::dispatcherProvider.isInitialized) {
                    withContext(dispatcherProvider.main()) {
                        if (!isActive) return@withContext
                        WebViewCompat.removeWebMessageListener(
                            this@DuckDuckGoWebView,
                            jsObjectName,
                        )
                    }
                }
            }
        }.getOrElse { exception ->
            logcat(ERROR) { "Error removing WebMessageListener: $jsObjectName: ${exception.asLog()}" }
        }

    @SuppressLint("RequiresFeature", "AddDocumentStartJavaScriptUsage")
    suspend fun safeAddDocumentStartJavaScript(
        script: String,
        allowedOriginRules: Set<String>,
    ): ScriptHandler? {
        return runCatching {
            if (!isDestroyed) {
                if (::dispatcherProvider.isInitialized) {
                    return withContext(dispatcherProvider.main()) {
                        if (!isActive) return@withContext null
                        return@withContext WebViewCompat.addDocumentStartJavaScript(
                            this@DuckDuckGoWebView,
                            script,
                            allowedOriginRules,
                        )
                    }
                }
            }
            null
        }.getOrElse { e ->
            logcat(ERROR) { "Error calling addDocumentStartJavaScript: ${e.asLog()}" }
            null
        }
    }

    @SuppressLint("RequiresFeature", "PostMessageUsage")
    suspend fun safePostMessage(
        replyProxy: JavaScriptReplyProxy,
        subscriptionEvent: String,
    ) {
        runCatching {
            if (!isDestroyed) {
                if (::dispatcherProvider.isInitialized) {
                    return withContext(dispatcherProvider.main()) {
                        if (!isActive) return@withContext
                        replyProxy.postMessage(subscriptionEvent)
                    }
                }
            }
            null
        }.getOrElse { e ->
            logcat(ERROR) { "Error calling addDocumentStartJavaScript: ${e.asLog()}" }
        }
    }

    companion object {
        /*
         * Taken from EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
         * We can't use that value directly as it was only added on Oreo, but we can apply the value anyway.
         */
        private const val IME_FLAG_NO_PERSONALIZED_LEARNING = 0x1000000
    }
}
