package com.screenai.assistant

import com.screenai.assistant.ai.AiRouter

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.net.Uri
import android.os.Bundle
import android.util.Size
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageCapture
import androidx.camera.core.ImageCaptureException
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.screenai.assistant.ai.GeminiClient
import com.screenai.assistant.ai.ImageOptimizer
import com.screenai.assistant.ai.Prompts
import com.screenai.assistant.ai.friendly
import com.screenai.assistant.docs.DocExporter
import com.screenai.assistant.docs.Library
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max

/** Camera "Look": point the back or front camera at the world and ask Gemini about it. */
class LookActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.statusBarColor = android.graphics.Color.BLACK
        setContent { ScreenAITheme { LookScreen(onClose = { finish() }) } }
    }

    override fun onStop() {
        Speaker.stop()
        super.onStop()
    }
}

private enum class Lens(
    val emoji: String,
    val label: String,
    val prompt: String,
    val doc: Boolean = false,
    val thinking: String? = null
) {
    DESCRIBE("👁", "Describe", Prompts.LOOK_DESCRIBE),
    READ("🔤", "Read text", Prompts.LOOK_READ),
    IDENTIFY("🔎", "Identify", Prompts.LOOK_IDENTIFY),
    HOMEWORK("🧮", "Homework", Prompts.LOOK_HOMEWORK, thinking = "medium"),
    TRANSLATE("🌐", "Translate", Prompts.LOOK_TRANSLATE),
    SCAN("📄", "Scan to doc", Prompts.SCAN_DOC, doc = true),
    NOTES("📝", "Notes", Prompts.PHOTO_NOTES, doc = true),
    STUDY("🎓", "Study sheet", Prompts.PHOTO_STUDY, doc = true),
    CODE("💻", "Code → run", Prompts.LOOK_CODE),
    ASK("💬", "Ask", "")
}

private class Shot(val img: ImageOptimizer.Optimized, val thumb: Bitmap?)

private const val MAX_PAGES = 12

