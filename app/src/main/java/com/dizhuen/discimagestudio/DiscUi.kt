package com.dizhuen.discimagestudio

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

object ImageProcessor {

    fun buildBinaryMask(state: DesignState, size: Int): ByteArray {
        val src = state.sourceBitmap ?: return ByteArray(size * size)
        val composed = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(composed)
        canvas.drawColor(Color.BLACK)

        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val matrix = buildTransformMatrix(src.width, src.height, size, state)
        canvas.drawBitmap(src, matrix, paint)

        val pixels = IntArray(size * size)
        composed.getPixels(pixels, 0, size, 0, 0, size, size)
        composed.recycle()

        val luma = FloatArray(size * size)
        val brightnessShift = state.brightness * 2.55f
        val contrastFactor = ((state.contrast + 100f) / 100f).pow(2f)

        for (i in pixels.indices) {
            val c = pixels[i]
            val a = (c ushr 24) and 0xFF
            val r = (c ushr 16) and 0xFF
            val g = (c ushr 8) and 0xFF
            val b = c and 0xFF
            var y = (0.2126f * r + 0.7152f * g + 0.0722f * b) * (a / 255f)
            y = ((y - 128f) * contrastFactor + 128f + brightnessShift).coerceIn(0f, 255f)
            if (state.invert) y = 255f - y
            luma[i] = y
        }

        val mask = ByteArray(size * size)
        if (state.useDithering) {
            val currErr = FloatArray(size + 2)
            val nextErr = FloatArray(size + 2)
            for (row in 0 until size) {
                val dir = if ((row and 1) == 0) 1 else -1
                val rowStart = row * size
                var x = if (dir > 0) 0 else size - 1
                for (col in 0 until size) {
                    val idx = rowStart + x
                    val slot = x + 1
                    val adjusted = luma[idx] + currErr[slot]
                    val isWhite = adjusted >= 127.5f
                    mask[idx] = if (isWhite) 1 else 0
                    val err = adjusted - if (isWhite) 255f else 0f

                    currErr[slot + dir] += err * (7f / 16f)
                    nextErr[slot - dir] += err * (3f / 16f)
                    nextErr[slot] += err * (5f / 16f)
                    nextErr[slot + dir] += err * (1f / 16f)
                    x += dir
                }
                System.arraycopy(nextErr, 0, currErr, 0, currErr.size)
                nextErr.fill(0f)
            }
        } else {
            val thr = state.threshold.toFloat()
            for (i in luma.indices) {
                mask[i] = if (luma[i] >= thr) 1 else 0
            }
        }
        return mask
    }

    fun renderDiscPreview(
        state: DesignState,
        binaryMask: ByteArray,
        maskSize: Int,
        previewSize: Int,
        realisticDvd: Boolean
    ): Bitmap {
        val out = Bitmap.createBitmap(previewSize, previewSize, Bitmap.Config.ARGB_8888)
        val pixels = IntArray(previewSize * previewSize)

        val discOuterMm = 60.0
        val spindleHoleMm = 7.5
        val clampRingMm = 17.0
        val innerMm = state.preset.innerRadiusMm
        val outerMm = state.preset.outerRadiusMm
        val areaFrac = state.coveragePercent / 100.0
        val activeOuterMm = sqrt(innerMm * innerMm + areaFrac * (outerMm * outerMm - innerMm * innerMm))

        val half = (previewSize - 1) * 0.5
        val mmPerPx = (2.0 * discOuterMm) / (previewSize - 1)
        val maskScale = (maskSize - 1) / (2.0 * outerMm)
        val maskHalf = (maskSize - 1) * 0.5

        for (py in 0 until previewSize) {
            val yMm = (half - py) * mmPerPx
            val rowOff = py * previewSize
            for (px in 0 until previewSize) {
                val xMm = (px - half) * mmPerPx
                val r = hypot(xMm, yMm)
                if (r > discOuterMm || r < spindleHoleMm) {
                    pixels[rowOff + px] = Color.TRANSPARENT
                    continue
                }
                if (!realisticDvd) {
                    if (r in innerMm..activeOuterMm) {
                        val mx = (maskHalf + xMm * maskScale + 0.5).toInt().coerceIn(0, maskSize - 1)
                        val my = (maskHalf - yMm * maskScale + 0.5).toInt().coerceIn(0, maskSize - 1)
                        val isWhite = binaryMask[my * maskSize + mx] != 0.toByte()
                        pixels[rowOff + px] = if (isWhite) Color.WHITE else Color.rgb(18, 18, 22)
                    } else {
                        pixels[rowOff + px] = Color.rgb(36, 38, 46)
                    }
                    continue
                }
                val angle = atan2(yMm, xMm)
                val sheen = 0.5 + 0.5 * cos(2.0 * angle - 0.8)
                val radial = ((r - innerMm) / (outerMm - innerMm)).coerceIn(0.0, 1.0)
                pixels[rowOff + px] = when {
                    r < clampRingMm -> {
                        val v = (58 + 20 * sheen).toInt()
                        Color.rgb(v, v + 2, v + 8)
                    }
                    r < innerMm || r > outerMm -> {
                        val v = (88 + 38 * sheen).toInt()
                        Color.rgb((v * 0.82).toInt(), (v * 0.78).toInt(), (v * 0.96).toInt())
                    }
                    r > activeOuterMm -> {
                        val base = 64 + 34 * sheen
                        Color.rgb((base * 0.62).toInt(), (base * 0.45).toInt(), (base * 0.92).toInt())
                    }
                    else -> {
                        val mx = (maskHalf + xMm * maskScale + 0.5).toInt().coerceIn(0, maskSize - 1)
                        val my = (maskHalf - yMm * maskScale + 0.5).toInt().coerceIn(0, maskSize - 1)
                        val isWhite = binaryMask[my * maskSize + mx] != 0.toByte()
                        if (isWhite) {
                            val b = 158 + 56 * sheen + 14 * radial
                            Color.rgb((b * 0.86).toInt().coerceIn(0, 255), (b * 0.80).toInt().coerceIn(0, 255), b.toInt().coerceIn(0, 255))
                        } else {
                            val b = 56 + 26 * sheen + 8 * radial
                            Color.rgb((b * 0.62).toInt().coerceIn(0, 255), (b * 0.42).toInt().coerceIn(0, 255), (b * 0.88).toInt().coerceIn(0, 255))
                        }
                    }
                }
            }
        }
        out.setPixels(pixels, 0, previewSize, 0, 0, previewSize, previewSize)
        return out
    }

