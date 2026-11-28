package com.seif.wassel

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.EncodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import java.util.concurrent.Executors

fun qrBitmap(text: String, px: Int = 720): Bitmap {
    val hints = mapOf(EncodeHintType.MARGIN to 1, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, px, px, hints)
    val bmp = Bitmap.createBitmap(px, px, Bitmap.Config.ARGB_8888)
    val pix = IntArray(px * px)
    for (y in 0 until px) for (x in 0 until px) pix[y * px + x] = if (m[x, y]) 0xFF0A0E1A.toInt() else 0xFFFFFFFF.toInt()
    bmp.setPixels(pix, 0, px, 0, 0, px, px)
    return bmp
}

/** Full-screen QR scanner dialog; calls onCode once per scanned payload. */
@Composable
fun ScannerOverlay(onCode: (String) -> Unit, onClose: () -> Unit) {
    val ctx = LocalContext.current
    var granted by remember { mutableStateOf(ContextCompat.checkSelfPermission(ctx, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted = it }
    LaunchedEffect(Unit) { if (!granted) launcher.launch(Manifest.permission.CAMERA) }
    androidx.compose.ui.window.Dialog(onDismissRequest = onClose, properties = androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            if (granted) CameraScan(onCode) else Column(Modifier.align(Alignment.Center).padding(30.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Text("الكاميرا مطلوبة عشان تمسح الكود", color = Color.White, style = MaterialTheme.typography.titleMedium)
                Spacer(Modifier.height(12.dp))
                Button(onClick = { launcher.launch(Manifest.permission.CAMERA) }) { Text("اسمح بالكاميرا") }
            }
            Box(Modifier.align(Alignment.Center).size(250.dp).border(3.dp, Accent, RoundedCornerShape(24.dp)))
            Text("صوّب الكاميرا على كود المستلم", color = Color.White, style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.align(Alignment.TopCenter).statusBarsPadding().padding(24.dp))
            OutlinedButton(onClick = onClose, shape = RoundedCornerShape(14.dp),
                modifier = Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(20.dp)) {
                Text("إلغاء", color = Color.White)
            }
        }
    }
}

@Composable
private fun CameraScan(onCode: (String) -> Unit) {
    val owner = LocalLifecycleOwner.current
    val exec = remember { Executors.newSingleThreadExecutor() }
    val last = remember { longArrayOf(0L) }
    AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
        val pv = PreviewView(c).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE }
        val fut = ProcessCameraProvider.getInstance(c)
        fut.addListener({
            try {
                val prov = fut.get()
                val prev = Preview.Builder().build().also { it.setSurfaceProvider(pv.surfaceProvider) }
                val ana = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                val reader = MultiFormatReader().apply { setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE), DecodeHintType.TRY_HARDER to true)) }
                ana.setAnalyzer(exec) { img ->
                    try {
                        val pl = img.planes[0]; val buf = pl.buffer; val data = ByteArray(buf.remaining()); buf.get(data)
                        val src = PlanarYUVLuminanceSource(data, pl.rowStride, img.height, 0, 0, img.width, img.height, false)
                        val res = reader.decodeWithState(BinaryBitmap(HybridBinarizer(src)))
                        val now = System.currentTimeMillis()
                        if (now - last[0] > 1500) { last[0] = now; android.os.Handler(android.os.Looper.getMainLooper()).post { onCode(res.text) } }
                    } catch (e: Throwable) { } finally { reader.reset(); img.close() }
                }
                prov.unbindAll()
                prov.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, prev, ana)
            } catch (e: Throwable) { android.util.Log.e("Wassel", "camera", e) }
        }, ContextCompat.getMainExecutor(c))
        pv
    })
}
