package com.marsa.httpserver

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.marsa.httpserver.server.SafStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.KeyboardType

private val Blue = Color(0xFF1A73E8)
private val Green = Color(0xFF1E9E5A)
private val Bg = Color(0xFFF6F8FC)
private val Muted = Color(0xFF6B7280)

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            MaterialTheme(
                colorScheme = lightColorScheme(
                    primary = Blue, secondary = Green, background = Bg, surface = Color.White
                )
            ) {
                Dashboard()
            }
        }
    }
}

private fun makeQr(text: String, size: Int = 600): Bitmap {
    val m = QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val w = m.width
    val h = m.height
    val px = IntArray(w * h)
    for (y in 0 until h) {
        for (x in 0 until w) {
            px[y * w + x] = if (m.get(x, y)) android.graphics.Color.BLACK else android.graphics.Color.WHITE
        }
    }
    return Bitmap.createBitmap(px, w, h, Bitmap.Config.ARGB_8888)
}

private fun folderLabel(uri: String): String {
    val id = try {
        DocumentsContract.getTreeDocumentId(Uri.parse(uri))
    } catch (e: Exception) {
        return uri
    }
    return if (id.startsWith("primary:")) "Internal/" + id.removePrefix("primary:") else id
}

@Composable
private fun Panel(content: @Composable ColumnScope.() -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = Color.White),
        elevation = CardDefaults.cardElevation(defaultElevation = 1.dp)
    ) {
        Column(Modifier.padding(16.dp), content = content)
    }
}

@Composable
fun Dashboard() {
    val ctx = LocalContext.current
    val prefs = remember { Prefs(ctx) }
    val clipboard = LocalClipboardManager.current
    val running by ServerState.running.collectAsState()
    val error by ServerState.error.collectAsState()
    var treeUri by remember { mutableStateOf(prefs.treeUri) }
    var ip by remember { mutableStateOf<String?>(null) }
    var tick by remember { mutableStateOf(0) }
    var counts by remember { mutableStateOf<Pair<Int, Int>?>(null) }

    val port = prefs.port
    var yt by remember { mutableStateOf(prefs.ytKey) }
var pin by remember { mutableStateOf(prefs.pin) }
    val base = ip?.let { "http://$it:$port" }

    val notifLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            try {
                ctx.contentResolver.takePersistableUriPermission(
                    uri,
                    Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                )
            } catch (e: Exception) {
            }
            prefs.treeUri = uri.toString()
            treeUri = uri.toString()
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            notifLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    LaunchedEffect(running, tick) {
        ip = withContext(Dispatchers.IO) { NetUtil.localIp() }
    }
    LaunchedEffect(treeUri, running) {
        val t = treeUri
        counts = if (t == null) null else withContext(Dispatchers.IO) {
            try {
                SafStore(ctx, Uri.parse(t)).count()
            } catch (e: Exception) {
                null
            }
        }
    }

    Column(
        Modifier
            .fillMaxWidth()
            .background(Bg)
            .verticalScroll(rememberScrollState())
            .padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("MARSA HTTP Server", fontSize = 22.sp, fontWeight = FontWeight.Bold, color = Blue)
                Text("Bagikan file lewat browser di WiFi yang sama", fontSize = 13.sp, color = Muted)
            }
            Box(
                Modifier
                    .clip(RoundedCornerShape(50))
                    .background(if (running) Green else Color(0xFF9AA0A6))
                    .padding(horizontal = 16.dp, vertical = 6.dp)
            ) {
                Text(if (running) "ON" else "OFF", color = Color.White, fontWeight = FontWeight.Bold)
            }
        }

        if (error != null && !running) {
            Text(error ?: "", color = Color(0xFFD93025), fontSize = 13.sp)
        }

        Panel {
            Text("Alamat", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(base ?: "Tidak terhubung ke WiFi", fontSize = 20.sp, color = if (base != null) Blue else Muted)
            Text("Port $port", fontSize = 13.sp, color = Muted)
OutlinedTextField(
    value = pin,
    onValueChange = { v ->
        val d = v.filter { it.isDigit() }.take(5)
        pin = d
        if (d.length == 5) prefs.pin = d
    },
    label = { Text("PIN browser (5 angka)") },
    singleLine = true,
    enabled = !running,
    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword)
)
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    if (base != null) {
                        clipboard.setText(AnnotatedString(base))
                        Toast.makeText(ctx, "Alamat disalin", Toast.LENGTH_SHORT).show()
                    } else {
                        Toast.makeText(ctx, "IP belum tersedia", Toast.LENGTH_SHORT).show()
                    }
                }) { Text("Copy alamat") }
                TextButton(onClick = { tick++ }) { Text("Segarkan IP") }
            }
        }

        Panel {
            Text("QR Code", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(8.dp))
            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                if (running && base != null) {
                    val bmp = remember(base) { makeQr(base) }
                    Image(
                        bitmap = bmp.asImageBitmap(),
                        contentDescription = "QR Code",
                        modifier = Modifier.size(220.dp)
                    )
                } else {
                    Text("Jalankan server untuk menampilkan QR", color = Muted, fontSize = 13.sp)
                }
            }
        }

        Panel {
            Text("Folder dibagikan", fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(6.dp))
            Text(treeUri?.let { folderLabel(it) } ?: "Belum dipilih", color = if (treeUri != null) Color.Unspecified else Muted)
            val c = counts
            if (treeUri != null) {
                Text(
                    if (c != null) "${c.first} file, ${c.second} folder" else "Menghitung...",
                    fontSize = 13.sp, color = Muted
                )
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(onClick = { picker.launch(null) }, enabled = !running) { Text("Pilih folder") }
            if (running) Text("Hentikan server untuk mengganti folder", fontSize = 12.sp, color = Muted)
        }

        Panel {
            Text(
                "YouTube (opsional)",
                fontWeight = FontWeight.SemiBold
            )

            Spacer(Modifier.height(6.dp))

            OutlinedTextField(
                value = yt,
                onValueChange = {
                    yt = it
                    prefs.ytKey = it
                },
                label = { Text("YouTube Data API key") },
                singleLine = true,
                enabled = !running
            )

            Text(
                "Kosongkan jika tidak memakai pencarian YouTube",
                fontSize = 12.sp,
                color = Muted
            )
        }

        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Button(
                modifier = Modifier.weight(1f),
                enabled = !running,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Green
                ),
                onClick = {
                    when {
                        treeUri == null -> {
                            Toast.makeText(
                                ctx,
                                "Pilih folder dulu",
                                Toast.LENGTH_SHORT
                            ).show()
                        }

                        pin.length != 5 -> {
                            Toast.makeText(
                                ctx,
                                "PIN harus 5 angka",
                                Toast.LENGTH_SHORT
                            ).show()
                        }

                        else -> {
                            prefs.pin = pin

                            ContextCompat.startForegroundService(
                                ctx,
                                Intent(ctx, ServerService::class.java)
                            )
                        }
                    }
                }
            ) {
                Text("START")
            }

            Button(
                modifier = Modifier.weight(1f),
                enabled = running,
                colors = ButtonDefaults.buttonColors(
                    containerColor = Blue
                ),
                onClick = {
                    ctx.startService(
                        Intent(ctx, ServerService::class.java)
                            .setAction(ServerService.ACTION_STOP)
                    )
                }
            ) {
                Text("STOP")
            }
        }
    }
}