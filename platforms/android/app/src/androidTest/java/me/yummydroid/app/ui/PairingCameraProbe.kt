package me.yummydroid.app.ui

import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BarcodeFormat
import com.google.zxing.client.android.Intents
import com.journeyapps.barcodescanner.DecoratedBarcodeView
import com.journeyapps.barcodescanner.ScanOptions
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Device probe for the real ZXing camera path. Run only on the temporary synthetic-camera AVD:
 * `-e runQrCamera true`. It intentionally uses no scanner controls or app test hooks.
 */
@RunWith(AndroidJUnit4::class)
class PairingCameraProbe {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val arguments get() = InstrumentationRegistry.getArguments()

    @Test
    fun pinchZoomChangesCameraParametersRestoresAfterRecreateAndCancelsWithBack() {
        assumeTrue(arguments.getString("runQrCamera") == "true")

        ActivityScenario.launchActivityForResult<PairingScannerActivity>(scanIntent()).use { scenario ->
            val initial = awaitZoom(scenario) { it >= 100 }
            assertEquals("Synthetic camera must begin unzoomed", 100, initial)
            capture("before")

            pinch(scenario, startHalfSpan = 180f, endHalfSpan = 450f)
            val zoomed = awaitZoom(scenario) { it in 240..260 }
            capture("zoomed")

            scenario.recreate()
            awaitZoom(scenario) { it == zoomed }

            pinch(scenario, startHalfSpan = 465f, endHalfSpan = 110f)
            assertEquals("Pinch-in must return the camera to its original scale", initial, awaitZoom(scenario) { it == initial })

            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            assertEquals(Activity.RESULT_CANCELED, scenario.result.resultCode)
        }
    }

    @Test
    fun returnsPayloadFromSyntheticCamera() {
        val expected = arguments.getString("qrFixture")
        assumeTrue(!expected.isNullOrBlank())
        ActivityScenario.launchActivityForResult<PairingScannerActivity>(scanIntent()).use { scenario ->
            val result = scenario.result
            assertEquals(Activity.RESULT_OK, result.resultCode)
            assertEquals(expected, result.resultData?.getStringExtra(Intents.Scan.RESULT))
        }
    }

    private fun scanIntent(): Intent = ScanOptions()
        .setCaptureActivity(PairingScannerActivity::class.java)
        .setDesiredBarcodeFormats(BarcodeFormat.QR_CODE.name)
        .setOrientationLocked(false)
        .setPrompt(instrumentation.targetContext.getString(me.yummydroid.app.R.string.tv_pairing_scan_prompt))
        .setTimeout(25_000L)
        .setBeepEnabled(false)
        .setBarcodeImageEnabled(false)
        .createScanIntent(instrumentation.targetContext)

    private fun awaitZoom(scenario: ActivityScenario<PairingScannerActivity>, predicate: (Int) -> Boolean): Int {
        val deadline = SystemClock.uptimeMillis() + CAMERA_TIMEOUT_MS
        var last = Int.MIN_VALUE
        while (SystemClock.uptimeMillis() < deadline) {
            last = actualZoom(scenario)
            if (predicate(last)) return last
            Thread.sleep(POLL_MS)
        }
        throw AssertionError("Timed out waiting for camera zoom; last actual value was $last")
    }

    @Suppress("DEPRECATION") // ZXing 4.3 exposes Camera.Parameters on its camera queue.
    private fun actualZoom(scenario: ActivityScenario<PairingScannerActivity>): Int {
        val result = AtomicInteger(Int.MIN_VALUE)
        val ready = CountDownLatch(1)
        scenario.onActivity { activity ->
            val scanner = activity.scanner()
            if (!scanner.barcodeView.isPreviewActive) return@onActivity
            scanner.changeCameraParameters { parameters ->
                result.set(if (parameters.isZoomSupported) parameters.zoomRatios[parameters.zoom] else -1)
                ready.countDown()
                parameters
            }
        }
        ready.await(300, TimeUnit.MILLISECONDS)
        return result.get()
    }

    private fun PairingScannerActivity.scanner() =
        findViewById<DecoratedBarcodeView>(com.google.zxing.client.android.R.id.zxing_barcode_scanner)

    private fun pinch(scenario: ActivityScenario<PairingScannerActivity>, startHalfSpan: Float, endHalfSpan: Float) {
        scenario.onActivity { activity ->
            val scanner = activity.scanner()
            val centerX = scanner.width / 2f
            val centerY = scanner.height / 2f
            check(centerX > maxOf(startHalfSpan, endHalfSpan) && centerY > 0) { "Scanner is not laid out for pinch" }
            val downTime = SystemClock.uptimeMillis()
            fun dispatch(action: Int, span: Float) {
                val count = if (action == MotionEvent.ACTION_DOWN || action == MotionEvent.ACTION_UP) 1 else 2
                val properties = Array(count) { index ->
                    MotionEvent.PointerProperties().apply {
                        id = index
                        toolType = MotionEvent.TOOL_TYPE_FINGER
                    }
                }
                val coords = Array(count) { index ->
                    MotionEvent.PointerCoords().apply {
                        x = centerX + if (index == 0) -span else span
                        y = centerY
                        pressure = 1f
                        size = 1f
                    }
                }
                val event = MotionEvent.obtain(
                    downTime, SystemClock.uptimeMillis(), action, count, properties, coords,
                    0, 0, 1f, 1f, 0, 0, InputDevice.SOURCE_TOUCHSCREEN, 0,
                )
                try {
                    activity.dispatchTouchEvent(event)
                } finally {
                    event.recycle()
                }
            }

            val second = 1 shl MotionEvent.ACTION_POINTER_INDEX_SHIFT
            dispatch(MotionEvent.ACTION_DOWN, startHalfSpan)
            dispatch(MotionEvent.ACTION_POINTER_DOWN or second, startHalfSpan)
            repeat(12) { index ->
                dispatch(MotionEvent.ACTION_MOVE, startHalfSpan + (endHalfSpan - startHalfSpan) * (index + 1) / 12f)
            }
            dispatch(MotionEvent.ACTION_POINTER_UP or second, endHalfSpan)
            dispatch(MotionEvent.ACTION_UP, endHalfSpan)
        }
    }

    private fun capture(name: String) {
        if (arguments.getString("captureZoom") != "true") return
        SystemClock.sleep(500)
        val image = requireNotNull(instrumentation.uiAutomation.takeScreenshot())
        val directory = requireNotNull(instrumentation.targetContext.getExternalFilesDir(null))
        FileOutputStream(File(directory, "pairing-camera-$name.png")).use {
            image.compress(Bitmap.CompressFormat.PNG, 100, it)
        }
        image.recycle()
    }

    private companion object {
        const val CAMERA_TIMEOUT_MS = 10_000L
        const val POLL_MS = 100L
    }
}
