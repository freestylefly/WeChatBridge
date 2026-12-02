package com.xiangming.wechatbridge.debug

import androidx.activity.ComponentActivity
import android.os.Bundle
import android.util.Log
import android.widget.ScrollView
import android.widget.TextView
import androidx.lifecycle.lifecycleScope
import com.xiangming.wechatbridge.App
import com.xiangming.wechatbridge.core.archive.WeChatArchive
import com.xiangming.wechatbridge.core.deliver.BuiltInTargets
import com.xiangming.wechatbridge.core.inbox.LoadStrategy
import com.xiangming.wechatbridge.deliver.DeliveryRequest
import com.xiangming.wechatbridge.deliver.Destination
import com.xiangming.wechatbridge.deliver.DispatchResult
import com.xiangming.wechatbridge.deliver.IntentDispatcher
import com.xiangming.wechatbridge.deliver.OutgoingFile
import com.xiangming.wechatbridge.deliver.PromptClipboard
import com.xiangming.wechatbridge.deliver.ShareFileProvider
import com.xiangming.wechatbridge.deliver.TargetResolver
import com.xiangming.wechatbridge.receive.ImportOutcome
import com.xiangming.wechatbridge.receive.ShareItem
import kotlinx.coroutines.launch
import java.io.File
import java.io.InputStream

/**
 * Delivery probe, debug builds only (android-plan A0.5). Driven from adb:
 *
 * ```
 * adb shell am start -n com.xiangming.wechatbridge/.debug.ProbeActivity \
 *     --es target chatgpt --es format zip --es fixture group-a.zip
 * ```
 *
 * Send extras:
 * - `target`: a built-in id (`chatgpt`, `claude`, `gemini`, …; `other` = chooser),
 *   or omit it and give `pkg` (+ optional `activity`) for any app.
 * - `format`: `zip` (application/zip), `octet` (the ZIP as octet-stream),
 *   `txt` (the transcript file), `images` (the images, SEND_MULTIPLE image wildcard),
 *   `mixed` (TXT + images, SEND_MULTIPLE full wildcard), `inline` (transcript as EXTRA_TEXT).
 * - `fixture`: a file in `assets/fixtures/` (default `group-a.zip`).
 * - `prompt`: EXTRA_TEXT alongside the files, also copied to the clipboard.
 * - `--ez chooser true`: skip straight to the system chooser.
 *
 * Import extras: `--es import <path>` takes `<externalFilesDir>/<path>`
 * (push it to `/sdcard/Android/data/com.xiangming.wechatbridge/files/`) as
 * one received share through `UriImporter`; `--ez collect true` for the
 * collect entry.
 *
 * Every line is logged under tag `WBProbe`.
 */
