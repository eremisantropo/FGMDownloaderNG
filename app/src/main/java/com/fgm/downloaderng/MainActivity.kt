package com.fgm.downloaderng

import android.Manifest
import android.app.Activity
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat

class MainActivity : ComponentActivity() {
    private val sharedLink = mutableStateOf("")
    private val foreground = mutableStateOf(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receive(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF81BAFF),
                background = Color(0xFF0D131D),
                surface = Color(0xFF18212E)
            )) { HomeScreen(sharedLink.value, foreground.value) }
        }
    }

    override fun onResume() {
        super.onResume()
        foreground.value = true
    }

    override fun onPause() {
        foreground.value = false
        super.onPause()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        receive(intent)
    }

    private fun receive(intent: Intent?) {
        if (intent?.action == Intent.ACTION_SEND && intent.type == "text/plain") {
            sharedLink.value = intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty().trim()
        }
    }
}

private fun cleaned(raw: String): String =
    (Regex("""https?://\S+""").find(raw)?.value ?: raw.trim()).trimEnd('.', ',', ')', ']', ';')

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HomeScreen(initialLink: String, foreground: Boolean) {
    val context = LocalContext.current
    var link by remember(initialLink) { mutableStateOf(initialLink) }
    var browserOffer by remember(initialLink) { mutableStateOf<String?>(null) }
    var mode by remember { mutableStateOf("video") }
    var showAccounts by remember { mutableStateOf(false) }
    val state by DownloadService.state.collectAsState()
    val pendingBrowser by DownloadService.pendingBrowserFallback.collectAsState()
    LaunchedEffect(pendingBrowser?.id, state.running, foreground) {
        if (!foreground || state.running) return@LaunchedEffect
        val request = pendingBrowser ?: return@LaunchedEffect
        if (DownloadService.pendingBrowserFallback.compareAndSet(request, null)) {
            context.startActivity(Intent(context, GeckoLoginActivity::class.java)
                .putExtra("instagram", request.instagram).putExtra("url", request.postUrl)
                .putExtra(GeckoLoginActivity.EXTRA_AUTO_DIAGNOSTIC, true))
        }
    }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val browser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(BrowserActivity.EXTRA_STREAM)?.let { browserOffer = it }
        }
    }

    LaunchedEffect(Unit) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notifications.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    if (showAccounts) {
        AlertDialog(
            onDismissRequest = { showAccounts = false },
            title = { Text("Account") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text("Instagram: accesso nel browser integrato.")
                    OutlinedButton(onClick = {
                        showAccounts = false
                        context.startActivity(Intent(context, GeckoLoginActivity::class.java)
                            .putExtra("instagram", true))
                    }) { Text("Accedi a Instagram · Firefox") }
                    Text("X: accedi sul sito. Firefox conserva il profilo sul dispositivo.")
                    OutlinedButton(onClick = {
                        showAccounts = false
                        context.startActivity(Intent(context, GeckoLoginActivity::class.java))
                    }) { Text("Accedi a X · Firefox") }
                }
            },
            confirmButton = { TextButton(onClick = { showAccounts = false }) { Text("Chiudi") } }
        )
    }

    Scaffold(topBar = {
        TopAppBar(title = {
            Column {
                Text("FGMDownloader NG", style = MaterialTheme.typography.titleLarge)
                Text("Video · immagini · flussi", style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }, actions = {
            IconButton(onClick = { showAccounts = true }) {
                Icon(Icons.Default.Person, contentDescription = "Account")
            }
            IconButton(onClick = {
                browser.launch(Intent(context, BrowserActivity::class.java).putExtra("url", cleaned(link)))
            }) {
                Icon(Icons.Default.Language, contentDescription = "Apri browser")
            }
        })
    }) { padding ->
        Column(
            modifier = Modifier.fillMaxSize().padding(padding).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text("Scarica ciò che ti interessa", style = MaterialTheme.typography.headlineSmall)
            OutlinedTextField(
                value = link,
                onValueChange = { link = it; browserOffer = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Incolla un link") },
                maxLines = 3,
                trailingIcon = {
                    IconButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            ?.let { link = cleaned(it); browserOffer = null }
                    }) { Icon(Icons.Default.ContentPaste, contentDescription = "Incolla") }
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == "video", onClick = { mode = "video"; browserOffer = null },
                    label = { Text("Video") },
                    leadingIcon = { Icon(Icons.Default.Movie, null, Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = mode == "images", onClick = { mode = "images"; browserOffer = null },
                    label = { Text("Immagini") },
                    leadingIcon = { Icon(Icons.Default.Collections, null, Modifier.size(18.dp)) }
                )
            }
            if (browserOffer != null) {
                TextButton(onClick = { browserOffer = null }) { Text("Deseleziona il video offerto") }
            }
            Button(
                onClick = {
                    context.startForegroundService(Intent(context, DownloadService::class.java).apply {
                        val offered = browserOffer
                        action = when {
                            offered != null -> DownloadService.ACTION_OFFERED_VIDEO
                            mode == "video" -> DownloadService.ACTION_VIDEO
                            else -> DownloadService.ACTION_IMAGES
                        }
                        putExtra(DownloadService.EXTRA_URL, offered ?: cleaned(link))
                        putExtra(DownloadService.EXTRA_BROWSER_FALLBACK, offered == null && mode == "video")
                    })
                },
                enabled = !state.running && DownloadPolicy.https(browserOffer ?: cleaned(link)) != null,
                modifier = Modifier.fillMaxWidth().height(54.dp)
            ) {
                Icon(Icons.Default.Download, null)
                Spacer(Modifier.width(8.dp))
                Text(when {
                    browserOffer != null -> "Scarica video offerto"
                    mode == "images" -> "Scarica immagini"
                    DownloadPolicy.isInstagram(cleaned(link)) -> "Scarica foto e video"
                    else -> "Scarica video"
                })
            }
            OutlinedButton(
                onClick = {
                    browser.launch(Intent(context, BrowserActivity::class.java)
                        .putExtra("url", cleaned(link)))
                },
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(Icons.Default.TravelExplore, null)
                Spacer(Modifier.width(8.dp))
                Text("Browser / Download offerti dal sito")
            }
            if (DownloadPolicy.accountUrl(cleaned(link), false) != null) {
                OutlinedButton(onClick = {
                    context.startActivity(Intent(context, GeckoLoginActivity::class.java).putExtra("url", cleaned(link)))
                }, modifier = Modifier.fillMaxWidth()) { Text("Apri su X · Firefox") }
            }
            if (DownloadPolicy.instagramPost(cleaned(link))?.kind == "reel") {
                OutlinedButton(onClick = {
                    context.startActivity(Intent(context, GeckoLoginActivity::class.java)
                        .putExtra("instagram", true).putExtra("url", cleaned(link)))
                }, modifier = Modifier.fillMaxWidth()) { Text("Apri Reel su Instagram · Firefox") }
            }
            if (state.running) {
                TextButton(onClick = {
                    context.startService(Intent(context, DownloadService::class.java).apply {
                        action = DownloadService.ACTION_STOP
                    })
                }) {
                    Icon(Icons.Default.Stop, null)
                    Text(" Interrompi")
                }
            }
            Text(state.message, color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyMedium)
            if (state.running) {
                if (state.progress > 0) {
                    LinearProgressIndicator(progress = { state.progress }, modifier = Modifier.fillMaxWidth())
                } else {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
            Text("Attività", style = MaterialTheme.typography.titleMedium)
            LazyColumn(
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .background(Color(0xFF18212E), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.logs) { log ->
                    Text(log, style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace, color = Color(0xFFCDD7E4))
                }
            }
            if (!FGMApp.engineReady) {
                Text("Motore video non pronto: ${FGMApp.engineError}",
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
