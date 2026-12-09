package com.dizhuen.discimagestudio

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.view.WindowManager
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.Spinner
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.google.android.material.tabs.TabLayout
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private var state = DesignState()
    private var previewJob: Job? = null
    private var exportJob: Job? = null
    private var previewBitmap: Bitmap? = null

    private lateinit var tabLayout: TabLayout
    private lateinit var panelDesign: View
    private lateinit var panelPreview: View
    private lateinit var panelExport: View
    private lateinit var spinnerPreset: Spinner
    private lateinit var discCanvas: DiscCanvasView
    private lateinit var btnPickImage: MaterialButton
    private lateinit var btnResetTransform: MaterialButton
    private lateinit var sliderScale: Slider
    private lateinit var sliderRotation: Slider
    private lateinit var sliderBrightness: Slider
    private lateinit var sliderContrast: Slider
    private lateinit var sliderThreshold: Slider
    private lateinit var rowThreshold: LinearLayout
    private lateinit var textScaleValue: TextView
    private lateinit var textRotationValue: TextView
    private lateinit var textBrightnessValue: TextView
    private lateinit var textContrastValue: TextView
    private lateinit var textThresholdValue: TextView
    private lateinit var switchDithering: MaterialSwitch
    private lateinit var switchInvert: MaterialSwitch
    private lateinit var imagePreview: ImageView
    private lateinit var progressPreview: ProgressBar
    private lateinit var switchRealisticPreview: MaterialSwitch
    private lateinit var textPreviewInfo: TextView
    private lateinit var textExportSummary: TextView
    private lateinit var spinnerCoverage: Spinner
    private lateinit var btnExportIso: MaterialButton
    private lateinit var btnCancelExport: MaterialButton
    private lateinit var progressExport: LinearProgressIndicator
    private lateinit var textExportStatus: TextView

    private val coverageOptions = listOf(
        100 to "100% — Полный DVD",
        75 to "75% — Три четверти диска",
        50 to "50% — Половина диска",
        25 to "25% — Четверть диска",
        5 to "5% — Быстрый тест (~220 МБ)"
    )

    private val pickImageLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) loadImageFromUri(uri)
    }

    private val createIsoLauncher = registerForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri: Uri? ->
        if (uri != null) startIsoExport(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        bindViews()
        setupTabs()
        setupDesignControls()
        setupPreviewControls()
        setupExportControls()
        updateExportSummary()
    }

    private fun bindViews() {
        tabLayout = findViewById(R.id.tabLayout)
        panelDesign = findViewById(R.id.panelDesign)
        panelPreview = findViewById(R.id.panelPreview)
        panelExport = findViewById(R.id.panelExport)
        spinnerPreset = findViewById(R.id.spinnerPreset)
        discCanvas = findViewById(R.id.discCanvas)
        btnPickImage = findViewById(R.id.btnPickImage)
        btnResetTransform = findViewById(R.id.btnResetTransform)
        sliderScale = findViewById(R.id.sliderScale)
        sliderRotation = findViewById(R.id.sliderRotation)
        sliderBrightness = findViewById(R.id.sliderBrightness)
        sliderContrast = findViewById(R.id.sliderContrast)
        sliderThreshold = findViewById(R.id.sliderThreshold)
        rowThreshold = findViewById(R.id.rowThreshold)
        textScaleValue = findViewById(R.id.textScaleValue)
        textRotationValue = findViewById(R.id.textRotationValue)
        textBrightnessValue = findViewById(R.id.textBrightnessValue)
        textContrastValue = findViewById(R.id.textContrastValue)
        textThresholdValue = findViewById(R.id.textThresholdValue)
        switchDithering = findViewById(R.id.switchDithering)
        switchInvert = findViewById(R.id.switchInvert)
        imagePreview = findViewById(R.id.imagePreview)
        progressPreview = findViewById(R.id.progressPreview)
        switchRealisticPreview = findViewById(R.id.switchRealisticPreview)
        textPreviewInfo = findViewById(R.id.textPreviewInfo)
        textExportSummary = findViewById(R.id.textExportSummary)
        spinnerCoverage = findViewById(R.id.spinnerCoverage)
        btnExportIso = findViewById(R.id.btnExportIso)
        btnCancelExport = findViewById(R.id.btnCancelExport)
        progressExport = findViewById(R.id.progressExport)
        textExportStatus = findViewById(R.id.textExportStatus)
    }

    private fun setupTabs() {
        tabLayout.addTab(tabLayout.newTab().setText("Дизайн"))
        tabLayout.addTab(tabLayout.newTab().setText("Предпросмотр"))
        tabLayout.addTab(tabLayout.newTab().setText("Экспорт ISO"))
        tabLayout.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(tab: TabLayout.Tab) {
                panelDesign.visibility = if (tab.position == 0) View.VISIBLE else View.GONE
                panelPreview.visibility = if (tab.position == 1) View.VISIBLE else View.GONE
                panelExport.visibility = if (tab.position == 2) View.VISIBLE else View.GONE
                if (tab.position == 1) refreshPreview()
                if (tab.position == 2) updateExportSummary()
            }
            override fun onTabUnselected(tab: TabLayout.Tab) = Unit
            override fun onTabReselected(tab: TabLayout.Tab) {
                if (tab.position == 1) refreshPreview()
            }
        })
    }

    private fun setupDesignControls() {
        spinnerPreset.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, DiscPreset.BUILT_IN)
        spinnerPreset.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                state = state.copy(preset = DiscPreset.BUILT_IN[pos])
                discCanvas.state = state
                updateExportSummary()
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        discCanvas.state = state
        discCanvas.onTransformChanged = { scale, ox, oy ->
            state = state.copy(scale = scale, offsetX = ox, offsetY = oy)
            discCanvas.state = state
            sliderScale.value = scale.coerceIn(sliderScale.valueFrom, sliderScale.valueTo)
            textScaleValue.text = String.format(Locale.US, "%.2fx", scale)
        }
        btnPickImage.setOnClickListener { pickImageLauncher.launch("image/*") }
        btnResetTransform.setOnClickListener {
            state = state.copy(scale = 1.0f, offsetX = 0f, offsetY = 0f, rotationDeg = 0f, brightness = 0, contrast = 0, threshold = 128, invert = false)
            sliderScale.value = 1.0f; sliderRotation.value = 0f; sliderBrightness.value = 0f; sliderContrast.value = 0f; sliderThreshold.value = 128f
            switchInvert.isChecked = false
            syncSliderLabels()
            discCanvas.state = state
        }
        sliderScale.addOnChangeListener { _, v, fromUser ->
            if (fromUser) { state = state.copy(scale = v); discCanvas.state = state }
            textScaleValue.text = String.format(Locale.US, "%.2fx", v)
        }
        sliderRotation.addOnChangeListener { _, v, fromUser ->
            if (fromUser) { state = state.copy(rotationDeg = v); discCanvas.state = state }
            textRotationValue.text = "${v.toInt()}°"
        }
        sliderBrightness.addOnChangeListener { _, v, fromUser ->
            if (fromUser) state = state.copy(brightness = v.toInt())
            textBrightnessValue.text = v.toInt().toString()
        }
        sliderContrast.addOnChangeListener { _, v, fromUser ->
            if (fromUser) state = state.copy(contrast = v.toInt())
            textContrastValue.text = v.toInt().toString()
        }
        sliderThreshold.addOnChangeListener { _, v, fromUser ->
            if (fromUser) state = state.copy(threshold = v.toInt())
            textThresholdValue.text = v.toInt().toString()
        }
        switchDithering.isChecked = state.useDithering
        rowThreshold.visibility = if (state.useDithering) View.GONE else View.VISIBLE
        switchDithering.setOnCheckedChangeListener { _, checked ->
            state = state.copy(useDithering = checked)
            rowThreshold.visibility = if (checked) View.GONE else View.VISIBLE
        }
        switchInvert.setOnCheckedChangeListener { _, checked -> state = state.copy(invert = checked) }
        syncSliderLabels()
    }

    private fun syncSliderLabels() {
        textScaleValue.text = String.format(Locale.US, "%.2fx", state.scale)
        textRotationValue.text = "${state.rotationDeg.toInt()}°"
        textBrightnessValue.text = state.brightness.toString()
        textContrastValue.text = state.contrast.toString()
        textThresholdValue.text = state.threshold.toString()
    }

    private fun setupPreviewControls() {
        switchRealisticPreview.isChecked = true
        switchRealisticPreview.setOnCheckedChangeListener { _, _ -> refreshPreview() }
    }

    private fun setupExportControls() {
        spinnerCoverage.adapter = ArrayAdapter(this, android.R.layout.simple_spinner_dropdown_item, coverageOptions.map { it.second })
        spinnerCoverage.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>, view: View?, pos: Int, id: Long) {
                state = state.copy(coveragePercent = coverageOptions[pos].first)
                updateExportSummary()
            }
            override fun onNothingSelected(parent: AdapterView<*>) = Unit
        }
        btnExportIso.setOnClickListener {
            if (state.sourceBitmap == null) {
                Toast.makeText(this, "Сначала выберите изображение на вкладке «Дизайн»", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            createIsoLauncher.launch("disc_image.iso")
        }
        btnCancelExport.setOnClickListener { exportJob?.cancel() }
    }

    private fun loadImageFromUri(uri: Uri) {
        lifecycleScope.launch {
            val bitmap = withContext(Dispatchers.IO) {
                try {
                    val optsBounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, optsBounds) }
                    val maxDim = maxOf(optsBounds.outWidth, optsBounds.outHeight)
                    var sample = 1
                    while (maxDim / sample > 2048) sample *= 2
                    val optsDecode = BitmapFactory.Options().apply { inSampleSize = sample }
                    contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, optsDecode) }
                } catch (_: Exception) { null }
            }
            if (bitmap != null) {
                state.sourceBitmap?.recycle()
                state = state.copy(sourceBitmap = bitmap, scale = 1.0f, offsetX = 0f, offsetY = 0f, rotationDeg = 0f)
                sliderScale.value = 1.0f; sliderRotation.value = 0f
                syncSliderLabels()
                discCanvas.state = state
                Toast.makeText(this@MainActivity, "Изображение загружено (${bitmap.width}×${bitmap.height})", Toast.LENGTH_SHORT).show()
            } else {
                Toast.makeText(this@MainActivity, "Не удалось открыть изображение", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun refreshPreview() {
        previewJob?.cancel()
        if (state.sourceBitmap == null) {
            imagePreview.setImageDrawable(null)
            textPreviewInfo.text = "Выберите изображение на вкладке «Дизайн», чтобы увидеть предпросмотр диска."
            return
        }
        val currentState = state
        val realistic = switchRealisticPreview.isChecked
        progressPreview.visibility = View.VISIBLE
        textPreviewInfo.text = "Построение предпросмотра..."
        previewJob = lifecycleScope.launch {
            val rendered = withContext(Dispatchers.Default) {
                val mask = ImageProcessor.buildBinaryMask(currentState, 960)
                ImageProcessor.renderDiscPreview(currentState, mask, 960, 900, realistic)
            }
            previewBitmap?.recycle()
            previewBitmap = rendered
            imagePreview.setImageBitmap(rendered)
            progressPreview.visibility = View.GONE
            val modeText = if (currentState.useDithering) "Дизеринг Floyd–Steinberg" else "Порог (${currentState.threshold})"
            textPreviewInfo.text = String.format(Locale.US, "%s\nРабочая область: %.2f–%.2f мм • %s", currentState.preset.name, currentState.preset.innerRadiusMm, currentState.preset.outerRadiusMm, modeText)
        }
    }

    private fun updateExportSummary() {
        val sectors = state.outputSectors
        val totalBytes = sectors.toLong() * DvdIsoGenerator.PAYLOAD_BYTES_PER_SECTOR.toLong()
        val sizeGb = totalBytes / (1024.0 * 1024.0 * 1024.0)
        val sizeMb = totalBytes / (1024.0 * 1024.0)
        val sizeLabel = if (sizeGb >= 1.0) String.format(Locale.US, "%.2f ГБ (%.0f МБ)", sizeGb, sizeMb) else String.format(Locale.US, "%.1f МБ", sizeMb)
        textExportSummary.text = String.format(
            Locale.US,
            "Пресет: %s\nРадиусы: %.2f – %.2f мм\nСекторов: %,d (кратность 16 ECC)\nРазмер ISO: %s\nТекстуры: 0x92 (светлый) / 0xA5 (тёмный)",
            state.preset.name, state.preset.innerRadiusMm, state.preset.outerRadiusMm, sectors, sizeLabel
        )
    }

    private fun startIsoExport(targetUri: Uri) {
        if (exportJob?.isActive == true) return
        val currentState = state
        val sectors = currentState.outputSectors
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        btnExportIso.isEnabled = false
        btnCancelExport.visibility = View.VISIBLE
        progressExport.visibility = View.VISIBLE
        progressExport.progress = 0
        textExportStatus.text = "Подготовка растра 2048×2048..."

        exportJob = lifecycleScope.launch {
            try {
                val binaryMask = withContext(Dispatchers.Default) { ImageProcessor.buildBinaryMask(currentState, 2048) }
                withContext(Dispatchers.IO) {
                    val outStream = contentResolver.openOutputStream(targetUri, "w") ?: throw IllegalStateException("Не удалось открыть файл для записи")
                    outStream.use { stream ->
                        DvdIsoGenerator.generateIso(binaryMask, 2048, currentState.preset, sectors, stream) { prog ->
                            val pct = (prog.fraction * 100f).toInt().coerceIn(0, 100)
                            val writtenMb = prog.bytesWritten / (1024.0 * 1024.0)
                            val totalMb = prog.totalBytes / (1024.0 * 1024.0)
                            val sec = (prog.elapsedMs / 1000.0).coerceAtLeast(0.1)
                            val speed = writtenMb / sec
                            val etaSec = if (speed > 0.1) ((totalMb - writtenMb) / speed).toInt() else 0
                            runOnUiThread {
                                progressExport.progress = pct
                                textExportStatus.text = String.format(Locale.US, "%d%% — %.0f / %.0f МБ • %.1f МБ/с • ~%d сек", pct, writtenMb, totalMb, speed, etaSec)
                            }
                        }
                    }
                }
                progressExport.progress = 100
                textExportStatus.text = "Готово! Файл .iso сохранён и готов к записи на DVD."
                Toast.makeText(this@MainActivity, "Экспорт .ISO успешно завершён", Toast.LENGTH_LONG).show()
            } catch (_: CancellationException) {
                textExportStatus.text = "Экспорт отменён."
                Toast.makeText(this@MainActivity, "Экспорт отменён", Toast.LENGTH_SHORT).show()
            } catch (e: Exception) {
                textExportStatus.text = "Ошибка экспорта: ${e.message}"
                Toast.makeText(this@MainActivity, "Ошибка: ${e.message}", Toast.LENGTH_LONG).show()
            } finally {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                btnExportIso.isEnabled = true
                btnCancelExport.visibility = View.GONE
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        exportJob?.cancel()
        previewJob?.cancel()
        previewBitmap?.recycle()
        state.sourceBitmap?.recycle()
    }
}
