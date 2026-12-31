package `in`.evorez.vault.app.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.ImageFormat
import android.hardware.Camera
import android.view.Gravity
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import `in`.evorez.vault.app.MainActivity
import `in`.evorez.vault.app.qr.QrDecodeEngine
import `in`.evorez.vault.core.qr.QrDecoder

/**
 * Camera QR scanning.
 *
 * The camera is opened **only** after an explicit user tap on "Start camera"
 * and closed the moment a code is found, the user leaves the screen, or the
 * app is backgrounded. There is no background or continuous capture: the
 * preview is stopped on every exit path, and the permission is requested at
 * the moment of first use and never at launch.
 *
 * Decoding uses the framework camera API and [QrDecodeEngine], which is the
 * maintained ZXing decoder in the Gradle/CI build and the project's
 * pure-Kotlin decoder in the dependency-free sandbox build.
 */
class QrScannerController(private val activity: MainActivity, private val preview: SurfaceView) :
    SurfaceHolder.Callback, Camera.PreviewCallback {

    private var camera: Camera? = null
    private var frameCount = 0
    private val decodeStride = 3 // decode every third frame; the preview stays smooth

    /** Pure state machine; the guarantees live there and are unit-tested. */
    internal val lifecycle = `in`.evorez.vault.core.qr.CameraLifecycle()

    /** Called on the UI thread with the first decoded text. */
    var onResult: ((String) -> Unit)? = null
    var onError: ((String) -> Unit)? = null

    init {
        preview.holder.addCallback(this)
    }

    /** Opens the camera. Called only from the explicit "Start camera" tap. */
    fun start() {
        if (!lifecycle.start()) return
        openCamera()
    }

    fun stop() {
        lifecycle.stop()
        preview.holder.removeCallback(this)
        release()
    }

    private fun release() {
        val c = camera ?: return
        camera = null
        runCatching { c.setPreviewCallback(null) }
        runCatching { c.stopPreview() }
        runCatching { c.release() }
    }

    private fun openCamera() {
        val c = try {
            Camera.open()
        } catch (t: Throwable) {
            onError?.invoke("Camera is not available on this device")
            lifecycle.onOpenFailed()
            return
        }
        camera = c
        runCatching {
            val params = c.parameters
            val size = params.supportedPreviewSizes
                ?.filter { it.width <= 1280 && it.height <= 720 }
                ?.minByOrNull { it.width * it.height }
                ?: params.supportedPreviewSizes?.firstOrNull()
            if (size != null) params.setPreviewSize(size.width, size.height)
            params.previewFormat = ImageFormat.NV21
            params.focusMode = params.supportedFocusModes
                ?.firstOrNull { it == Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE }
                ?: params.supportedFocusModes?.firstOrNull()
            c.parameters = params
            c.setPreviewDisplay(preview.holder)
            c.setPreviewCallback(this)
            c.startPreview()
            // The view callback keeps the preview upright regardless of sensor orientation.
            c.setDisplayOrientation(90)
            lifecycle.onOpened()
        }.onFailure {
            onError?.invoke("Could not start the camera preview")
            release()
            lifecycle.onOpenFailed()
        }
    }

    // --------------------------------------------------------- SurfaceHolder

    override fun surfaceCreated(holder: SurfaceHolder) {
        if (lifecycle.onSurfaceCreated()) openCamera()
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        lifecycle.onSurfaceDestroyed()
        release()
    }

    // ------------------------------------------------------------- frames

    override fun onPreviewFrame(data: ByteArray?, camera: Camera?) {
        if (data == null) return
        if (!lifecycle.shouldDecodeFrame()) return
        frameCount++
        if (frameCount % decodeStride != 0) return
        val size = camera?.parameters?.previewSize ?: return
        val w = size.width
        val h = size.height
        if (data.size < w * h) return
        // NV21: the first w*h bytes are the Y (luminance) plane, which is all
        // the decoder needs.
        val gray = IntArray(w * h)
        for (i in 0 until w * h) gray[i] = data[i].toInt() and 0xFF
        val text = try {
            QrDecodeEngine.decode(gray, w, h)
        } catch (t: Throwable) {
            null
        } ?: return
        // Deliver exactly once, then stop.
        if (!lifecycle.onCodeDecoded()) return
        activity.runOnUiThread {
            stop()
            onResult?.invoke(text)
        }
    }
}

/**
 * The scan screen. It shows a preview surface and one explicit "Start camera"
 * button; nothing captures until that button is pressed.
 */
fun VaultApp.showQrScan(frame: FrameLayout, hint: String = "Point the camera at the otpauth QR code") {
    if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
        // Ask at the moment of use, never at launch. The result comes back
        // through onRequestPermissionsResult and re-renders this screen.
        pendingQrScanHint = hint
        requestPermissions(arrayOf(Manifest.permission.CAMERA), REQUEST_PERMISSION_CAMERA)
        return
    }
    val app = this
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(Ui.Colors.background)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "Scan QR"))
    col.addView(spacer(6f))
    col.addView(Text.title(this, "Camera scan", 22f))
    col.addView(spacer(4f))
    col.addView(Text.body(this, hint, 12.5f, Ui.Colors.textTertiary))
    col.addView(spacer(14f))

    val preview = SurfaceView(this).also {
        it.layoutParams = LinearLayout.LayoutParams(-1, Ui.dp(this, 320f))
    }
    col.addView(preview)
    col.addView(spacer(12f))

    val controller = QrScannerController(app as MainActivity, preview)
    val status = Text.body(this, "Camera is off until you start it.", 12.5f, Ui.Colors.textTertiary)
    col.addView(status)
    col.addView(spacer(12f))

    val startButton = primaryButton("Start camera") {
        status.text = "Looking for a QR code…"
        controller.start()
    }
    col.addView(startButton)
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") {
        controller.stop()
        goHome(1)
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })

    controller.onError = { message ->
        status.text = message
    }
    controller.onResult = { text ->
        status.text = "Found a code."
        onQrScanned(text)
    }
    // Stop the camera when the user leaves this screen by any route.
    onScreenLeave = {
        controller.lifecycle.onLeaveScreen()
        controller.stop()
    }
}

