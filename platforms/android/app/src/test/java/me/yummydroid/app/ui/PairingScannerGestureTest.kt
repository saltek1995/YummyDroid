package me.yummydroid.app.ui

import android.Manifest
import android.app.Activity
import android.content.DialogInterface
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.InputDevice
import android.view.MotionEvent
import android.view.ViewConfiguration
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.CameraPreview
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ScanOptions
import com.journeyapps.barcodescanner.camera.CameraParametersCallback
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowAlertDialog
import org.robolectric.shadows.ShadowCamera
import org.robolectric.shadows.ShadowViewGroup

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [35], application = ComposeTestApplication::class, qualifiers = "w360dp-h800dp-mdpi",
    shadows = [PairingScannerGestureTest.Preview::class, PairingScannerGestureTest.ZoomParameters::class],
)
class PairingScannerGestureTest {
    @Test fun pinchWaitsForSlopAndOnlyQueuesTheLatestZoomWhileTheCameraIsBusy() {
        scanner().use { controller ->
            val activity = controller.get()
            val preview = activity.preview()
            preview.start()
            val fingers = Fingers(activity)
            fingers.down(10)
            fingers.move(11)
            assertEquals(0, preview.queued)
            fingers.move(20)
            fingers.move(25)
            fingers.move(30)
            assertEquals(1, preview.queued)
            assertEquals(2, preview.complete())
            assertEquals(1, preview.queued)
            assertEquals(4, preview.complete())
            assertEquals(0, preview.queued)

            // Keep both fingers down all the way to the minimum span.
            fingers.move(1)
            assertEquals(0, preview.complete())
            fingers.up(1)
            assertEquals(0, preview.queued)
        }
    }

    @Test fun cancellationAndExtraPointersDiscardThePreviousPinchBaseline() {
        scanner().use { controller ->
            val activity = controller.get()
            val preview = activity.preview()
            preview.start()
            val fingers = Fingers(activity)
            fingers.down(8)
            fingers.move(16)
            assertEquals(2, preview.complete())
            fingers.cancel()
            fingers.move(8)
            assertEquals(0, preview.queued)
            fingers.move(12)
            assertEquals(4, preview.complete())
            fingers.thirdFinger()
            fingers.move(6)
            assertEquals(0, preview.queued)
            fingers.move(3)
            assertEquals(1, preview.complete())
            fingers.up(3)
        }
    }

    @Test fun stoppedPreviewRejectsLateMetadataAndOldCameraCloseDoesNotClearANewPreview() {
        scanner().use { controller ->
            val activity = controller.get()
            val preview = activity.preview()
            val fingers = Fingers(activity)
            preview.notifyListeners { previewStarted() }
            preview.complete(idle = false)
            preview.notifyListeners { previewStopped() }
            shadowOf(Looper.getMainLooper()).idle()
            fingers.down(8)
            fingers.move(16)
            fingers.up(16)
            assertEquals(0, preview.queued)

            preview.start()
            preview.notifyListeners { cameraClosed() }
            fingers.down(8)
            fingers.move(16)
            assertEquals(2, preview.complete())
            fingers.up(16)
        }
    }

    @Test fun recreationRestoresThePercentageOnADifferentZoomTable() {
        val saved = Bundle()
        scanner().use { controller ->
            val activity = controller.get()
            val preview = activity.preview()
            preview.start()
            Fingers(activity).apply {
                down(8)
                move(16)
                up(16)
            }
            assertEquals(2, preview.complete())
            controller.saveInstanceState(saved)
        }
        scanner(saved).use { controller ->
            val preview = controller.get().preview()
            preview.zoom.levels = listOf(100, 130, 175, 200, 300)
            preview.start()
            assertEquals(3, preview.complete())
            assertEquals(0, preview.queued)
        }
    }

    @Test fun cameraFailureDiscardsThePendingPinchAndCancelsAfterDismissal() {
        scanner().use { controller ->
            val activity = controller.get()
            val preview = activity.preview()
            preview.start()
            val fingers = Fingers(activity)
            fingers.down(8)
            fingers.move(16)
            fingers.move(24)
            assertEquals(1, preview.queued)
            preview.zoom.supported = false
            preview.notifyListeners { cameraError(IllegalStateException("Preview stopped")) }
            assertEquals(0, preview.complete())
            fingers.move(8)
            assertEquals(0, preview.queued)
            val alert = checkNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(alert.isShowing)
            alert.cancel()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            assertEquals(Activity.RESULT_CANCELED, shadowOf(activity).resultCode)
            assertNull(shadowOf(activity).resultIntent)
        }
    }

