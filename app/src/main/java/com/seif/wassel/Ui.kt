@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.seif.wassel

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.documentfile.provider.DocumentFile

/* ================= root ================= */

private val activeStages = setOf(Stage.Joining, Stage.Connecting, Stage.Transferring, Stage.Hosting, Stage.WaitingPeer, Stage.Receiving)

@Composable
fun Root() {
    val view = LocalView.current
    LaunchedEffect(St.stage) {
        val w = (view.context as? Activity)?.window ?: return@LaunchedEffect
        if (activeStages.contains(St.stage)) w.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else w.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            when (St.screen) {
                1 -> SendScreen()
                2 -> ReceiveScreen()
                else -> HomeScreen()
            }
        }
    }
}

/* ================= home ================= */

@Composable
fun HomeScreen() {
    Column(Modifier.fillMaxSize().statusBarsPadding().navigationBarsPadding().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(48.dp))
        Box(
            Modifier.size(96.dp).clip(RoundedCornerShape(28.dp)).background(Brush.linearGradient(listOf(Accent, Accent2))),
            contentAlignment = Alignment.Center,
        ) { Icon(Icons.Rounded.Bolt, null, tint = Color(0xFF04211F), modifier = Modifier.size(52.dp)) }
        Spacer(Modifier.height(18.dp))
        Text("وصّل", style = MaterialTheme.typography.displayLarge)
        Spacer(Modifier.height(6.dp))
        Text("نقل ملفات مباشر تليفون-لتليفون\nأسرع ما عتادك تقدر عليه — من غير نت", style = MaterialTheme.typography.bodyLarge, color = TextDim, textAlign = TextAlign.Center)
        Spacer(Modifier.height(20.dp))
        IdentityCard()
        Spacer(Modifier.weight(1f))
        BigAction("إرسال", "ابعت ملفات أو مجلدات كاملة", Icons.Rounded.Upload, Accent) { if (!Engine.isRunning()) St.stage = Stage.Idle; St.screen = 1 }
        Spacer(Modifier.height(14.dp))
        BigAction("استلام", "اعرض الكود واستقبل على طول", Icons.Rounded.Download, Accent2) { if (!Engine.isRunning()) St.stage = Stage.Idle; St.screen = 2 }
        Spacer(Modifier.weight(1f))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Rounded.WifiTethering, null, tint = TextDim, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            Text("هوتسبوت محلي 5GHz • 4 قنوات متوازية • استكمال بعد الانقطاع", style = MaterialTheme.typography.bodySmall, color = TextDim)
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun BigAction(title: String, sub: String, icon: ImageVector, color: Color, onClick: () -> Unit) {
    Button(onClick = onClick, shape = RoundedCornerShape(22.dp), colors = ButtonDefaults.buttonColors(containerColor = color, contentColor = Color(0xFF04211F)),
        modifier = Modifier.fillMaxWidth().height(76.dp)) {
        Icon(icon, null, modifier = Modifier.size(28.dp))
        Spacer(Modifier.width(12.dp))
        Column(horizontalAlignment = Alignment.Start) {
            Text(title, style = MaterialTheme.typography.titleLarge, color = Color(0xFF04211F))
            Text(sub, style = MaterialTheme.typography.bodySmall, color = Color(0xFF063B38))
        }
    }
}

@Composable
private fun IdentityCard() {
    val ctx = LocalContext.current
    var me by remember { mutableStateOf(Identity.get(ctx)) }
    Row(Modifier.clip(RoundedCornerShape(16.dp)).background(CardDark).padding(horizontal = 16.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Avatar(me.emoji, me.color, 40.dp)
        Spacer(Modifier.width(10.dp))
        Column {
            Text("ده انت", style = MaterialTheme.typography.bodySmall, color = TextDim)
            Text(me.name, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.width(12.dp))
        IconButton(onClick = { Identity.shuffle(ctx); me = Identity.get(ctx) }) {
            Icon(Icons.Rounded.Casino, "اسم وأفاتار جديد", tint = Accent)
        }
    }
}

/* ================= send ================= */

@Composable
fun SendScreen() {
    val ctx = LocalContext.current
    var scanning by remember { mutableStateOf(false) }
    val pickFiles = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris != null) addUris(ctx, uris)
    }
    val pickTree = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) addTree(ctx, uri)
    }
    if (scanning) ScannerOverlay(onCode = { code ->
        val p = LinkPayload.decode(code)
        if (p != null) { scanning = false; Engine.startSend(ctx, p) }
    }, onClose = { scanning = false })

    Scaffold(topBar = { TopBar("إرسال") { Engine.cancelSession(); St.screen = 0 } }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (St.stage) {
                Stage.Joining -> StatusCard("بيوصل بالشبكة…", "التليفون بيتصل بشبكة المستلم مباشرة")
                Stage.Connecting -> StatusCard("بيتحقق من الاتصال…", St.peerName)
                Stage.Transferring, Stage.Receiving -> TransferView(isSender = true) { Engine.cancelSession(); St.stage = Stage.Idle }
                Stage.Done -> DoneCard(isSender = true) { St.stage = Stage.Idle }
                Stage.Error -> ErrorCard(St.error, onRetry = { St.stage = Stage.Idle }, onBack = { St.stage = Stage.Idle; St.screen = 0 })
                else -> PickListCard(onFiles = { pickFiles.launch(arrayOf("*/*")) }, onFolder = { pickTree.launch(null) }) {
                    if (Picks.list.isNotEmpty()) scanning = true
                }
            }
        }
    }
}