@Composable
private fun LookScreen(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()

    var granted by remember {
        mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED)
    }
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) permLauncher.launch(Manifest.permission.CAMERA) }

    var lens by remember { mutableStateOf(Lens.DESCRIBE) }
    var back by remember { mutableStateOf(true) }
    var multi by remember { mutableStateOf(false) }
    val shots = remember { mutableStateListOf<Shot>() }
    var inResult by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(false) }
    var answer by remember { mutableStateOf<String?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var cameraError by remember { mutableStateOf<String?>(null) }
    var askNow by remember { mutableStateOf(false) }
    var question by remember { mutableStateOf("") }
    var followUp by remember { mutableStateOf("") }

    val capture = remember {
        ImageCapture.Builder()
            .setCaptureMode(ImageCapture.CAPTURE_MODE_MINIMIZE_LATENCY)
            .setResolutionSelector(
                ResolutionSelector.Builder()
                    .setResolutionStrategy(
                        ResolutionStrategy(Size(1600, 1200), ResolutionStrategy.FALLBACK_RULE_CLOSEST_HIGHER_THEN_LOWER)
                    )
                    .build()
            )
            .build()
    }

    fun ask(prompt: String, system: String, thinking: String?, doc: Boolean, label: String) {
        if (shots.isEmpty()) return
        val imgs = shots.map { it.img }
        loading = true
        error = null
        answer = null
        scope.launch {
            val key = AiRouter.keyOrLocal(ctx)
            if (key.isBlank()) {
                loading = false
                error = "Add your Gemini API key in Settings first."
                return@launch
            }
            val full = (if (imgs.size > 1) Prompts.multiPage(imgs.size) else "") + prompt
            val result = AiRouter.client(ctx, AiRouter.Origin.GENERAL).generate(
                prompt = full,
                system = system,
                image = imgs[0].bytes,
                mimeType = imgs[0].mimeType,
                thinkingLevel = thinking,
                maxOutputTokens = if (doc) 8192 else 4096,
                extraImages = imgs.drop(1).map { it.bytes }
            )
            loading = false
            result
                .onSuccess { raw ->
                    answer = raw
                    if (Prefs.history(ctx)) Library.add(ctx, label, raw)
                }
                .onFailure { error = it.friendly() }
        }
    }

    fun runLens(l: Lens) {
        if (l == Lens.ASK) {
            askNow = true
            answer = null
            error = null
        } else {
            askNow = false
            ask(l.prompt, if (l.doc) Prompts.DOC_SYSTEM else Prompts.LOOK_SYSTEM, l.thinking, l.doc, "Camera · " + l.label)
        }
    }

    fun onShot(bmp: Bitmap) {
        scope.launch {
            val opt = withContext(Dispatchers.Default) { ImageOptimizer.optimize(bmp) }
            val thumb = withContext(Dispatchers.Default) { decodeThumb(opt.bytes) }
            shots.add(Shot(opt, thumb))
            if (Prefs.autoSavePhotos(ctx)) {
                val n = shots.size
                scope.launch(Dispatchers.IO) { runCatching { DocExporter.saveToGallery(ctx, opt.bytes, opt.mimeType, n) } }
            }
            if (!multi) {
                inResult = true
                runLens(lens)
            }
        }
    }

    fun clearAll() {
        shots.clear()
        inResult = false
        answer = null
        error = null
        loading = false
        askNow = false
        question = ""
        followUp = ""
        Speaker.stop()
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) {
            scope.launch {
                val bmp = withContext(Dispatchers.IO) { decodeUri(ctx, uri) }
                if (bmp != null) onShot(bmp) else cameraError = "Couldn't open that image."
            }
        }
    }

    fun shoot() {
        if (shots.size >= MAX_PAGES) {
            cameraError = "That's the maximum of $MAX_PAGES pages. Tap Review to continue."
            return
        }
        capture.takePicture(
            ContextCompat.getMainExecutor(ctx),
            object : ImageCapture.OnImageCapturedCallback() {
                override fun onCaptureSuccess(imageProxy: ImageProxy) {
                    try {
                        val rotation = imageProxy.imageInfo.rotationDegrees
                        var bmp = imageProxy.toBitmap()
                        if (rotation != 0) {
                            val m = Matrix().apply { postRotate(rotation.toFloat()) }
                            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
                            if (rotated !== bmp) bmp.recycle()
                            bmp = rotated
                        }
                        onShot(bmp)
                    } catch (t: Throwable) {
                        cameraError = "Couldn't read the photo: ${t.message}"
                    } finally {
                        imageProxy.close()
                    }
                }

                override fun onError(exception: ImageCaptureException) {
                    cameraError = "Capture failed: ${exception.message}"
                }
            }
        )
    }

    BackHandler(enabled = inResult) { inResult = false }

    Box(Modifier.fillMaxSize().background(if (!inResult) Color.Black else MaterialTheme.colorScheme.background)) {
        if (!inResult) {
            // ------------------------------------------------------------ camera stage
            if (granted) {
                CameraPreview(back, capture, { cameraError = it }, Modifier.fillMaxSize())
            } else {
                Column(
                    Modifier.fillMaxSize().padding(32.dp),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally
                ) {
                    Text("Camera permission is needed to look around.", color = Color.White, fontSize = 16.sp)
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = { permLauncher.launch(Manifest.permission.CAMERA) }) { Text("Allow camera") }
                    TextButton(onClick = { openAppSettings(ctx) }) { Text("Open app settings") }
                    TextButton(onClick = { picker.launch("image/*") }) { Text("Or pick a photo from your gallery") }
                }
            }

            Row(
                Modifier.fillMaxWidth().statusBarsPadding().padding(12.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                RoundIcon("✕") { clearAll(); onClose() }
                Spacer(Modifier.weight(1f))
                Text(
                    if (multi) "Multi-page ON" else "Single photo",
                    color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium,
                    modifier = Modifier
                        .clip(RoundedCornerShape(50))
                        .background(if (multi) Violet else Color.Black.copy(alpha = 0.5f))
                        .clickable {
                            multi = !multi
                            if (multi && lens == Lens.DESCRIBE) lens = Lens.SCAN
                        }
                        .padding(horizontal = 14.dp, vertical = 10.dp)
                )
                Spacer(Modifier.weight(1f))
                RoundIcon("🖼") { picker.launch("image/*") }
                Spacer(Modifier.width(10.dp))
                RoundIcon(if (back) "🤳" else "📷") { back = !back }
            }

            Column(
                Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom = 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                cameraError?.let {
                    Text(it, color = Color(0xFFFF8A80), fontSize = 13.sp, modifier = Modifier.padding(horizontal = 24.dp, vertical = 6.dp))
                }
                if (shots.isNotEmpty()) {
                    Row(
                        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (s in shots) {
                                s.thumb?.let {
                                    Image(
                                        bitmap = it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                                        modifier = Modifier.size(width = 42.dp, height = 56.dp).clip(RoundedCornerShape(8.dp))
                                    )
                                }
                            }
                        }
                        Spacer(Modifier.width(10.dp))
                        Button(
                            onClick = { inResult = true; runLens(lens) },
                            shape = RoundedCornerShape(50)
                        ) { Text("Review (${shots.size}) →") }
                    }
                }
                LensChips(lens, { lens = it }, onDark = true)
                Spacer(Modifier.height(16.dp))
                Box(
                    Modifier.size(78.dp).border(4.dp, Color.White, CircleShape).padding(7.dp)
                        .clip(CircleShape).background(Color.White).clickable(enabled = granted) { cameraError = null; shoot() }
                )
                Spacer(Modifier.height(6.dp))
                Text(
                    (if (back) "Back camera" else "Front camera") + "  ·  " + lens.emoji + " " + lens.label +
                        (if (multi) "  ·  tap to add pages" else ""),
                    color = Color.White.copy(alpha = 0.85f), fontSize = 12.sp
                )
            }
        } else {
            // ------------------------------------------------------------ result stage
            Column(
                Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    TextButton(onClick = { inResult = false; multi = true }) { Text("＋ Add page", fontSize = 15.sp) }
                    Spacer(Modifier.weight(1f))
                    TextButton(onClick = { clearAll() }) { Text("New") }
                    TextButton(onClick = { clearAll(); onClose() }) { Text("Close") }
                }
                Row(
                    Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 16.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    shots.forEachIndexed { index, s ->
                        Box {
                            s.thumb?.let {
                                Image(
                                    bitmap = it.asImageBitmap(), contentDescription = null, contentScale = ContentScale.Crop,
                                    modifier = Modifier
                                        .size(width = if (shots.size == 1) 220.dp else 96.dp, height = if (shots.size == 1) 220.dp else 128.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                )
                            }
                            Text(
                                "${index + 1}", color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Bold,
                                modifier = Modifier.align(Alignment.BottomStart).padding(6.dp)
                                    .clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).padding(horizontal = 7.dp, vertical = 2.dp)
                            )
                            Text(
                                "✕", color = Color.White, fontSize = 13.sp,
                                modifier = Modifier.align(Alignment.TopEnd).padding(4.dp)
                                    .clip(CircleShape).background(Color.Black.copy(alpha = 0.6f)).clickable {
                                        shots.removeAt(index)
                                        answer = null
                                        if (shots.isEmpty()) inResult = false
                                    }.padding(horizontal = 8.dp, vertical = 3.dp)
                            )
                        }
                    }
                }
                LensChips(lens, { lens = it; runLens(it) }, onDark = false)

                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (askNow && !loading && answer == null) {
                        val speakQuestion = rememberVoiceInput { question = if (question.isBlank()) it else question.trimEnd() + " " + it }
                        OutlinedTextField(
                            value = question,
                            onValueChange = { question = it },
                            trailingIcon = { TextButton(onClick = speakQuestion) { Text("🎤") } },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("What do you want to know?") },
                            minLines = 2,
                            shape = RoundedCornerShape(14.dp)
                        )
                        Button(
                            onClick = {
                                val q = question.trim()
                                if (q.isNotEmpty()) ask(Prompts.photoQuestion(q), Prompts.LOOK_SYSTEM, null, false, "Camera · Ask")
                            },
                            enabled = question.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text("Ask") }
                    }

                    if (loading) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(Modifier.size(22.dp), strokeWidth = 2.5.dp)
                            Spacer(Modifier.width(12.dp))
                            Text(
                                if (shots.size > 1) "Reading ${shots.size} pages…" else "Thinking…",
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }

                    error?.let {
                        Card(shape = RoundedCornerShape(16.dp), colors = CardDefaults.cardColors(containerColor = Color(0xFFFFEDEB))) {
                            Column(Modifier.padding(16.dp)) {
                                Text(it, color = Color(0xFF5A1A14), fontSize = 14.sp)
                                TextButton(onClick = { runLens(lens) }) { Text("Try again") }
                            }
                        }
                    }

                    answer?.let { a ->
                        if (lens == Lens.CODE) {
                            Button(
                                onClick = {
                                    val (lg, cd) = Prompts.parseCode(a)
                                    ctx.startActivity(
                                        Intent(ctx, CodeLabActivity::class.java)
                                            .putExtra(CodeLabActivity.EXTRA_LANG, lg)
                                            .putExtra(CodeLabActivity.EXTRA_CODE, cd)
                                            .putExtra(CodeLabActivity.EXTRA_RUN, true)
                                    )
                                },
                                modifier = Modifier.fillMaxWidth(), shape = RoundedCornerShape(14.dp)
                            ) { Text("▶  Open in Code Lab and run") }
                        }
                        Card(
                            shape = RoundedCornerShape(18.dp),
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                        ) {
                            androidx.compose.foundation.text.selection.SelectionContainer {
                                Text(
                                    Prompts.tidy(a),
                                    modifier = Modifier.padding(18.dp),
                                    fontSize = 15.5.sp, lineHeight = 23.sp,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                        ResultActions(text = a)

                        val speakFollowUp = rememberVoiceInput { followUp = if (followUp.isBlank()) it else followUp.trimEnd() + " " + it }
                        OutlinedTextField(
                            value = followUp,
                            onValueChange = { followUp = it },
                            trailingIcon = { TextButton(onClick = speakFollowUp) { Text("🎤") } },
                            modifier = Modifier.fillMaxWidth(),
                            label = { Text("Ask a follow-up") },
                            shape = RoundedCornerShape(14.dp)
                        )
                        OutlinedButton(
                            onClick = {
                                val q = followUp.trim()
                                if (q.isNotEmpty()) {
                                    followUp = ""
                                    ask(Prompts.photoQuestion(q), Prompts.LOOK_SYSTEM, null, false, "Camera · Ask")
                                }
                            },
                            enabled = followUp.isNotBlank(),
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp)
                        ) { Text("Send") }
                    }

                    PhotoActions(shots.map { it.img.bytes })
                    PinTools(shots.firstOrNull()?.img?.bytes)
                }
            }
        }
    }
}

