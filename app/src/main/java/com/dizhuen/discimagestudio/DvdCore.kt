package com.dizhuen.discimagestudio

import android.graphics.Bitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import java.io.BufferedOutputStream
import java.io.OutputStream
import kotlin.math.asinh
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

data class DiscPreset(
    val id: String,
    val name: String,
    val totalSectors: Int,
    val usableSectors: Int,
    val innerRadiusMm: Double,
    val outerRadiusMm: Double,
    val channelBitLengthNm: Double = 133.3
) {
    override fun toString(): String = name

    companion object {
        val BUILT_IN: List<DiscPreset> = listOf(
            DiscPreset("dvd-5-120mm", "Стандартный 12 см DVD-5 (24.0–58.0 мм)", 2_295_104, 2_295_104, 24.0, 58.0),
            DiscPreset("verbatim-dvd-r-azo-43533", "Verbatim DVD-R AZO 43533 / 43523", 2_297_888, 2_297_888, 23.9914606, 57.9648937),
            DiscPreset("ritek-dvd-r-e-series", "Ritek DVD-R E-Series (RITEKF1)", 2_298_496, 2_297_888, 24.0631092, 58.2337338),
            DiscPreset("mrd-data-dvd-r-cmcmag-ae1", "Mr.DATA DVD-R 8X (CMC MAG. AE1)", 2_297_888, 2_297_888, 23.9861614, 57.9610450)
        )
    }
}

data class DesignState(
    val sourceBitmap: Bitmap? = null,
    val scale: Float = 1.0f,
    val offsetX: Float = 0.0f,
    val offsetY: Float = 0.0f,
    val rotationDeg: Float = 0.0f,
    val brightness: Int = 0,
    val contrast: Int = 0,
    val threshold: Int = 128,
    val useDithering: Boolean = true,
    val invert: Boolean = false,
    val preset: DiscPreset = DiscPreset.BUILT_IN.first(),
    val coveragePercent: Int = 100
) {
    val outputSectors: Int
        get() {
            val raw = ((preset.usableSectors.toLong() * coveragePercent.toLong()) / 100L).toInt()
            return ((raw / DvdIsoGenerator.SECTOR_COUNT) * DvdIsoGenerator.SECTOR_COUNT)
                .coerceAtLeast(DvdIsoGenerator.SECTOR_COUNT)
        }
}

object DvdScrambler {
    const val PAYLOAD_BYTES = 2048

    private val PRESETS = intArrayOf(
        0x0001, 0x5500, 0x0002, 0x2A00,
        0x0004, 0x5400, 0x0008, 0x2800,
        0x0010, 0x5000, 0x0020, 0x2001,
        0x0040, 0x4002, 0x0080, 0x0005
    )

    private val masks: Array<ByteArray> = Array(PRESETS.size) { presetIndex ->
        val mask = ByteArray(PAYLOAD_BYTES)
        var scrambler = PRESETS[presetIndex]
        for (i in 0 until PAYLOAD_BYTES) {
            mask[i] = (scrambler and 0xFF).toByte()
            for (shift in 0 until 8) {
                val feedback = ((scrambler ushr 14) xor (scrambler ushr 10)) and 1
                scrambler = ((scrambler shl 1) or feedback) and 0x7FFF
            }
        }
        mask
    }

    fun maskForPsn(physicalSectorNumber: Long): ByteArray {
        val index = ((physicalSectorNumber ushr 4) and 0xFL).toInt()
        return masks[index]
    }
}