private fun addUris(ctx: Context, uris: List<Uri>) {
    for (u in uris) {
        try { ctx.contentResolver.takePersistableUriPermission(u, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Throwable) {}
        var name = "file"; var size = 0L
        try {
            ctx.contentResolver.query(u, null, null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME); val si = c.getColumnIndex(OpenableColumns.SIZE)
                    if (ni >= 0) name = c.getString(ni) ?: name
                    if (si >= 0 && !c.isNull(si)) size = c.getLong(si)
                }
            }
        } catch (e: Throwable) {}
        val s = u.toString()
        if (Picks.list.none { it.uri == s }) Picks.list.add(Pick(s, Proto.safeName(name), size, ""))
    }
}

private fun addTree(ctx: Context, tree: Uri) {
    try { ctx.contentResolver.takePersistableUriPermission(tree, android.content.Intent.FLAG_GRANT_READ_URI_PERMISSION) } catch (e: Throwable) {}
    val root = DocumentFile.fromTreeUri(ctx, tree) ?: return
    val rootName = Proto.safeName(root.name ?: "folder")
    fun walk(d: DocumentFile, rel: String) {
        for (f in d.listFiles()) {
            try {
                if (f.isDirectory) walk(f, if (rel.isEmpty()) Proto.safeName(f.name ?: "folder") else rel + "/" + Proto.safeName(f.name ?: "folder"))
                else {
                    val u = f.uri.toString()
                    if (Picks.list.none { it.uri == u }) Picks.list.add(Pick(u, Proto.safeName(f.name ?: "file"), f.length(), rel))
                }
            } catch (e: Throwable) {}
        }
    }
    walk(root, rootName)
}