/** Save the raw photos (no AI) as one PDF or Word file, one photo per page. */
@Composable
private fun PhotoActions(photos: List<ByteArray>) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<DocExporter.Saved?>(null) }
    var note by remember { mutableStateOf<String?>(null) }

    fun toGallery() {
        if (busy || photos.isEmpty()) return
        busy = true
        note = "Saving to gallery…"
        scope.launch {
            try {
                withContext(Dispatchers.IO) { photos.forEachIndexed { i, b -> DocExporter.saveToGallery(ctx, b, "image/jpeg", i + 1) } }
                note = "Saved ${photos.size} photo(s) to Pictures/ProtoAI"
            } catch (t: Throwable) {
                note = "Couldn't save: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    fun export(format: DocExporter.Format) {
        if (busy || photos.isEmpty()) return
        busy = true
        note = "Creating ${format.ext.uppercase()}…"
        scope.launch {
            try {
                val s = withContext(Dispatchers.IO) { DocExporter.exportPhotos(ctx, photos, format) }
                saved = s
                note = "Saved to ${s.where}"
            } catch (t: Throwable) {
                saved = null
                note = "Couldn't save: ${t.message ?: t.javaClass.simpleName}"
            } finally {
                busy = false
            }
        }
    }

    SectionCard(if (photos.size > 1) "Save the ${photos.size} photos as one file" else "Save the photo as a file") {
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { export(DocExporter.Format.PDF) }, enabled = !busy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("🖼 Photos → PDF") }
            Button(onClick = { export(DocExporter.Format.DOCX) }, enabled = !busy, modifier = Modifier.weight(1f), shape = RoundedCornerShape(12.dp)) { Text("🖼 Photos → Word") }
        }
        OutlinedButton(onClick = { toGallery() }, enabled = !busy, modifier = Modifier.fillMaxWidth().padding(top = 8.dp), shape = RoundedCornerShape(12.dp)) { Text("🖼 Save photos to gallery") }
        note?.let { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 6.dp)) }
        saved?.let { s ->
            Row {
                TextButton(onClick = { DocExporter.open(ctx, s) }) { Text("Open") }
                TextButton(onClick = { DocExporter.share(ctx, s) }) { Text("Share") }
            }
        }
    }
}

