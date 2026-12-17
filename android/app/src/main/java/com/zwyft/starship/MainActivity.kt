package com.zwyft.starship

import android.app.Activity
import android.app.AlertDialog
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.SeekBar
import android.widget.Spinner
import android.widget.Switch
import android.widget.TextView
import android.widget.Toast
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Setup screen: import game files, choose Android settings and start the game. */
class MainActivity : Activity() {
    private companion object {
        const val REQUEST_IMPORT = 1001
        val SCALE_VALUES = intArrayOf(50, 75, 100)
        val FRAME_CAP_VALUES = intArrayOf(30, 60, 0)
        val LANGUAGE_VALUES = arrayOf("en", "fr", "es")
    }

    private lateinit var root: LinearLayout
    private lateinit var statusText: TextView
    private lateinit var importButton: Button
    private lateinit var deleteButton: Button
    private lateinit var playButton: Button
    private lateinit var progressPanel: LinearLayout
    private lateinit var progressBar: ProgressBar
    private lateinit var progressText: TextView
    private lateinit var cancelButton: Button
    private var crashButton: Button? = null
    private var latestCrash: File? = null
    private var importing = false
    private val importCancelled = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        root = findViewById(R.id.main_root)
        buildUi()
        refreshStatus()
    }

    override fun onResume() {
        super.onResume()
        if (!importing) refreshStatus()
    }

    override fun onDestroy() {
        importCancelled.set(true)
        super.onDestroy()
    }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    private fun label(text: String, sizeSp: Float, color: Int, bold: Boolean = false): TextView {
        val view = TextView(this)
        view.text = text
        view.textSize = sizeSp
        view.setTextColor(color)
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD)
        return view
    }

    private fun section(title: String): TextView {
        val view = label(title, 18f, Color.rgb(91, 192, 235), true)
        view.setPadding(0, dp(22), 0, dp(8))
        return view
    }

    private fun button(text: String, primary: Boolean): Button {
        val view = Button(this)
        view.text = text
        view.textSize = 16f
        view.isAllCaps = false
        view.setTextColor(if (primary) Color.rgb(11, 16, 32) else Color.WHITE)
        view.background = GradientDrawable().apply {
            cornerRadius = dp(12).toFloat()
            setColor(if (primary) Color.rgb(91, 192, 235) else Color.rgb(22, 33, 62))
            setStroke(dp(1), Color.rgb(60, 80, 120))
        }
        val params = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        params.topMargin = dp(8)
        view.layoutParams = params
        return view
    }

    private fun addRow(labelText: String, control: View) {
        val row = LinearLayout(this)
        row.orientation = LinearLayout.HORIZONTAL
        row.gravity = android.view.Gravity.CENTER_VERTICAL
        row.setPadding(0, dp(6), 0, dp(6))
        val name = label(labelText, 16f, Color.rgb(242, 245, 255))
        name.layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        row.addView(name)
        control.layoutParams = LinearLayout.LayoutParams(dp(170), ViewGroup.LayoutParams.WRAP_CONTENT)
        row.addView(control)
        root.addView(row)
    }

    private fun spinner(items: List<String>, selected: Int, onSelect: (Int) -> Unit): Spinner {
        val view = Spinner(this)
        val adapter = object : ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val text = super.getView(position, convertView, parent) as TextView
                text.setTextColor(Color.WHITE)
                text.textSize = 16f
                text.setPadding(0, dp(8), 0, dp(8))
                return text
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val text = super.getDropDownView(position, convertView, parent) as TextView
                text.setTextColor(Color.WHITE)
                text.setBackgroundColor(Color.rgb(22, 33, 62))
                text.textSize = 16f
                text.setPadding(dp(12), dp(10), dp(12), dp(10))
                return text
            }
        }
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item)
        view.adapter = adapter
        view.setSelection(selected.coerceIn(0, items.size - 1))
        view.onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            override fun onItemSelected(parent: AdapterView<*>?, selectedView: View?, position: Int, id: Long) {
                onSelect(position)
            }

            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
        return view
    }

    private fun slider(max: Int, progress: Int, onChange: (Int) -> Unit): SeekBar {
        val bar = SeekBar(this)
        bar.max = max
        bar.progress = progress.coerceIn(0, max)
        bar.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(seekBar: SeekBar?, value: Int, fromUser: Boolean) {
                if (fromUser) onChange(value)
            }

            override fun onStartTrackingTouch(seekBar: SeekBar?) {}
            override fun onStopTrackingTouch(seekBar: SeekBar?) {}
        })
        return bar
    }

    private fun toggle(text: String, checked: Boolean, onChange: (Boolean) -> Unit): Switch {
        val view = Switch(this)
        view.text = text
        view.textSize = 16f
        view.setTextColor(Color.WHITE)
        view.isChecked = checked
        view.setOnCheckedChangeListener { _, isChecked -> onChange(isChecked) }
        return view
    }

    private fun buildUi() {
        val prefs = GamePrefs(this)

        root.addView(label("Starship", 32f, Color.rgb(242, 245, 255), true))
        root.addView(label("Android port", 14f, Color.rgb(168, 179, 207)))

        statusText = label("Checking game files...", 16f, Color.rgb(242, 245, 255))
        statusText.setPadding(0, dp(18), 0, dp(4))
        root.addView(statusText)

        importButton = button("Import game files", false)
        importButton.setOnClickListener { chooseGameFolder() }
        root.addView(importButton)

        deleteButton = button("Delete game files", false)
        deleteButton.setOnClickListener { confirmDelete() }
        root.addView(deleteButton)

        playButton = button("Play", true)
        playButton.setOnClickListener {
            if (!importing) startActivity(Intent(this, GameActivity::class.java))
        }
        root.addView(playButton)

        progressPanel = LinearLayout(this)
        progressPanel.orientation = LinearLayout.VERTICAL
        progressPanel.visibility = View.GONE
        progressPanel.setPadding(0, dp(12), 0, dp(4))
        progressBar = ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal)
        progressBar.max = 1000
        progressPanel.addView(progressBar)
        progressText = label("", 13f, Color.rgb(168, 179, 207))
        progressText.setPadding(0, dp(6), 0, dp(4))
        progressPanel.addView(progressText)
        cancelButton = button("Cancel import", false)
        cancelButton.setOnClickListener {
            importCancelled.set(true)
            progressText.text = "Cancelling..."
        }
        progressPanel.addView(cancelButton)
        root.addView(progressPanel)

        root.addView(section("Settings"))

        val scaleItems = listOf("50%", "75%", "100%")
        val scaleIndex = SCALE_VALUES.indexOf(prefs.scalePercent).coerceAtLeast(0)
        addRow("Internal resolution", spinner(scaleItems, scaleIndex) { prefs.scalePercent = SCALE_VALUES[it] })

        val capItems = listOf("30 fps", "60 fps", "Uncapped")
        val capIndex = FRAME_CAP_VALUES.indexOf(prefs.frameCap).coerceAtLeast(0)
        addRow("Frame cap", spinner(capItems, capIndex) { prefs.frameCap = FRAME_CAP_VALUES[it] })

        val languageItems = listOf("English", "Français", "Español")
        val languageIndex = LANGUAGE_VALUES.indexOf(prefs.language).coerceAtLeast(0)
        addRow("Language", spinner(languageItems, languageIndex) { prefs.language = LANGUAGE_VALUES[it] })

        val volumeValue = label("${(prefs.volume * 100).toInt()}%", 14f, Color.rgb(168, 179, 207))
        val volumeBar = slider(100, (prefs.volume * 100).toInt()) {
            prefs.volume = it / 100f
            volumeValue.text = "$it%"
        }
        addRow("Volume", volumeBar)
        root.addView(volumeValue)

        val opacityValue = label("${prefs.touchOpacity}%", 14f, Color.rgb(168, 179, 207))
        val opacityBar = slider(80, prefs.touchOpacity - 20) {
            prefs.touchOpacity = it + 20
            opacityValue.text = "${it + 20}%"
        }
        addRow("Touch opacity", opacityBar)
        root.addView(opacityValue)

        val touchScaleValue = label("${prefs.touchScale}%", 14f, Color.rgb(168, 179, 207))
        val touchScaleBar = slider(60, prefs.touchScale - 70) {
            prefs.touchScale = it + 70
            touchScaleValue.text = "${it + 70}%"
        }
        addRow("Touch size", touchScaleBar)
        root.addView(touchScaleValue)

        addRow("Left-handed", toggle("", prefs.leftHanded) { prefs.leftHanded = it })
        addRow("Haptics", toggle("", prefs.haptics) { prefs.haptics = it })

        root.addView(section("Help"))
        crashButton = button("View crash log", false)
        crashButton?.visibility = View.GONE
        crashButton?.setOnClickListener { showCrashLog() }
        root.addView(crashButton)

        val infoButton = button("Open app info", false)
        infoButton.setOnClickListener {
            startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
        }
        root.addView(infoButton)

        val note = label(
            "Game files are copied into app storage. Saves stay in app storage when game files are replaced or deleted.",
            13f,
            Color.rgb(168, 179, 207),
        )
        note.setPadding(0, dp(16), 0, dp(24))
        root.addView(note)
    }

    private fun refreshStatus() {
        Thread {
            val status = GameImporter.scan(this)
            val crash = latestCrashFile()
            runOnUiThread {
                if (isFinishing) return@runOnUiThread
                statusText.text = status.message
                playButton.isEnabled = status.valid && !importing
                deleteButton.isEnabled = !importing && GameImporter.gameDir(this).exists()
                latestCrash = crash
                crashButton?.visibility = if (crash != null) View.VISIBLE else View.GONE
            }
        }.start()
    }

    private fun latestCrashFile(): File? {
        val dir = File(filesDir, "crashes")
        return dir.listFiles()?.filter { it.isFile }?.maxByOrNull { it.lastModified() }
    }

    private fun chooseGameFolder() {
        if (importing) return
        val intent = Intent(Intent.ACTION_OPEN_DOCUMENT_TREE)
        startActivityForResult(intent, REQUEST_IMPORT)
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == REQUEST_IMPORT && resultCode == RESULT_OK) {
            val uri = data?.data ?: return
            startImport(uri)
        }
    }

    private fun startImport(uri: Uri) {
        importing = true
        importCancelled.set(false)
        progressPanel.visibility = View.VISIBLE
        progressBar.progress = 0
        progressText.text = "Preparing import..."
        importButton.isEnabled = false
        playButton.isEnabled = false
        deleteButton.isEnabled = false
        Thread {
            try {
                GameImporter.importTree(
                    this,
                    uri,
                    { progress ->
                        runOnUiThread {
                            if (isFinishing) return@runOnUiThread
                            if (progress.totalBytes > 0L) {
                                progressBar.progress = ((progress.copiedBytes * 1000L) / progress.totalBytes).toInt().coerceIn(0, 1000)
                            }
                            progressText.text =
                                "${GameImporter.formatBytes(progress.copiedBytes)} / ${GameImporter.formatBytes(progress.totalBytes)}" +
                                    " · ${progress.files} files · ${progress.current}"
                        }
                    },
                    { importCancelled.get() },
                )
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    importing = false
                    progressPanel.visibility = View.GONE
                    importButton.isEnabled = true
                    Toast.makeText(this, "Game files imported.", Toast.LENGTH_LONG).show()
                    refreshStatus()
                }
            } catch (_: ImportCancelled) {
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    importing = false
                    progressPanel.visibility = View.GONE
                    importButton.isEnabled = true
                    Toast.makeText(this, "Import cancelled. The old game files are unchanged.", Toast.LENGTH_LONG).show()
                    refreshStatus()
                }
            } catch (e: Throwable) {
                runOnUiThread {
                    if (isFinishing) return@runOnUiThread
                    importing = false
                    progressPanel.visibility = View.GONE
                    importButton.isEnabled = true
                    AlertDialog.Builder(this)
                        .setTitle("Import failed")
                        .setMessage(e.message ?: e.javaClass.simpleName)
                        .setPositiveButton("OK", null)
                        .show()
                    refreshStatus()
                }
            }
        }.start()
    }

    private fun confirmDelete() {
        if (importing) return
        AlertDialog.Builder(this)
            .setTitle("Delete game files?")
            .setMessage("This removes the imported game files. Saves in app storage are kept.")
            .setNegativeButton("Cancel", null)
            .setPositiveButton("Delete") { _, _ ->
                Thread {
                    GameImporter.deleteGame(this)
                    runOnUiThread {
                        if (isFinishing) return@runOnUiThread
                        Toast.makeText(this, "Game files deleted.", Toast.LENGTH_LONG).show()
                        refreshStatus()
                    }
                }.start()
            }
            .show()
    }

    private fun showCrashLog() {
        val file = latestCrash ?: return
        val text = try {
            file.readText().take(12000)
        } catch (e: Throwable) {
            "Could not read ${file.name}: ${e.message}"
        }
        val view = TextView(this)
        view.text = text
        view.textSize = 12f
        view.setTextColor(Color.rgb(242, 245, 255))
        view.typeface = Typeface.MONOSPACE
        view.setPadding(dp(16), dp(12), dp(16), dp(12))
        view.setTextIsSelectable(true)
        view.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
        val scroll = ScrollView(this)
        scroll.addView(view)
        AlertDialog.Builder(this)
            .setTitle(file.name)
            .setView(scroll)
            .setPositiveButton("Close", null)
            .show()
    }
}
