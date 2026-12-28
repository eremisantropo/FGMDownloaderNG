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

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        receive(intent)
        setContent {
            MaterialTheme(colorScheme = darkColorScheme(
                primary = Color(0xFF81BAFF),
                background = Color(0xFF0D131D),
                surface = Color(0xFF18212E)
            )) { HomeScreen(sharedLink.value) }
        }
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
private fun HomeScreen(initialLink: String) {
    val context = LocalContext.current
    var link by remember(initialLink) { mutableStateOf(initialLink) }
    var browserOffer by remember(initialLink) { mutableStateOf<WebMediaOffer?>(null) }
    var mode by remember { mutableStateOf("video") }
    var showAccounts by remember { mutableStateOf(false) }
    var submittedLink by remember(initialLink) { mutableStateOf("") }
    var pendingWebAttempt by remember(initialLink) { mutableLongStateOf(0L) }
    var offeredRequestId by remember(initialLink) { mutableLongStateOf(0L) }
    var selectedBrowserAccess by remember(initialLink) { mutableStateOf<AccountAction?>(null) }
    var transferOutcome by remember(initialLink) { mutableStateOf<BrowserTransferOutcome?>(null) }
    val state by DownloadService.state.collectAsState()
    val access = state.accountAction?.takeIf {
        !state.running && submittedLink == cleaned(link) && browserOffer == null &&
            (canonicalAccountPost(cleaned(link), it.provider) == it.url ||
            it.provider == AccountProvider.INSTAGRAM &&
            DownloadPolicy.isInstagram(cleaned(link)) &&
            DownloadPolicy.https(cleaned(link))?.rawPath.orEmpty().startsWith("/share/"))
    }

    val browserForPost = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val value = result.data?.getStringExtra(BROWSER_TRANSFER_OUTCOME)
        transferOutcome = BrowserTransferOutcome.entries.firstOrNull { it.name == value }
    }
    fun openBrowserAccess(action: AccountAction, entry: String) {
        if (mode == "video" && action.provider != AccountProvider.YOUTUBE) {
            selectedBrowserAccess = action
            transferOutcome = null
            browserForPost.launch(geckoAccountIntent(context, action.provider, action.url, entry))
        } else openAccount(context, action.provider, action.url, entry)
    }
    val chosenOutcome = transferOutcome.takeIf {
        mode == "video" && access != null && access == selectedBrowserAccess
    }

    val notifications = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { }
    val browser = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            result.data?.getStringExtra(BrowserActivity.EXTRA_STREAM)?.let { url ->
                browserOffer = WebMediaOffer(url, result.data?.getStringExtra(BrowserActivity.EXTRA_DECLARED_PAGE))
                offeredRequestId = 0L
            }
        }
    }

    LaunchedEffect(state.running, state.requestId, state.webFallbackUrl, pendingWebAttempt, link, mode, browserOffer) {
        val fallback = state.webFallbackUrl
        if (!state.running && pendingWebAttempt != 0L && state.requestId == pendingWebAttempt) {
            // Consume this exact attempt before opening. Closing the browser never retries the engine.
            pendingWebAttempt = 0L
            val foreground = (context as? ComponentActivity)?.lifecycle?.currentState ==
                androidx.lifecycle.Lifecycle.State.RESUMED
            if (foreground && fallback != null && fallback == cleaned(link) && mode == "video" && browserOffer == null)
                browser.launch(Intent(context, BrowserActivity::class.java).putExtra("url", fallback))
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
                        val pending = access?.takeIf { it.provider == AccountProvider.INSTAGRAM }
                        if (pending != null) openBrowserAccess(pending, "account")
                        else context.startActivity(Intent(context, GeckoLoginActivity::class.java)
                            .putExtra("instagram", true).putExtra("browserEntry", "account"))
                    }) { Text("Accedi a Instagram · Firefox") }
                    Text("X: accedi sul sito. Firefox conserva il profilo sul dispositivo.")
                    OutlinedButton(onClick = {
                        showAccounts = false
                        val pending = access?.takeIf { it.provider == AccountProvider.X }
                        if (pending != null) openBrowserAccess(pending, "account")
                        else context.startActivity(Intent(context, GeckoLoginActivity::class.java).apply {
                            putExtra("browserEntry", "account")
                            DownloadPolicy.accountUrl(cleaned(link), false)?.let { putExtra("url", it) }
                        })
                    }) { Text("Accedi a X · Firefox") }
                    Text("YouTube: l’accesso e la verifica avvengono nel browser o nell’app ufficiale.")
                    OutlinedButton(onClick = {
                        showAccounts = false
                        openAccount(context, AccountProvider.YOUTUBE,
                            canonicalAccountPost(cleaned(link), AccountProvider.YOUTUBE) ?: "https://www.youtube.com/")
                    }) { Text("Apri YouTube") }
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
                pendingWebAttempt = 0L
                val pending = access?.takeIf { mode == "video" && it.provider != AccountProvider.YOUTUBE }
                if (pending != null) openBrowserAccess(pending, "globe")
                else browser.launch(Intent(context, BrowserActivity::class.java).putExtra("url", cleaned(link)))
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
                onValueChange = { link = it; browserOffer = null; pendingWebAttempt = 0L },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Incolla un link") },
                maxLines = 3,
                trailingIcon = {
                    IconButton(onClick = {
                        val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                        clipboard.primaryClip?.getItemAt(0)?.coerceToText(context)?.toString()
                            ?.let { link = cleaned(it); browserOffer = null; pendingWebAttempt = 0L }
                    }) { Icon(Icons.Default.ContentPaste, contentDescription = "Incolla") }
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(
                    selected = mode == "video", onClick = { mode = "video"; browserOffer = null; pendingWebAttempt = 0L },
                    label = { Text("Video") },
                    leadingIcon = { Icon(Icons.Default.Movie, null, Modifier.size(18.dp)) }
                )
                FilterChip(
                    selected = mode == "images", onClick = { mode = "images"; browserOffer = null; pendingWebAttempt = 0L },
                    label = { Text("Immagini") },
                    leadingIcon = { Icon(Icons.Default.Collections, null, Modifier.size(18.dp)) }
                )
            }
            if (browserOffer != null) {
                TextButton(onClick = { browserOffer = null; offeredRequestId = 0L }) { Text("Deseleziona il file offerto") }
            }
            Button(
                onClick = {
                    selectedBrowserAccess = null
                    transferOutcome = null
                    submittedLink = cleaned(link)
                    pendingWebAttempt = System.nanoTime()
                    offeredRequestId = if (browserOffer != null) pendingWebAttempt else 0L
                    context.startForegroundService(Intent(context, DownloadService::class.java).apply {
                        val offered = browserOffer
                        action = when {
                            offered != null -> DownloadService.ACTION_OFFERED_VIDEO
                            mode == "video" -> DownloadService.ACTION_VIDEO
                            else -> DownloadService.ACTION_IMAGES
                        }
                        putExtra(DownloadService.EXTRA_REQUEST_ID, pendingWebAttempt)
                        putExtra(DownloadService.EXTRA_URL, offered?.url ?: cleaned(link))
                        offered?.declaredByPage?.let { putExtra(DownloadService.EXTRA_DECLARED_PAGE, it) }
                    })
                },
                enabled = !state.running &&
                    chosenOutcome !in setOf(BrowserTransferOutcome.SAVING, BrowserTransferOutcome.SAVED) &&
                    DownloadPolicy.https(browserOffer?.url ?: cleaned(link)) != null,
                modifier = Modifier.fillMaxWidth().height(54.dp)
            ) {
                Icon(Icons.Default.Download, null)
                Spacer(Modifier.width(8.dp))
                Text(when {
                    browserOffer != null -> "Scarica file offerto"
                    mode == "images" -> "Scarica immagini"
                    else -> "Scarica"
                })
            }
            val sessionOffer = browserOffer?.takeIf {
                !state.running && offeredRequestId != 0L && state.requestId == offeredRequestId &&
                    state.webSessionRetryUrl == it.url && state.webSessionRetryPage == it.declaredByPage &&
                    BrowserOfferSession.eligible(it)
            }
            if (sessionOffer != null) {
                Text("Questo file offerto richiede accesso. Conferma la sessione del browser integrato solo se il sito consente il download.",
                    style = MaterialTheme.typography.bodySmall)
                OutlinedButton(onClick = {
                    context.startForegroundService(Intent(context, DownloadService::class.java).apply {
                        action = DownloadService.ACTION_OFFERED_WITH_SESSION
                        putExtra(DownloadService.EXTRA_REQUEST_ID, offeredRequestId)
                        putExtra(DownloadService.EXTRA_URL, sessionOffer.url)
                        putExtra(DownloadService.EXTRA_DECLARED_PAGE, sessionOffer.declaredByPage)
                    })
                }, modifier = Modifier.fillMaxWidth()) { Text("Scarica con la sessione del sito") }
            }
            val threads = ThreadsPolicy.target(cleaned(link))
            if (!state.running && threads != null && browserOffer == null) {
                OutlinedButton(onClick = {
                    browser.launch(Intent(context, BrowserActivity::class.java).putExtra("url", threads.url))
                }, modifier = Modifier.fillMaxWidth()) { Text("Apri post Threads") }
            }
            val localTarget = localAuthTarget(cleaned(link))
            if (!state.running && mode == "video" && localTarget != null) {
                OutlinedButton(onClick = {
                    context.startActivity(Intent(context, LocalAuthActivity::class.java).putExtra("url", localTarget.url))
                }, modifier = Modifier.fillMaxWidth()) { Text("Scarica con la sessione · ${localTarget.provider.label}") }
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
            if (access != null && (localTarget == null || mode != "video")) {
                val retryInSession = mode == "video" && access.provider != AccountProvider.YOUTUBE &&
                    chosenOutcome in setOf(BrowserTransferOutcome.NO_OFFER, BrowserTransferOutcome.OFFERED,
                        BrowserTransferOutcome.UNSUPPORTED, BrowserTransferOutcome.FAILED)
                OutlinedButton(onClick = {
                    openBrowserAccess(access, if (retryInSession) "retry" else "post")
                }, modifier = Modifier.fillMaxWidth()) {
                    Text(if (retryInSession) "Scarica con la sessione" else access.button)
                }
            }
            Text(chosenOutcome?.message ?: state.message, color = MaterialTheme.colorScheme.primary,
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
                reverseLayout = true,
                modifier = Modifier.fillMaxWidth().weight(1f)
                    .background(Color(0xFF18212E), RoundedCornerShape(14.dp))
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(state.logs.asReversed()) { log ->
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


private fun openAccount(context: android.content.Context, provider: AccountProvider, url: String, entry: String = "post") {
    if (provider == AccountProvider.YOUTUBE) {
        try {
            context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        } catch (_: android.content.ActivityNotFoundException) {
            android.widget.Toast.makeText(context, "Nessun browser disponibile.", android.widget.Toast.LENGTH_SHORT).show()
        }
        return
    }
    context.startActivity(geckoAccountIntent(context, provider, url, entry))
}

private fun geckoAccountIntent(context: Context, provider: AccountProvider, url: String, entry: String): Intent =
    Intent(context, GeckoLoginActivity::class.java)
        .putExtra("instagram", provider == AccountProvider.INSTAGRAM).putExtra("url", url)
        .putExtra("browserEntry", entry)