    @Test fun unsupportedOrBrokenVendorZoomLeavesTheScannerUsable() {
        scanner().use { controller ->
            val activity = controller.get()
            val preview = activity.preview()
            val fingers = Fingers(activity)
            preview.zoom.supported = false
            preview.start()
            fingers.down(8)
            fingers.move(16)
            fingers.up(16)
            assertEquals(0, preview.queued)
            preview.notifyListeners { previewStopped() }
            preview.zoom.supported = true
            preview.zoom.levels = null
            preview.start()
            fingers.down(8)
            fingers.move(24)
            fingers.up(24)
            assertEquals(0, preview.queued)
            assertFalse(activity.isFinishing)
            preview.zoom.levels = listOf(100, 150, 200, 250, 300)
            preview.start()
            fingers.down(8)
            fingers.move(16)
            assertEquals(2, preview.complete())
        }
    }

    @Test fun promptReservesTheCutoutAndNavigationInsetsEvenWhenBarsAreHidden() {
        scanner().use { controller ->
            val activity = controller.get()
            activity.onWindowFocusChanged(false)
            activity.onWindowFocusChanged(true)
            val prompt = activity.scannerView().statusView
            val insets = WindowInsetsCompat.Builder()
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, 10, 24))
                .setInsetsIgnoringVisibility(WindowInsetsCompat.Type.displayCutout(), Insets.of(21, 12, 0, 0))
                .setVisible(WindowInsetsCompat.Type.navigationBars(), false)
                .build()
            ViewCompat.dispatchApplyWindowInsets(prompt, insets)
            assertEquals(Gravity.CENTER, prompt.gravity)
            assertEquals(37, prompt.paddingLeft)
            assertEquals(0, prompt.paddingTop)
            assertEquals(26, prompt.paddingRight)
            assertEquals(40, prompt.paddingBottom)
        }
    }

    @Test fun deniedCameraPermissionReturnsACancelledScanWithoutPreviewOrPayload() {
        scanner().use { controller ->
            val activity = controller.get()
            val result = shadowOf(activity)
            val request = checkNotNull(result.lastRequestedPermission)
            assertEquals(listOf(Manifest.permission.CAMERA), request.requestedPermissions.toList())
            activity.onRequestPermissionsResult(
                request.requestCode, request.requestedPermissions, intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            val alert = checkNotNull(ShadowAlertDialog.getLatestAlertDialog())
            assertTrue(alert.isShowing)
            alert.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            assertEquals(Activity.RESULT_CANCELED, result.resultCode)
            assertTrue(result.resultIntent.getBooleanExtra(Intents.Scan.MISSING_CAMERA_PERMISSION, false))
            assertNull(result.resultIntent.getStringExtra(Intents.Scan.RESULT))
            assertEquals(0, activity.preview().queued)
        }
    }

    @Test fun timeoutCancelsTheScanWithoutReturningAPayload() {
        scanner(timeout = 1_000L).use { controller ->
            val activity = controller.get()
            assertFalse(activity.isFinishing)
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
            val result = shadowOf(activity)
            assertTrue(activity.isFinishing)
            assertEquals(Activity.RESULT_CANCELED, result.resultCode)
            assertTrue(result.resultIntent.getBooleanExtra(Intents.Scan.TIMEOUT, false))
            assertNull(result.resultIntent.getStringExtra(Intents.Scan.RESULT))
        }
    }

    private fun scanner(saved: Bundle? = null, timeout: Long = 60_000L) = RuntimeEnvironment.getApplication().let { app ->
        shadowOf(app).denyPermissions(Manifest.permission.CAMERA)
        val intent = ScanOptions()
            .setCaptureActivity(PairingScannerActivity::class.java)
            .setDesiredBarcodeFormats(ScanOptions.QR_CODE)
            .setPrompt("Scan QR")
            .setOrientationLocked(false)
            .setTimeout(timeout)
            .setBeepEnabled(false)
            .setBarcodeImageEnabled(false)
            .createScanIntent(app)
        Robolectric.buildActivity(PairingScannerActivity::class.java, intent)
            .create(saved).start().resume().visible()
    }

    private fun PairingScannerActivity.scannerView() =
        findViewById<DecoratedBarcodeView>(com.google.zxing.client.android.R.id.zxing_barcode_scanner)

    private fun PairingScannerActivity.preview() = Shadow.extract<Preview>(scannerView().barcodeView)

    // Simulate only ZXing's public preview events and camera queue. The real activity
    // registers its listeners, handles gestures and posts callbacks to its attached view.
    @Implements(value = CameraPreview::class, isInAndroidSdk = false)
    class Preview : ShadowViewGroup() {
        private val listeners = mutableListOf<CameraPreview.StateListener>()
        private val requests = ArrayDeque<CameraParametersCallback>()
        private val lens = Lens()
        val zoom = Shadow.extract<ZoomParameters>(lens.settings)
        val queued get() = requests.size

        @Implementation
        fun addStateListener(listener: CameraPreview.StateListener) {
            listeners.add(listener)
        }

        @Implementation
        fun changeCameraParameters(callback: CameraParametersCallback) {
            requests.addLast(callback)
        }

        fun notifyListeners(event: CameraPreview.StateListener.() -> Unit) = listeners.forEach(event)

        fun start() {
            notifyListeners { previewSized() }
            notifyListeners { previewStarted() }
            assertEquals(1, queued)
            complete()
        }

        fun complete(idle: Boolean = true): Int {
            requests.removeFirst().changeCameraParameters(lens.settings)
            if (idle) shadowOf(Looper.getMainLooper()).idle()
            return zoom.index
        }

        // Robolectric's in-memory camera parameters require no device or Camera.open().
        private class Lens : ShadowCamera() {
            val settings = getParameters()
        }
    }

    @Implements(className = "android.hardware.Camera\$Parameters")
    class ZoomParameters : ShadowCamera.ShadowParameters() {
        var supported = true
        var levels: List<Int>? = listOf(100, 150, 200, 250, 300)
        var index = 0

        @Implementation fun isZoomSupported() = supported
        @Implementation fun getZoomRatios() = checkNotNull(levels) { "Invalid camera zoom table" }
        @Implementation fun getMaxZoom() = 4
        @Implementation fun getZoom() = index

        @Implementation fun setZoom(value: Int) {
            index = value
        }
    }

    private class Fingers(private val activity: PairingScannerActivity) {
        private val slop = ViewConfiguration.get(activity).scaledTouchSlop.toFloat()
        private val downTime = SystemClock.uptimeMillis()
        private val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT

        fun down(span: Int) {
            dispatch(MotionEvent.ACTION_DOWN, span, 1)
            dispatch(MotionEvent.ACTION_POINTER_DOWN or second, span, 2)
        }

        fun move(span: Int) = dispatch(MotionEvent.ACTION_MOVE, span, 2)

        fun cancel() = dispatch(MotionEvent.ACTION_CANCEL, 0, 2)

        fun thirdFinger() {
            val third = 2 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            dispatch(MotionEvent.ACTION_POINTER_DOWN or third, 6, 3)
            dispatch(MotionEvent.ACTION_POINTER_UP or third, 6, 3)
        }

        fun up(span: Int) {
            dispatch(MotionEvent.ACTION_POINTER_UP or second, span, 2)
            dispatch(MotionEvent.ACTION_UP, span, 1)
        }

        private fun dispatch(action: Int, span: Int, count: Int) {
            val pointers = Array(count) { index ->
                MotionEvent.PointerProperties().apply {
                    id = index
                    toolType = MotionEvent.TOOL_TYPE_FINGER
                }
            }
            val coordinates = Array(count) { index ->
                MotionEvent.PointerCoords().apply {
                    x = 20f + index * slop * span
                    y = 100f
                    pressure = 1f
                    size = 1f
                }
            }
            val event = MotionEvent.obtain(
                downTime, SystemClock.uptimeMillis(), action, count, pointers, coordinates,
                0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
            )
            try {
                assertTrue(activity.onTouchEvent(event))
            } finally {
                event.recycle()
            }
        }
    }
}