    fun buildTransformMatrix(srcW: Int, srcH: Int, targetSize: Int, state: DesignState): Matrix {
        val m = Matrix()
        val finalScale = (targetSize.toFloat() / min(srcW, srcH).toFloat()) * state.scale
        m.postTranslate(-srcW * 0.5f, -srcH * 0.5f)
        m.postScale(finalScale, finalScale)
        m.postRotate(state.rotationDeg)
        val half = targetSize * 0.5f
        m.postTranslate(half + state.offsetX * half, half + state.offsetY * half)
        return m
    }
}

class DiscCanvasView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null
) : View(context, attrs) {

    var state: DesignState = DesignState()
        set(value) {
            field = value
            invalidate()
        }

    var onTransformChanged: ((scale: Float, offsetX: Float, offsetY: Float) -> Unit)? = null

    private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(24, 24, 34); style = Paint.Style.FILL }
    private val imagePaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val holePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(16, 16, 22); style = Paint.Style.FILL }
    private val guideOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(180, 128, 203, 255); style = Paint.Style.STROKE; strokeWidth = 3f }
    private val guideInnerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 186, 140, 255); style = Paint.Style.STROKE; strokeWidth = 3f
        pathEffect = DashPathEffect(floatArrayOf(12f, 8f), 0f)
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(120, 255, 255, 255); style = Paint.Style.STROKE; strokeWidth = 2f }
    private val placeholderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(160, 200, 200, 220); textSize = 36f; textAlign = Paint.Align.CENTER }

    private val clipPath = Path()
    private var lastTouchX = 0f
    private var lastTouchY = 0f
    private var isDragging = false

    private val scaleDetector = ScaleGestureDetector(
        context,
        object : ScaleGestureDetector.SimpleOnScaleGestureListener() {
            override fun onScale(detector: ScaleGestureDetector): Boolean {
                val newScale = (state.scale * detector.scaleFactor).coerceIn(0.2f, 4.0f)
                onTransformChanged?.invoke(newScale, state.offsetX, state.offsetY)
                return true
            }
        }
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        val h = MeasureSpec.getSize(heightMeasureSpec)
        val side = if (h > 0) min(w, h) else w
        setMeasuredDimension(side, side)
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val side = min(width, height).toFloat()
        val cx = width * 0.5f
        val cy = height * 0.5f
        val discRadiusPx = side * 0.47f
        val pxPerMm = discRadiusPx / 60f
        val innerPx = (state.preset.innerRadiusMm * pxPerMm).toFloat()
        val outerPx = (state.preset.outerRadiusMm * pxPerMm).toFloat()
        val holePx = 7.5f * pxPerMm

        canvas.drawCircle(cx, cy, discRadiusPx, bgPaint)

        val bmp = state.sourceBitmap
        if (bmp != null) {
            canvas.save()
            clipPath.reset()
            clipPath.addCircle(cx, cy, outerPx, Path.Direction.CW)
            clipPath.addCircle(cx, cy, innerPx, Path.Direction.CCW)
            canvas.clipPath(clipPath)
            val targetSize = (outerPx * 2f).toInt().coerceAtLeast(1)
            val m = ImageProcessor.buildTransformMatrix(bmp.width, bmp.height, targetSize, state)
            m.postTranslate(cx - outerPx, cy - outerPx)
            canvas.drawBitmap(bmp, m, imagePaint)
            canvas.restore()
        } else {
            canvas.drawText("Выберите изображение", cx, cy - outerPx * 0.55f, placeholderPaint)
        }

        canvas.drawCircle(cx, cy, holePx, holePaint)
        canvas.drawCircle(cx, cy, holePx, rimPaint)
        canvas.drawCircle(cx, cy, innerPx, guideInnerPaint)
        canvas.drawCircle(cx, cy, outerPx, guideOuterPaint)
        canvas.drawCircle(cx, cy, discRadiusPx, rimPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        scaleDetector.onTouchEvent(event)
        val side = min(width, height).toFloat()
        val outerPx = (state.preset.outerRadiusMm * (side * 0.47f / 60f)).toFloat().coerceAtLeast(1f)
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                lastTouchX = event.x; lastTouchY = event.y; isDragging = true
                parent?.requestDisallowInterceptTouchEvent(true)
            }
            MotionEvent.ACTION_MOVE -> {
                if (isDragging && !scaleDetector.isInProgress && event.pointerCount == 1) {
                    val dx = (event.x - lastTouchX) / outerPx
                    val dy = (event.y - lastTouchY) / outerPx
                    lastTouchX = event.x; lastTouchY = event.y
                    onTransformChanged?.invoke(state.scale, (state.offsetX + dx).coerceIn(-1.5f, 1.5f), (state.offsetY + dy).coerceIn(-1.5f, 1.5f))
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isDragging = false; parent?.requestDisallowInterceptTouchEvent(false)
            }
        }
        return true
    }
}
