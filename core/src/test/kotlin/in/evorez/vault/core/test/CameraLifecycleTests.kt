package `in`.evorez.vault.core.test

import `in`.evorez.vault.core.qr.CameraLifecycle

/**
 * Camera lifecycle guarantees for the QR scanner.
 *
 * These pin the "camera is never left running" rules: it opens only on an
 * explicit start, a code is delivered exactly once, and every exit path
 * (stop, leave screen, surface destroyed) ends capture.
 */
object CameraLifecycleTests {

    fun register() {

        Check.test("camera opens only on an explicit start, never by itself") {
            val lc = CameraLifecycle()
            Check.eq(CameraLifecycle.State.IDLE, lc.state)
            Check.truth(!lc.shouldDecodeFrame(), "no frames before start")
            Check.eq(CameraLifecycle.State.REQUESTED, { lc.start(); lc.state }())
            Check.truth(lc.start() == false, "a second start while running is ignored")
            lc.onOpened()
            Check.eq(CameraLifecycle.State.RUNNING, lc.state)
            Check.truth(lc.shouldDecodeFrame())
        }

        Check.test("a decoded code is delivered exactly once") {
            val lc = CameraLifecycle()
            lc.start(); lc.onOpened()
            Check.truth(lc.onCodeDecoded(), "first delivery succeeds")
            Check.truth(!lc.onCodeDecoded(), "second delivery is refused")
            Check.truth(!lc.shouldDecodeFrame(), "no frames after delivery")
            Check.eq(CameraLifecycle.State.STOPPED, lc.state)
            Check.truth(!lc.start(), "cannot restart after delivery")
        }

        Check.test("leaving the screen ends capture and blocks frames") {
            val lc = CameraLifecycle()
            lc.start(); lc.onOpened()
            lc.onLeaveScreen()
            Check.eq(CameraLifecycle.State.STOPPED, lc.state)
            Check.truth(lc.leftScreen)
            Check.truth(!lc.shouldDecodeFrame())
            Check.truth(!lc.start(), "cannot start after leaving")
        }

        Check.test("destroying the surface and open failures both stop capture") {
            val lc = CameraLifecycle()
            lc.start(); lc.onOpened()
            lc.onSurfaceDestroyed()
            Check.eq(CameraLifecycle.State.STOPPED, lc.state)
            Check.truth(!lc.shouldDecodeFrame())

            val lc2 = CameraLifecycle()
            lc2.start()
            lc2.onOpenFailed()
            Check.eq(CameraLifecycle.State.STOPPED, lc2.state)
            Check.truth(!lc2.shouldDecodeFrame())
        }

        Check.test("recreating the surface only resumes a pending start") {
            val lc = CameraLifecycle()
            Check.truth(!lc.onSurfaceCreated(), "no resume without a start request")
            lc.start()
            Check.truth(lc.onSurfaceCreated(), "a requested start resumes on surfaceCreated")
            lc.onOpened()
            lc.stop()
            Check.truth(!lc.onSurfaceCreated(), "a stopped scanner does not resume")
        }

        Check.test("a stop is final for the current scan") {
            val lc = CameraLifecycle()
            lc.start(); lc.onOpened()
            lc.stop()
            Check.eq(CameraLifecycle.State.STOPPED, lc.state)
            Check.truth(!lc.shouldDecodeFrame())
            Check.truth(!lc.onCodeDecoded(), "a code after stop is not accepted")
        }
    }
}
