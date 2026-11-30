package com.jurisgames.qr

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import com.google.zxing.BarcodeFormat
import java.io.File
import kotlin.concurrent.thread

class MainActivity : ComponentActivity() {
    private var onScanned: ((Pair<String, BarcodeFormat>?) -> Unit)? = null
    private var onPicture: ((Bitmap?) -> Unit)? = null
    private var pendingSave: Pair<ByteArray, (Boolean) -> Unit>? = null
    private val start = mutableStateOf<Pair<Screen, String?>>(Screen.Home to null)
    /** The camera was refused (UX review U-Q6): Home shows why and how to fix it, instead of a passing line. */
    private val cameraRefused = mutableStateOf(false)
    private lateinit var history: History

    private val scanner = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        val text = r.data?.getStringExtra("text")
        val format = r.data?.getStringExtra("format")?.let { runCatching { BarcodeFormat.valueOf(it) }.getOrNull() } ?: BarcodeFormat.QR_CODE
        val cb = onScanned
        // U-Q4: after a rotation or Android ending the app behind the camera, this is a new activity with no
        // callback: the scan still opens (and is kept), never dropped.
        if (cb != null) cb(text?.let { it to format })
        else if (text != null) {
            history.add(text, Payload.of(text, format).kind, format.name, made = false)
            start.value = Screen.Result(text, format) to null
        }
        if (r.data?.getBooleanExtra("denied", false) == true) cameraRefused.value = true
    }
    /** "Allow the camera" on Home: asks again while Android still shows the question, else this app's settings page. */
    private val askCamera = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        cameraRefused.value = !granted
        if (granted) scanner.launch(Intent(this, ScanActivity::class.java))
    }

    private fun allowCamera() {
        if (shouldShowRequestPermissionRationale(android.Manifest.permission.CAMERA)) askCamera.launch(android.Manifest.permission.CAMERA)
        else runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", packageName, null)))
        }
    }

    override fun onResume() {
        super.onResume()
        // back from the phone's settings with the camera allowed: the note goes away
        if (cameraRefused.value && checkSelfPermission(android.Manifest.permission.CAMERA) == android.content.pm.PackageManager.PERMISSION_GRANTED) cameraRefused.value = false
    }
    // Q2-5: a picked picture is decoded off the main thread (a huge one would freeze the app).
    private val picker = registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        val cb = onPicture
        onPicture = null
        if (uri == null) cb?.invoke(null)
        else if (cb != null) thread(name = "picked-picture") { val b = load(uri); runOnUiThread { if (!isDestroyed) cb(b) } }
        // APP-RULES 285: nobody waiting = Android recreated the app while the picker was open. A code in the picture opens
        // like a scan (kept in the history); a picture without one was a logo for the code being made, which went with it.
        else thread(name = "picked-picture") {
            val f = load(uri)?.let { Decode.fromBitmap(it) }
            if (f != null) runOnUiThread {
                history.add(f.text, Payload.of(f.text, f.format).kind, f.format.name, made = false)
                start.value = Screen.Result(f.text, f.format) to null
            }
        }
    }
    // U-Q25: a backup to restore, read off the main thread and never more than the history could hold (8 MB)
    private var onText: ((String?) -> Unit)? = null
    private val opener = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val cb = onText
        onText = null
        if (uri == null) { cb?.invoke(null); return@registerForActivityResult }
        thread(name = "restore-file") {
            val text = runCatching {
                contentResolver.openInputStream(uri)?.use { s ->
                    // readNBytes is Android 13+; this app runs from Android 8
                    val out = java.io.ByteArrayOutputStream()
                    val buf = ByteArray(64 * 1024)
                    while (out.size() <= History.MAX_IMPORT_CHARS) { val n = s.read(buf); if (n < 0) break; out.write(buf, 0, n) }
                    if (out.size() > History.MAX_IMPORT_CHARS) "" else out.toString("UTF-8")
                }
            }.getOrNull()
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                if (cb != null) cb(text)
                // APP-RULES 285: the answer came to a fresh start: the restore still happens and says what it did
                else if (text != null) {
                    val n = history.restoreFrom(text)
                    android.widget.Toast.makeText(this, if (n == null) tr("That file isn't a QR history backup.") else if (n == 1) tr("Restored: 1 added") else tr("Restored: {n} added", "n" to n), android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }
    /** APP-RULE 226: the bytes waiting for the "Save as" picker, also on disk: Android may close the app meanwhile. */
    private val pendingFile get() = File(filesDir, "pending-save")

    private val saver = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        val waiting = pendingSave
        val bytes = waiting?.first ?: pendingFile.takeIf { it.exists() }?.let { runCatching { it.readBytes() }.getOrNull() }
        pendingSave = null
        pendingFile.delete()
        if (uri == null) { waiting?.second?.invoke(false); return@registerForActivityResult }
        val ok = bytes != null && runCatching { contentResolver.openOutputStream(uri, "wt")!!.use { it.write(bytes) } }.isSuccess
        // never an empty file (APP-RULE 226), but never someone's older file either: only one we began writing or an empty one (S4-3)
        if (!ok && (bytes != null || runCatching { contentResolver.openAssetFileDescriptor(uri, "r")!!.use { it.length == 0L } }.getOrDefault(false))) runCatching { android.provider.DocumentsContract.deleteDocument(contentResolver, uri) }
        // after Android closed the app while the picker was open nobody waits for the answer: say it here
        waiting?.second?.invoke(ok) ?: android.widget.Toast.makeText(this, if (ok) tr("Saved") else tr("Couldn't save it"), android.widget.Toast.LENGTH_LONG).show()
    }

    private fun load(uri: Uri): Bitmap? = loadPicture(this, uri)

    // APP-RULES 216: the activity keeps running through rotation and dark mode (configChanges in the manifest), so the
    // bars' colours are set again here instead of by a fresh start
    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        enableEdgeToEdge()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        history = History.Shared.of(filesDir)
        Actions.clearExports(this)
        val version = runCatching { packageManager.getPackageInfo(packageName, 0).versionName }.getOrNull() ?: ""
        // Safety round 6 Q8: a shared picture is read once, not again after a rotation or a theme change.
        // Not again when reopened from Recents: Android hands the old share back then (Q2-6).
        if (savedInstanceState == null && (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY) == 0) handleShared(intent)
        val env = Env(
            history = history,
            version = version,
            scan = { cb -> onScanned = cb; scanner.launch(Intent(this, ScanActivity::class.java)) },
            pickPicture = { cb -> onPicture = cb; picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
            saveFile = { name, _, bytes, done -> pendingSave = bytes to done; runCatching { pendingFile.writeBytes(bytes) }; saver.launch(name) },
            openText = { cb -> onText = cb; opener.launch(arrayOf("text/plain", "text/csv", "text/comma-separated-values", "application/octet-stream")) },
            cameraRefused = cameraRefused,
            allowCamera = ::allowCamera,
        )
        // APP-RULES 284 (Cambia U-C3 sweep): Back with no step left inside the app sends it to the background instead
        // of finishing it (Android 9-11 dropped what was on screen). Added before setContent, so the screens'
        // BackHandlers (added later) still go first.
        onBackPressedDispatcher.addCallback(this, object : androidx.activity.OnBackPressedCallback(true) {
            override fun handleOnBackPressed() { moveTaskToBack(true) }
        })
        setContent {
            QrTheme {
                val (screen, note) = start.value
                androidx.compose.runtime.key(screen, note) { QrApp(env, screen, note) }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleShared(intent)
    }

    /**
     * A picture shared to QR from another app (a screenshot, a photo): its code is read here, on this phone, off the
     * main thread, into the one history the app uses. The intent is marked handled so it is never read twice.
     */
    private fun handleShared(intent: Intent?) {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("image/") != true) return
        @Suppress("DEPRECATION") val uri = (if (Build.VERSION.SDK_INT >= 33) intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri::class.java) else intent.getParcelableExtra(Intent.EXTRA_STREAM)) ?: return
        intent.action = null
        thread(name = "shared-picture") {
            val found = load(uri)?.let { Decode.fromBitmap(it) }
            runOnUiThread {
                start.value = if (found == null) Screen.Home to tr("No code found in this picture.") else {
                    history.add(found.text, Payload.of(found.text, found.format).kind, found.format.name, made = false)
                    Screen.Result(found.text, found.format) to null
                }
            }
        }
    }
}

/** A picture as a software bitmap, at most 2000 px on its long side (enough to read any code in it). */
fun loadPicture(ctx: android.content.Context, uri: Uri): Bitmap? = with(ctx) { runCatching {
        val b = if (Build.VERSION.SDK_INT >= 28) {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(contentResolver, uri)) { d, info, _ ->
                d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                val long = maxOf(info.size.width, info.size.height)
                if (long > 2000) d.setTargetSize(info.size.width * 2000 / long, info.size.height * 2000 / long)
            }
        } else {
            // Safety round 6 Q8: Android 8.0/8.1 get a size cap too (a huge picture would run the app out of memory).
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > 2000) sample *= 2
            contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample }) }
        }
        b!!.copy(Bitmap.Config.ARGB_8888, false)
    }.getOrNull()
}
