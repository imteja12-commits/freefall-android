/*
 * Copyright (c) 2026 Freefall contributors
 * Copyright (c) 2026 Freefall Android contributors
 * Licensed under the MIT License. See LICENSE in the project root.
 */

package com.freefall.android.device

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.view.Display
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.coroutines.resume
import kotlin.math.roundToInt

const val SCREENSHOT_LONG_EDGE_PX = 720
const val SCREENSHOT_ZOOM_LONG_EDGE_PX = 1080
const val SCREENSHOT_JPEG_QUALITY = 65

data class CapturedFrame(
    val jpegBytes: ByteArray,
    val width: Int,
    val height: Int,
    val timestampMs: Long,
    val seq: Long,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CapturedFrame) return false
        return seq == other.seq && timestampMs == other.timestampMs && width == other.width && height == other.height
    }

    override fun hashCode(): Int = seq.hashCode()
}

enum class ScreenshotErrorKind {
    SERVICE_NOT_CONNECTED,
    RATE_LIMITED,
    SECURE_WINDOW,
    UNAVAILABLE,
}

sealed interface ScreenshotOutcome {
    data class Success(val frame: CapturedFrame) : ScreenshotOutcome
    data class Failure(val kind: ScreenshotErrorKind, val message: String) : ScreenshotOutcome
}

object BitmapScaler {
    fun computeScaledDimensions(srcWidth: Int, srcHeight: Int, maxLongEdge: Int): Pair<Int, Int> {
        if (srcWidth <= 0 || srcHeight <= 0 || maxLongEdge <= 0) return 1 to 1
        val longEdge = maxOf(srcWidth, srcHeight)
        if (longEdge <= maxLongEdge) return srcWidth to srcHeight
        val scale = maxLongEdge.toDouble() / longEdge.toDouble()
        val dstW = (srcWidth * scale).roundToInt().coerceAtLeast(1)
        val dstH = (srcHeight * scale).roundToInt().coerceAtLeast(1)
        return dstW to dstH
    }
}

/**
 * Captures at most one JPEG screenshot on demand via AccessibilityService.takeScreenshot (API 30+),
 * scaling to 720 px (1080 px for zoom), compressing at JPEG 65, and immediately recycling buffers.
 */
class ScreenshotHelper(
    private val bgExecutor: Executor,
) {
    private val seqGen = AtomicLong(0)
    private val latestFrame = AtomicReference<CapturedFrame?>(null)

    fun latestOrNull(): CapturedFrame? = latestFrame.get()

    fun clearCache() {
        latestFrame.set(null)
    }

    suspend fun capture(
        service: AccessibilityService?,
        zoom: Boolean = false,
        beforeCapture: (suspend () -> Unit)? = null,
        afterCapture: (() -> Unit)? = null,
    ): ScreenshotOutcome {
        if (service == null) {
            return ScreenshotOutcome.Failure(
                ScreenshotErrorKind.SERVICE_NOT_CONNECTED,
                "Accessibility service is not connected.",
            )
        }
        val targetLongEdge = if (zoom) SCREENSHOT_ZOOM_LONG_EDGE_PX else SCREENSHOT_LONG_EDGE_PX

        try {
            if (beforeCapture != null) {
                beforeCapture()
                // Wait one short display frame (~32 ms) so overlay dismissal is composited before capture
                delay(32)
            }
            val outcome = takeScreenshotOnce(service, targetLongEdge)
            if (outcome is ScreenshotOutcome.Success) {
                latestFrame.set(outcome.frame)
            }
            return outcome
        } finally {
            afterCapture?.invoke()
        }
    }

    private suspend fun takeScreenshotOnce(
        service: AccessibilityService,
        targetLongEdge: Int,
    ): ScreenshotOutcome = suspendCancellableCoroutine { cont ->
        service.takeScreenshot(
            Display.DEFAULT_DISPLAY,
            bgExecutor,
            object : AccessibilityService.TakeScreenshotCallback {
                override fun onSuccess(screenshot: AccessibilityService.ScreenshotResult) {
                    val outcome = processScreenshotResult(screenshot, targetLongEdge)
                    if (cont.isActive) cont.resume(outcome)
                }

                override fun onFailure(errorCode: Int) {
                    val outcome = when (errorCode) {
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> ScreenshotOutcome.Failure(
                            ScreenshotErrorKind.SECURE_WINDOW,
                            "This screen blocks screenshots (secure or banking window).",
                        )
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> ScreenshotOutcome.Failure(
                            ScreenshotErrorKind.RATE_LIMITED,
                            "Screenshot requested too soon; waiting for Android rate limit.",
                        )
                        AccessibilityService.ERROR_TAKE_SCREENSHOT_NO_ACCESSIBILITY_ACCESS -> ScreenshotOutcome.Failure(
                            ScreenshotErrorKind.SERVICE_NOT_CONNECTED,
                            "Accessibility screenshot access was revoked.",
                        )
                        else -> ScreenshotOutcome.Failure(
                            ScreenshotErrorKind.UNAVAILABLE,
                            "Could not capture screenshot (error $errorCode).",
                        )
                    }
                    if (cont.isActive) cont.resume(outcome)
                }
            },
        )
    }

    private fun processScreenshotResult(
        result: AccessibilityService.ScreenshotResult,
        targetLongEdge: Int,
    ): ScreenshotOutcome {
        val hwBuffer = result.hardwareBuffer
        var hwBitmap: Bitmap? = null
        var swBitmap: Bitmap? = null
        var scaledBitmap: Bitmap? = null
        return try {
            hwBitmap = Bitmap.wrapHardwareBuffer(hwBuffer, result.colorSpace)
                ?: return ScreenshotOutcome.Failure(ScreenshotErrorKind.UNAVAILABLE, "Empty screenshot buffer.")
            swBitmap = hwBitmap.copy(Bitmap.Config.ARGB_8888, false)
                ?: return ScreenshotOutcome.Failure(ScreenshotErrorKind.UNAVAILABLE, "Failed to copy screenshot buffer.")
            val (dstW, dstH) = BitmapScaler.computeScaledDimensions(swBitmap.width, swBitmap.height, targetLongEdge)
            scaledBitmap = if (dstW == swBitmap.width && dstH == swBitmap.height) {
                swBitmap
            } else {
                Bitmap.createScaledBitmap(swBitmap, dstW, dstH, true)
            }
            val outStream = ByteArrayOutputStream(32 * 1024)
            scaledBitmap.compress(Bitmap.CompressFormat.JPEG, SCREENSHOT_JPEG_QUALITY, outStream)
            val bytes = outStream.toByteArray()
            val frame = CapturedFrame(
                jpegBytes = bytes,
                width = dstW,
                height = dstH,
                timestampMs = System.currentTimeMillis(),
                seq = seqGen.incrementAndGet(),
            )
            ScreenshotOutcome.Success(frame)
        } catch (t: Throwable) {
            ScreenshotOutcome.Failure(
                ScreenshotErrorKind.UNAVAILABLE,
                t.message ?: "Screenshot processing failed.",
            )
        } finally {
            if (scaledBitmap != null && scaledBitmap !== swBitmap && !scaledBitmap.isRecycled) {
                scaledBitmap.recycle()
            }
            if (swBitmap != null && !swBitmap.isRecycled) {
                swBitmap.recycle()
            }
            if (hwBitmap != null && !hwBitmap.isRecycled) {
                hwBitmap.recycle()
            }
            try {
                hwBuffer.close()
            } catch (_: Throwable) {
            }
        }
    }
}