class ProbeActivity : ComponentActivity() {
    private lateinit var output: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        output = TextView(this).apply { setPadding(32, 96, 32, 32); textSize = 14f }
        setContentView(ScrollView(this).apply { addView(output) })
        if (savedInstanceState != null) return
        run()
    }

    /** A second `am start` while the probe is on top lands here instead of onCreate. */
    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        output.text = ""
        run()
    }

    private fun run() {
        val importPath = intent.getStringExtra("import")
        if (importPath != null) runImport(importPath, intent.getBooleanExtra("collect", false))
        else runSend()
    }

    private fun log(line: String) {
        Log.i(TAG, line)
        output.append(line + "\n")
    }

    // MARK: send

    private fun runSend() {
        val targetId = intent.getStringExtra("target")
        val pkg = intent.getStringExtra("pkg")
        val format = intent.getStringExtra("format") ?: "zip"
        val fixture = intent.getStringExtra("fixture") ?: "group-a.zip"
        val prompt = intent.getStringExtra("prompt")
        val forceChooser = intent.getBooleanExtra("chooser", false)

        val destination: Destination = when {
            forceChooser -> Destination.Chooser
            pkg != null -> Destination.App(listOf(pkg), intent.getStringExtra("activity"))
            targetId != null -> {
                val profile = BuiltInTargets.byId(targetId) ?: return log("ERROR unknown target $targetId")
                Destination.of(profile) ?: return log("ERROR target $targetId is a SAF writer, not an Intent target")
            }
            else -> return log("ERROR give --es target <id> or --es pkg <package>")
        }
        log("send target=${targetId ?: pkg} format=$format fixture=$fixture destination=$destination")

        val request = try {
            prepare(format, fixture, prompt)
        } catch (e: Exception) {
            return log("ERROR preparing fixture: ${e.javaClass.simpleName}: ${e.message}")
        }
        log("files=${request.files.map { "${it.displayName ?: it.file.name} (${it.mimeType})" }} text=${request.text?.length ?: 0} chars")

        if (prompt != null) log("clipboard: ${PromptClipboard(this).copy(prompt)}")

        val result = IntentDispatcher(TargetResolver(this)).dispatch(this, request, destination)
        log("RESULT $result")
        if (result is DispatchResult.Sent) finish()
    }

    private fun prepare(format: String, fixture: String, prompt: String?): DeliveryRequest {
        require(!fixture.contains('/')) { "fixture is a file name in assets/fixtures/" }
        val dir = ShareFileProvider.newDeliveryDir(this, "probe-${System.currentTimeMillis()}")
        val zip = File(dir, fixture)
        assets.open("fixtures/$fixture").use { input -> zip.outputStream().use { input.copyTo(it) } }
        if (format == "zip" || format == "octet") {
            val mime = if (format == "zip") "application/zip" else "application/octet-stream"
            return DeliveryRequest(listOf(OutgoingFile(zip, mime)), text = prompt)
        }

        val unpacked = File(dir, "unpacked").apply { mkdirs() }
        val paths = WeChatArchive.extract(zip, unpacked)
        val files = paths.map { File(unpacked, it) }.filter { it.isFile }
        val txt = files.filter { it.extension.equals("txt", ignoreCase = true) }
        val images = files.filter { imageMime(it) != null }
        fun outgoingTxt() = txt.map { OutgoingFile(it, "text/plain") }
        fun outgoingImages() = images.map { OutgoingFile(it, imageMime(it)!!) }
        return when (format) {
            "txt" -> DeliveryRequest(outgoingTxt(), text = prompt)
            "images" -> DeliveryRequest(outgoingImages(), text = prompt)
            "mixed" -> DeliveryRequest(outgoingTxt() + outgoingImages(), text = prompt)
            "inline" -> {
                val body = txt.joinToString("\n\n") { it.readText() }
                DeliveryRequest(emptyList(), text = listOfNotNull(prompt, body).joinToString("\n\n"))
            }
            else -> throw IllegalArgumentException("unknown format $format")
        }
    }

    private fun imageMime(file: File): String? = when (file.extension.lowercase()) {
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "gif" -> "image/gif"
        "webp" -> "image/webp"
        "heic" -> "image/heic"
        else -> null
    }

    // MARK: import

    private fun runImport(relative: String, collect: Boolean) {
        val root = getExternalFilesDir(null) ?: return log("ERROR no external files dir")
        val file = File(root, relative)
        val inside = runCatching { file.canonicalPath.startsWith(root.canonicalPath + File.separator) }.getOrDefault(false)
        if (!inside) return log("ERROR $relative is outside ${root.path}")
        if (!file.isFile) return log("ERROR not a file: ${file.path}")
        log("import ${file.name} (${file.length()} B) collect=$collect")

        val item = object : ShareItem.Stream {
            override val mimeType: String? = when (file.extension.lowercase()) {
                "zip" -> "application/zip"
                "txt" -> "text/plain"
                else -> imageMime(file) ?: "application/octet-stream"
            }
            override val loadStrategy = LoadStrategy.FILE_URL
            override fun displayName(): String = file.name
            override fun open(): InputStream = file.inputStream()
        }
        val importer = (application as App).container.uriImporter
        lifecycleScope.launch {
            when (val outcome = importer.import(listOf(item), collect)) {
                is ImportOutcome.Saved -> log(
                    "RESULT Saved batch=${outcome.batchId} items=${outcome.items.size} " +
                        "archives=${outcome.archives} records=${outcome.records.size} dir=${outcome.directory.path}",
                )
                is ImportOutcome.Failed -> log("RESULT Failed ${outcome.failure}")
            }
        }
    }

    private companion object {
        const val TAG = "WBProbe"
    }
}