@Composable
private fun PickListCard(onFiles: () -> Unit, onFolder: () -> Unit, onNext: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedButton(onClick = onFiles, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.InsertDriveFile, null); Spacer(Modifier.width(6.dp)); Text("ملفات")
            }
            OutlinedButton(onClick = onFolder, shape = RoundedCornerShape(14.dp), modifier = Modifier.weight(1f)) {
                Icon(Icons.Rounded.FolderOpen, null); Spacer(Modifier.width(6.dp)); Text("مجلد كامل")
            }
            if (Picks.list.isNotEmpty()) OutlinedButton(onClick = { Picks.list.clear() }, shape = RoundedCornerShape(14.dp)) {
                Icon(Icons.Rounded.DeleteSweep, null)
            }
        }
        Spacer(Modifier.height(14.dp))
        if (Picks.list.isEmpty()) {
            Column(Modifier.fillMaxWidth().weight(1f), verticalArrangement = Arrangement.Center, horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(Icons.Rounded.TouchApp, null, tint = TextDim, modifier = Modifier.size(56.dp))
                Spacer(Modifier.height(12.dp))
                Text("اختار اللي هتبعته", style = MaterialTheme.typography.titleLarge)
                Text("ملفات من أي نوع، أو مجلد كامل بكل اللي جواه", style = MaterialTheme.typography.bodyMedium, color = TextDim)
            }
        } else {
            Text("${Picks.list.size} عنصر • " + Proto.fmtBytes(Picks.total()), style = MaterialTheme.typography.titleMedium, color = Accent)
            Spacer(Modifier.height(8.dp))
            LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                items(Picks.list.toList()) { p ->
                    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardDark).padding(horizontal = 14.dp, vertical = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Rounded.InsertDriveFile, null, tint = TextDim, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(10.dp))
                        Text((if (p.dir.isNotBlank()) p.dir + "/" else "") + p.name, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(Proto.fmtBytes(p.size), style = MaterialTheme.typography.bodySmall, color = TextDim)
                    }
                }
            }
        }
        Spacer(Modifier.height(14.dp))
        Button(onClick = onNext, enabled = Picks.list.isNotEmpty(), shape = RoundedCornerShape(18.dp),
            colors = ButtonDefaults.buttonColors(containerColor = Accent, contentColor = Color(0xFF04211F)), modifier = Modifier.fillMaxWidth().height(58.dp)) {
            Icon(Icons.Rounded.QrCodeScanner, null); Spacer(Modifier.width(10.dp))
            Text("امسح كود المستلم", style = MaterialTheme.typography.titleMedium)
        }
    }
}

/* ================= receive ================= */

@Composable
fun ReceiveScreen() {
    val ctx = LocalContext.current
    Scaffold(topBar = { TopBar("استلام") { Engine.cancelSession(); St.screen = 0 } }) { pad ->
        Box(Modifier.padding(pad).fillMaxSize()) {
            when (St.stage) {
                Stage.Hosting -> StatusCard("بنجهز الشبكة…", "بنفتح هوتسبوت محلي سريع")
                Stage.WaitingPeer -> WaitingCard()
                Stage.Receiving, Stage.Transferring -> TransferView(isSender = false) { Engine.cancelSession(); St.stage = Stage.Idle }
                Stage.Done -> DoneCard(isSender = false) { St.stage = Stage.Idle }
                Stage.Error -> ErrorCard(St.error, onRetry = { Engine.startReceive(ctx) }, onBack = { St.stage = Stage.Idle; St.screen = 0 })
                else -> Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Icon(Icons.Rounded.QrCode2, null, tint = Accent, modifier = Modifier.size(84.dp))
                    Spacer(Modifier.height(16.dp))
                    Text("جاهز تستلم؟", style = MaterialTheme.typography.headlineMedium)
                    Spacer(Modifier.height(6.dp))
                    Text("هنعرض كود QR — المرسل يمسحه والنقل يبدأ على طول.\nمفيش نت ولا حساب ولا إعلانات.", style = MaterialTheme.typography.bodyMedium, color = TextDim, textAlign = TextAlign.Center)
                    Spacer(Modifier.height(24.dp))
                    Button(onClick = { Engine.startReceive(ctx) }, shape = RoundedCornerShape(18.dp),
                        colors = ButtonDefaults.buttonColors(containerColor = Accent2), modifier = Modifier.fillMaxWidth().height(58.dp)) {
                        Text("اعرض الكود", style = MaterialTheme.typography.titleMedium)
                    }
                }
            }
        }
    }
}

@Composable
private fun WaitingCard() {
    val bmp = remember(St.qrText) { if (St.qrText.isEmpty()) null else qrBitmap(St.qrText) }
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Spacer(Modifier.height(10.dp))
        Text("امسح الكود ده من تليفون المرسل", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(16.dp))
        if (bmp != null) Image(bmp.asImageBitmap(), null, Modifier.size(260.dp).clip(RoundedCornerShape(20.dp)).background(Color.White).padding(10.dp))
        Spacer(Modifier.height(16.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(16.dp), strokeWidth = 2.dp, color = Accent)
            Spacer(Modifier.width(8.dp))
            Text("مستني المرسل يتصل…", style = MaterialTheme.typography.bodyMedium, color = TextDim)
        }
        Spacer(Modifier.height(10.dp))
        Text("الشبكة: " + St.netInfo, style = MaterialTheme.typography.bodySmall, color = TextDim)
        Spacer(Modifier.height(4.dp))
        Text("خلّي التطبيق مفتوح والشاشة شغالة", style = MaterialTheme.typography.bodySmall, color = TextDim)
    }
}

