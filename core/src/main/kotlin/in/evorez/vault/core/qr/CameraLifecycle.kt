package `in`.evorez.vault.core.qr

/**
 * Pure state machine for the camera QR scanner lifecycle.
 *
 * Keeping this out of the Android class makes the "camera is never left
 * running" guarantees testable on a plain JVM. The controller in
 * `ui/ScreensQrScan.kt` mirrors every state transition into real
 * `Camera.open` / `release` calls.
 *
 * Rules:
 *  - The camera is opened only from [start] (the explicit "Start camera" tap),
 *    never from a lifecycle callback on its own.
 *  - A result stops capture immediately and can only be delivered once.
 *  - Any stop/background/leave ends capture; `surfaceDestroyed` releases the
 *    hardware even if the state machine thought it was running.
 */
class CameraLifecycle {

    enum class State { IDLE, REQUESTED, RUNNING, STOPPED }

    var state: State = State.IDLE
        private set

    /** True while the hardware preview is open and frames may be delivered. */
    val isRunning: Boolean get() = state == State.RUNNING

    /** Set once a code has been delivered; further frames are ignored. */
    var delivered: Boolean = false
        private set

    /** Set when the screen is left (navigated away from or backgrounded). */
    var leftScreen: Boolean = false
        private set

    /**
     * The user tapped "Start camera".
     * Returns true when the controller should open the camera now. A scoped
     * lifecycle is single-use: once a code has been delivered, or the screen
     * has been left, the controller must not open the camera again.
     */
    fun start(): Boolean {
        if (delivered) return false
        if (leftScreen) return false
        if (state == State.RUNNING) return false
        if (state == State.REQUESTED) return false
        state = State.REQUESTED
        return true
    }

    /** The camera was opened successfully and the preview is running. */
    fun onOpened() {
        if (state == State.REQUESTED) state = State.RUNNING
    }

    /** Opening failed (no camera, security error): back to stopped. */
    fun onOpenFailed() {
        state = State.STOPPED
    }

    /** A frame may be decoded only while running and before delivery/leave. */
    fun shouldDecodeFrame(): Boolean = state == State.RUNNING && !delivered && !leftScreen

    /**
     * A code was decoded. Returns true exactly once, for the first code; the
     * caller must then stop the camera.
     */
    fun onCodeDecoded(): Boolean {
        if (delivered) return false
        if (state != State.RUNNING) return false
        delivered = true
        state = State.STOPPED
        return true
    }

    /** Any stop: result found, user pressed cancel, or error. */
    fun stop() {
        state = State.STOPPED
    }

    /** The screen is being left or the app went to the background. */
    fun onLeaveScreen() {
        leftScreen = true
        state = State.STOPPED
    }

    /** The preview surface was destroyed: the hardware must be released. */
    fun onSurfaceDestroyed() {
        state = State.STOPPED
    }

    /**
     * The preview surface became available again. Only resumes capture if the
     * user had already asked to start and no code has been delivered.
     */
    fun onSurfaceCreated(): Boolean = state == State.REQUESTED
}