private fun decodeThumb(bytes: ByteArray): Bitmap? =
    try {
        BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = 2 })
    } catch (t: Throwable) {
        null
    }

@Composable
private fun CameraPreview(back: Boolean, capture: ImageCapture, onError: (String) -> Unit, modifier: Modifier) {
    val ctx = LocalContext.current
    val owner = LocalLifecycleOwner.current
    val previewView = remember {
        PreviewView(ctx).apply { scaleType = PreviewView.ScaleType.FILL_CENTER }
    }
    DisposableEffect(back, owner) {
        val future = ProcessCameraProvider.getInstance(ctx)
        var provider: ProcessCameraProvider? = null
        future.addListener({
            try {
                val p = future.get()
                provider = p
                val preview = Preview.Builder().build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val selector = if (back) CameraSelector.DEFAULT_BACK_CAMERA else CameraSelector.DEFAULT_FRONT_CAMERA
                p.unbindAll()
                p.bindToLifecycle(owner, selector, preview, capture)
            } catch (t: Throwable) {
                onError("Camera error: ${t.message ?: "couldn't start this camera"}")
            }
        }, ContextCompat.getMainExecutor(ctx))
        onDispose {
            try {
                provider?.unbindAll()
            } catch (t: Throwable) {
            }
        }
    }
    AndroidView(factory = { previewView }, modifier = modifier)
}

@Composable
private fun RoundIcon(label: String, onClick: () -> Unit) {
    Box(
        Modifier.size(46.dp).clip(CircleShape).background(Color.Black.copy(alpha = 0.45f)).clickable { onClick() },
        contentAlignment = Alignment.Center
    ) { Text(label, fontSize = 20.sp, color = Color.White) }
}

@Composable
private fun LensChips(selected: Lens, onSelect: (Lens) -> Unit, onDark: Boolean) {
    Row(
        Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        for (l in Lens.values()) {
            val sel = l == selected
            val bg = when {
                sel -> Violet
                onDark -> Color.Black.copy(alpha = 0.5f)
                else -> MaterialTheme.colorScheme.surfaceVariant
            }
            Box(
                Modifier.clip(RoundedCornerShape(50)).background(bg).clickable { onSelect(l) }
                    .padding(horizontal = 14.dp, vertical = 9.dp)
            ) {
                Text(
                    l.emoji + " " + l.label,
                    color = if (sel || onDark) Color.White else MaterialTheme.colorScheme.onSurface,
                    fontSize = 14.sp, fontWeight = FontWeight.Medium
                )
            }
        }
    }
}

private fun decodeUri(ctx: Context, uri: Uri, maxEdge: Int = 1600): Bitmap? {
    return try {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (max(bounds.outWidth, bounds.outHeight) / sample > maxEdge * 2) sample *= 2
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val bmp = ctx.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) } ?: return null
        val orientation = ctx.contentResolver.openInputStream(uri)?.use {
            ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        } ?: ExifInterface.ORIENTATION_NORMAL
        val degrees = when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> 90f
            ExifInterface.ORIENTATION_ROTATE_180 -> 180f
            ExifInterface.ORIENTATION_ROTATE_270 -> 270f
            else -> 0f
        }
        if (degrees == 0f) {
            bmp
        } else {
            val m = Matrix().apply { postRotate(degrees) }
            val rotated = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            if (rotated !== bmp) bmp.recycle()
            rotated
        }
    } catch (t: Throwable) {
        null
    }
}