/* ================= shared cards ================= */

@Composable
private fun TopBar(title: String, onBack: () -> Unit) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().padding(horizontal = 8.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onBack) { Icon(Icons.Rounded.ArrowForward, "رجوع") }
        Text(title, style = MaterialTheme.typography.titleLarge)
    }
}

@Composable
private fun StatusCard(title: String, sub: String) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        CircularProgressIndicator(color = Accent)
        Spacer(Modifier.height(20.dp))
        Text(title, style = MaterialTheme.typography.titleLarge)
        if (sub.isNotBlank()) { Spacer(Modifier.height(6.dp)); Text(sub, style = MaterialTheme.typography.bodyMedium, color = TextDim) }
        Spacer(Modifier.height(28.dp))
        OutlinedButton(onClick = { Engine.cancelSession(); St.stage = Stage.Idle }, shape = RoundedCornerShape(14.dp)) { Text("إلغاء") }
    }
}

@Composable
private fun TransferView(isSender: Boolean, onCancel: () -> Unit) {
    @Suppress("UNUSED_EXPRESSION") St.uiTick
    val total = St.totalBytes
    val done = St.doneBytes
    val frac = if (total > 0) (done.toFloat() / total).coerceIn(0f, 1f) else 0f
    Column(Modifier.fillMaxSize().padding(20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).background(if (isSender) Accent.copy(alpha = 0.15f) else Accent2.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
                Icon(if (isSender) Icons.Rounded.Upload else Icons.Rounded.Download, null, tint = if (isSender) Accent else Accent2, modifier = Modifier.size(20.dp))
            }
            Spacer(Modifier.width(10.dp))
            Column(Modifier.weight(1f)) {
                Text(if (isSender) "بيبعت إلى " + St.peerName else "بيستلم من " + St.peerName, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(St.currentFile, style = MaterialTheme.typography.bodySmall, color = TextDim, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            Column(horizontalAlignment = Alignment.End) {
                Text(Proto.fmtSpeed(St.speedBps), style = MaterialTheme.typography.headlineMedium, color = Accent)
                Text(if (St.etaSec >= 0) "فاضل " + Proto.fmtEta(St.etaSec) else "…", style = MaterialTheme.typography.bodySmall, color = TextDim)
            }
        }
        Spacer(Modifier.height(16.dp))
        LinearProgressIndicator(progress = { frac }, modifier = Modifier.fillMaxWidth().height(10.dp).clip(RoundedCornerShape(6.dp)), color = Accent, trackColor = CardDark)
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text("${(frac * 100).toInt()}% • " + Proto.fmtBytes(done) + " / " + Proto.fmtBytes(total), style = MaterialTheme.typography.bodyMedium)
            Text("${St.doneFileCount}/${St.fileCount} ملف", style = MaterialTheme.typography.bodyMedium, color = TextDim)
        }
        if (St.skippedFiles > 0) {
            Spacer(Modifier.height(4.dp))
            Text("⚡ ${St.skippedFiles} ملف كان مستلم قبل كده — اتخطّى", style = MaterialTheme.typography.bodySmall, color = Warn)
        }
        Spacer(Modifier.height(14.dp))
        Text("الملفات", style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(6.dp))
        val ids = St.fileNames.keys.sorted()
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            items(ids) { id ->
                val sz = St.fileSizes[id] ?: 0L
                val got = St.perFile[id]?.get() ?: 0L
                val f = if (sz > 0) (got.toFloat() / sz).coerceIn(0f, 1f) else 1f
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(CardDark).padding(horizontal = 14.dp, vertical = 8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(St.fileNames[id] ?: "", Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(if (f >= 1f) "✓" else Proto.fmtBytes(got) + " / " + Proto.fmtBytes(sz), style = MaterialTheme.typography.bodySmall, color = if (f >= 1f) Accent else TextDim)
                    }
                    Spacer(Modifier.height(6.dp))
                    LinearProgressIndicator(progress = { f }, modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)), color = if (f >= 1f) Accent else Accent2, trackColor = Color(0xFF0A0E1A))
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onCancel, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) { Text("إلغاء النقل (هيكمل من حيث وقف لو جربت تاني)") }
    }
}