/**
 * Decodes a QR code from a picked image. The bitmap is scaled down to a sane
 * working size, converted to luminance once, and handed to [QrDecoder]. Returns
 * null when the image holds no readable QR code.
 */
fun VaultApp.decodeQrFromImage(uri: android.net.Uri): String? {
    val bitmap = try {
        val opts = android.graphics.BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        contentResolver.openInputStream(uri)?.use { android.graphics.BitmapFactory.decodeStream(it, null, opts) }
        if (opts.outWidth <= 0 || opts.outHeight <= 0) return null
        var sample = 1
        while (opts.outWidth / sample > 1600 || opts.outHeight / sample > 1600) sample *= 2
        val decodeOpts = android.graphics.BitmapFactory.Options().apply { inSampleSize = sample }
        contentResolver.openInputStream(uri)?.use {
            android.graphics.BitmapFactory.decodeStream(it, null, decodeOpts)
        }
    } catch (t: Throwable) {
        null
    } ?: return null
    return try {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        val gray = IntArray(w * h)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            gray[i] = (r * 299 + g * 587 + b * 114) / 1000
        }
        QrDecodeEngine.decode(gray, w, h)
    } catch (t: Throwable) {
        null
    } finally {
        bitmap.recycle()
    }
}

/** Pending state for the QR flows (process-global, cleared on lock). */
var pendingQrUri: String? = null
var pendingQrScanHint: String = ""
var authenticatorTargetGroup: String? = null
const val REQUEST_PERMISSION_CAMERA = 4601

/** Routes decoded QR content to the right flow. */
fun VaultApp.onQrScanned(text: String) {
    val trimmed = text.trim()
    if (trimmed.startsWith("otpauth://", ignoreCase = true)) {
        pendingQrUri = trimmed
        render { showQrConfirm(it) }
    } else {
        toast("That QR code is not an authenticator URI")
        render { showAuthenticator(it) }
    }
}

/** Confirmation screen: show what was decoded and require an explicit add. */
fun VaultApp.showQrConfirm(frame: FrameLayout) {
    val app = this
    val uri = pendingQrUri ?: run { render { showAuthenticator(it) }; return }
    val parsed = runCatching {
        `in`.evorez.vault.core.otp.AuthenticatorOps.entryFromUri(uri)
    }.getOrNull()
    val scroll = android.widget.ScrollView(this).apply {
        isFillViewport = true
        setBackgroundColor(Ui.Colors.background)
    }
    frame.addView(scroll)
    val col = column()
    scroll.addView(col)

    col.addView(Text.label(this, "Add authenticator entry"))
    col.addView(spacer(8f))
    if (parsed == null) {
        col.addView(Text.title(this, "This QR code could not be read", 20f))
        col.addView(spacer(8f))
        col.addView(Text.body(this, "It does not look like a valid otpauth:// URI, so nothing was added.", 13f, Ui.Colors.danger))
        col.addView(spacer(12f))
        col.addView(secondaryButton("Back") {
            pendingQrUri = null
            render { showAuthenticator(it) }
        }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
        return
    }
    val item = parsed.item
    col.addView(card(LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        addView(Text.title(app, app_title(parsed.label, parsed.issuer), 17f))
        addView(spacer(6f))
        addView(Text.body(app,
            "Issuer: ${item.issuer.ifEmpty { "none" }}\nType: ${item.kind.uppercase()}\nDigits: ${item.digits}\nPeriod: ${item.period} s\nAlgorithm: ${item.algorithm.wire}",
            13f))
    }))
    col.addView(spacer(14f))
    col.addView(primaryButton("Add this entry") {
        val groupId = authenticatorTargetGroup
        var updated = vault ?: return@primaryButton
        val toAdd = item.copy(groupId = groupId)
        updated = updated.copy(items = updated.items + toAdd)
        this.vault = updated
        if (saveVault()) {
            record(`in`.evorez.vault.core.audit.AuditLog.Event.ITEM_CREATED, toAdd.title, "authenticator (QR)")
            pendingQrUri = null
            authenticatorTargetGroup = null
            toast("Entry added")
            render { showAuthenticator(it) }
        } else {
            toast("Could not save")
        }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
    col.addView(spacer(10f))
    col.addView(secondaryButton("Cancel") {
        pendingQrUri = null
        render { showAuthenticator(it) }
    }.also { it.layoutParams = LinearLayout.LayoutParams(-1, -2) })
}

private fun app_title(label: String, issuer: String): String =
    if (issuer.isNotEmpty() && !label.startsWith(issuer)) "$issuer · $label" else label