class DvdTrackGeometry(
    val innerRadiusMm: Double,
    val outerRadiusMm: Double,
    val trackLengthMm: Double
) {
    val radialGrowthPerRadianMm: Double
    private val innerRadiusSquared: Double
    private val growthSquared: Double
    private val twiceGrowth: Double
    private val innerPrimitive: Double

    init {
        var low = 1e-15
        var high = max(outerRadiusMm, 1.0)
        while (constantArc(innerRadiusMm, outerRadiusMm, high) > trackLengthMm) high *= 2.0
        for (i in 0 until 120) {
            val mid = (low + high) * 0.5
            if (constantArc(innerRadiusMm, outerRadiusMm, mid) > trackLengthMm) low = mid else high = mid
        }
        radialGrowthPerRadianMm = (low + high) * 0.5
        innerRadiusSquared = innerRadiusMm * innerRadiusMm
        growthSquared = radialGrowthPerRadianMm * radialGrowthPerRadianMm
        twiceGrowth = 2.0 * radialGrowthPerRadianMm
        innerPrimitive = primitive(innerRadiusMm, radialGrowthPerRadianMm)
    }

    fun radiusAtArcLengthFast(arcLengthMm: Double): Double {
        val b = radialGrowthPerRadianMm
        val clamped = sqrt(innerRadiusSquared + twiceGrowth * arcLengthMm).coerceIn(innerRadiusMm, outerRadiusMm)
        val root = sqrt(clamped * clamped + growthSquared)
        val prim = 0.5 * (clamped * root + growthSquared * asinh(clamped / b))
        val error = (prim - innerPrimitive) / b - arcLengthMm
        val derivative = root / b
        return (clamped - error / derivative).coerceIn(innerRadiusMm, outerRadiusMm)
    }

    fun angleAtRadius(radiusMm: Double): Double = (radiusMm - innerRadiusMm) / radialGrowthPerRadianMm

    companion object {
        private fun constantArc(first: Double, second: Double, b: Double): Double =
            (primitive(second, b) - primitive(first, b)) / b

        private fun primitive(radius: Double, b: Double): Double =
            0.5 * (radius * sqrt(radius * radius + b * b) + b * b * asinh(radius / b))
    }
}

data class ExportProgress(
    val completedBlocks: Int,
    val totalBlocks: Int,
    val bytesWritten: Long,
    val totalBytes: Long,
    val elapsedMs: Long
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 0f else (bytesWritten.toDouble() / totalBytes.toDouble()).toFloat()
}

object DvdIsoGenerator {
    const val SECTOR_COUNT = 16
    const val PAYLOAD_BYTES_PER_SECTOR = 2048
    const val PAYLOAD_BYTES_PER_BLOCK = SECTOR_COUNT * PAYLOAD_BYTES_PER_SECTOR
    const val CHANNEL_BITS_PER_SECTOR = 38_688L
    private const val PSN_OFFSET = 0x30000L
    private const val DATA_COLUMNS = 172
    private const val ECC_COLUMNS = 182
    private const val BYTES_PER_SYNC_FRAME = 91
    private const val BITS_PER_SYNC_FRAME = 1488
    private const val WHITE_SCRAMBLED_BYTE = 0x92
    private const val BLACK_SCRAMBLED_BYTE = 0xA5

    private val payloadChannelCenters: IntArray = IntArray(PAYLOAD_BYTES_PER_BLOCK) { payloadIndex ->
        val sector = payloadIndex / PAYLOAD_BYTES_PER_SECTOR
        val frameIndex = 12 + (payloadIndex % PAYLOAD_BYTES_PER_SECTOR)
        val eccRow = (sector * 12) + (frameIndex / DATA_COLUMNS)
        val eccColumn = frameIndex % DATA_COLUMNS
        val recordingRow = eccRow + (eccRow / 12)
        val recordingIndex = (recordingRow * ECC_COLUMNS) + eccColumn
        val syncFrame = recordingIndex / BYTES_PER_SYNC_FRAME
        val byteInSyncFrame = recordingIndex % BYTES_PER_SYNC_FRAME
        (syncFrame * BITS_PER_SYNC_FRAME) + 32 + (byteInSyncFrame * 16) + 8
    }