@Composable
private fun DoneCard(isSender: Boolean, onAgain: () -> Unit) {
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Box(Modifier.size(88.dp).clip(CircleShape).background(Accent.copy(alpha = 0.15f)), contentAlignment = Alignment.Center) {
            Icon(Icons.Rounded.CheckCircle, null, tint = Accent, modifier = Modifier.size(52.dp))
        }
        Spacer(Modifier.height(18.dp))
        Text(if (isSender) "اتبعت كله ✅" else "استلمت كله ✅", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(10.dp))
        Text("${St.fileCount} ملف • " + Proto.fmtBytes(St.totalBytes), style = MaterialTheme.typography.titleMedium)
        Text("في ${Proto.fmtEta(St.elapsedSec)} بمتوسط " + Proto.fmtSpeed(St.avgSpeedBps), style = MaterialTheme.typography.bodyLarge, color = Accent)
        if (!isSender) { Spacer(Modifier.height(6.dp)); Text("الملفات في Downloads/Wassel", style = MaterialTheme.typography.bodyMedium, color = TextDim) }
        Spacer(Modifier.height(24.dp))
        Button(onClick = onAgain, shape = RoundedCornerShape(16.dp), modifier = Modifier.fillMaxWidth().height(52.dp)) {
            Text(if (isSender) "إرسال تاني" else "استلام تاني")
        }
    }
}

@Composable
private fun ErrorCard(err: String, onRetry: () -> Unit, onBack: () -> Unit) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxSize().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        Icon(Icons.Rounded.ErrorOutline, null, tint = Bad, modifier = Modifier.size(64.dp))
        Spacer(Modifier.height(14.dp))
        Text("حصلت مشكلة", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(8.dp))
        Text(arabicError(err), style = MaterialTheme.typography.bodyLarge, textAlign = TextAlign.Center)
        if (err.isNotBlank() && !err.startsWith("location_off") && err != "timeout") {
            Spacer(Modifier.height(4.dp)); Text(err, style = MaterialTheme.typography.bodySmall, color = TextDim, textAlign = TextAlign.Center)
        }
        Spacer(Modifier.height(22.dp))
        if (err.startsWith("location_off")) {
            Button(onClick = { try { ctx.startActivity(Link.locationSettingsIntent()) } catch (e: Throwable) {} }, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(50.dp)) {
                Text("افتح إعدادات الموقع")
            }
            Spacer(Modifier.height(10.dp))
        }
        Button(onClick = onRetry, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth().height(50.dp)) { Text("حاول تاني — هيكمل من حيث وقف") }
        Spacer(Modifier.height(10.dp))
        OutlinedButton(onClick = onBack, shape = RoundedCornerShape(14.dp), modifier = Modifier.fillMaxWidth()) { Text("رجوع") }
    }
}

private fun arabicError(err: String): String = when {
    err.startsWith("location_off") -> "خدمة الموقع مقفولة. الهوتسبوت محتاجها شغالة (مش بنحدد مكانك، دي قاعدة أندرويد)."
    err.startsWith("hotspot_perm") || err.startsWith("join_perm") -> "محتاجين إذن الواي فاي/الموقع. امنحه من الإعدادات وجرب تاني."
    err.startsWith("hotspot") -> "الهوتسبوت مقدرش يشتغل على الجهاز ده. قفل وافتح الواي فاي وجرب تاني."
    err.startsWith("join") -> "الاتصال بالشبكة مكملش. خلّي التليفونين قريبين وجرب تاني."
    err == "timeout" -> "المرسل ماتصلش في الوقت المناسب. اعرض الكود تاني."
    err.contains("closed") || err.contains("EOF") || err.contains("reset") -> "الاتصال اتقطع في النص. الملفات اللي وصلت محفوظة — أول ما تجرب تاني هيكمل من نفس النقطة."
    else -> "حاجة غير متوقعة حصلت. المحاولة الجاية هتكمل من حيث وقفنا."
}