    suspend fun generateIso(
        binaryMask: ByteArray,
        maskSize: Int,
        preset: DiscPreset,
        outputSectors: Int,
        outputStream: OutputStream,
        onProgress: (ExportProgress) -> Unit
    ) = coroutineScope {
        val alignedSectors = (outputSectors / SECTOR_COUNT) * SECTOR_COUNT
        require(alignedSectors >= SECTOR_COUNT) { "Minimum output is 16 sectors." }

        val bitLengthMm = preset.channelBitLengthNm * 1e-6
        val totalTrackLengthMm = preset.totalSectors.toDouble() * CHANNEL_BITS_PER_SECTOR.toDouble() * bitLengthMm
        val spiral = DvdTrackGeometry(preset.innerRadiusMm, preset.outerRadiusMm, totalTrackLengthMm)

        val scale = (maskSize - 1).toDouble() / (2.0 * preset.outerRadiusMm)
        val halfSize = (maskSize - 1) * 0.5
        val totalBlocks = alignedSectors / SECTOR_COUNT
        val totalBytes = alignedSectors.toLong() * PAYLOAD_BYTES_PER_SECTOR.toLong()
        val threads = Runtime.getRuntime().availableProcessors().coerceIn(2, 8)
        val batchCapacity = min(totalBlocks, threads * 4)
        val buffers = Array(batchCapacity) { ByteArray(PAYLOAD_BYTES_PER_BLOCK) }

        val bufferedOut = BufferedOutputStream(outputStream, 1024 * 1024)
        var bytesWritten = 0L
        val startTime = System.currentTimeMillis()
        var lastReportTime = 0L

        var batchStart = 0
        while (batchStart < totalBlocks) {
            ensureActive()
            val batchCount = min(batchCapacity, totalBlocks - batchStart)
            (0 until batchCount).map { offset ->
                async(Dispatchers.Default) {
                    generateBlock(
                        batchStart + offset, buffers[offset], spiral, bitLengthMm,
                        binaryMask, maskSize, scale, halfSize
                    )
                }
            }.awaitAll()

            for (offset in 0 until batchCount) {
                ensureActive()
                bufferedOut.write(buffers[offset])
                bytesWritten += PAYLOAD_BYTES_PER_BLOCK.toLong()
            }

            batchStart += batchCount
            val now = System.currentTimeMillis()
            if (now - lastReportTime >= 150L || batchStart >= totalBlocks) {
                lastReportTime = now
                onProgress(ExportProgress(batchStart, totalBlocks, bytesWritten, totalBytes, now - startTime))
            }
        }
        bufferedOut.flush()
    }

    private fun generateBlock(
        blockIndex: Int,
        buffer: ByteArray,
        spiral: DvdTrackGeometry,
        bitLengthMm: Double,
        binaryMask: ByteArray,
        maskSize: Int,
        scale: Double,
        halfSize: Double
    ) {
        val lba = blockIndex.toLong() * SECTOR_COUNT.toLong()
        val blockFirstGlobalBit = lba * CHANNEL_BITS_PER_SECTOR
        val firstPsn = lba + PSN_OFFSET
        val maxIdx = maskSize - 1

        for (sector in 0 until SECTOR_COUNT) {
            val payloadOffset = sector * PAYLOAD_BYTES_PER_SECTOR
            val scrambler = DvdScrambler.maskForPsn(firstPsn + sector.toLong())
            var byteIndex = 0
            while (byteIndex < PAYLOAD_BYTES_PER_SECTOR) {
                val spanEnd = min(byteIndex + 16, PAYLOAD_BYTES_PER_SECTOR)
                val spanLen = spanEnd - byteIndex

                val startBit = blockFirstGlobalBit + payloadChannelCenters[payloadOffset + byteIndex].toLong()
                val r0 = spiral.radiusAtArcLengthFast(startBit.toDouble() * bitLengthMm)
                val a0 = -spiral.angleAtRadius(r0)
                val px0 = halfSize + (r0 * cos(a0)) * scale
                val py0 = halfSize - (r0 * sin(a0)) * scale

                val endBit = blockFirstGlobalBit + payloadChannelCenters[payloadOffset + spanEnd - 1].toLong()
                val r1 = spiral.radiusAtArcLengthFast(endBit.toDouble() * bitLengthMm)
                val a1 = -spiral.angleAtRadius(r1)
                val px1 = halfSize + (r1 * cos(a1)) * scale
                val py1 = halfSize - (r1 * sin(a1)) * scale

                val invSteps = if (spanLen > 1) 1.0 / (spanLen - 1).toDouble() else 0.0
                val dpx = (px1 - px0) * invSteps
                val dpy = (py1 - py0) * invSteps

                var px = px0
                var py = py0
                for (i in 0 until spanLen) {
                    val idx = byteIndex + i
                    val ix = (px + 0.5).toInt()
                    val iy = (py + 0.5).toInt()
                    val isWhite = ix in 0..maxIdx && iy in 0..maxIdx && binaryMask[iy * maskSize + ix] != 0.toByte()
                    val scrambledQ = if (isWhite) WHITE_SCRAMBLED_BYTE else BLACK_SCRAMBLED_BYTE
                    buffer[payloadOffset + idx] = (scrambledQ xor (scrambler[idx].toInt() and 0xFF)).toByte()
                    px += dpx
                    py += dpy
                }
                byteIndex = spanEnd
            }
        }
    }
}
