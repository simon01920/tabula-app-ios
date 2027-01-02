package sk.simondev.tabula.schoolsync

import android.annotation.SuppressLint
import android.content.Context
import android.net.http.SslError
import android.util.AndroidRuntimeException
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.ServiceWorkerController
import android.webkit.SslErrorHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import kotlin.coroutines.resume
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.logic.schoolsync.AISSignInPolicy
import sk.simondev.tabula.logic.schoolsync.MAISSignInPolicy
import sk.simondev.tabula.logic.schoolsync.MAISSignInPolicy.Navigation

// The university's own sign-in page (SECURITY_REQUIREMENTS S7, design in android/docs/PORTING.md). Tabula never sees the password: no script of ours runs in
// the page, nothing reads the form. The only file of the app that may use a WebView or the cookie store; `privacyCheck` keeps it so.

/**
 * What the sign-in page leaves on the phone, and its end. Android has one cookie store, cache and web storage per app; nothing in Tabula uses them but this
 * page, so they are emptied completely: before it opens and after every way out. Main thread.
 */
class SignInPageData(private val context: Context) {
    /** Exists from before the page opens until everything of it is deleted: a process that died in between is tidied up at the next start. */
    private val marker = File(context.noBackupFilesDir, "sign-in-page")
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var cleaning: Job? = null

    /** The start of the app. WebView is loaded (it takes a moment) only when a sign-in page was left behind. */
    fun tidyUp() {
        scope.launch {
            if (withContext(Dispatchers.IO) { marker.exists() } && cleaning == null) close(null)
        }
    }

    /** False when this phone cannot show web pages right now (no WebView, or it is being updated). */
    suspend fun open(): Boolean = try {
        cleaning?.cancel()
        withContext(Dispatchers.IO) { marker.createNewFile() }
        empty()
        // Requests of a service worker would go past the page's own checks.
        ServiceWorkerController.getInstance().serviceWorkerWebSettings.blockNetworkLoads = true
        true
    } catch (_: IOException) {
        false
    } catch (_: AndroidRuntimeException) {
        false
    }

    /** [page]: taken off the screen already. An answer may still be on its way when it goes, so everything is emptied twice. */
    fun close(page: WebView?) {
        cleaning?.cancel()
        cleaning = scope.launch {
            try {
                (page ?: WebView(context)).run {
                    stopLoading()
                    clearHistory()
                    clearFormData()
                    clearCache(true)   // the app's whole web cache
                    destroy()
                }
                empty()
                delay(2.seconds)
                empty()
                withContext(Dispatchers.IO) { marker.delete() }
            } catch (_: AndroidRuntimeException) {   // no WebView: the next start tries again
            }
        }
    }

    private suspend fun empty() {
        WebStorage.getInstance().deleteAllData()
        val cookies = CookieManager.getInstance()
        suspendCancellableCoroutine { done -> cookies.removeAllCookies { done.resume(Unit) } }
        withContext(Dispatchers.IO) { cookies.flush() }   // on the disk too
    }
}

/** What the page tells its screen. */
class SignInPageEvents(
    /** The address of the page shown (for the visible address line). */
    val onAddress: (String?) -> Unit,
    /** A page on another host was not opened: a tapped link, or the sign-in itself. [isGone]: the page is empty now and has to start anew. */
    val onRefused: (Navigation, isGone: Boolean) -> Unit,
    /** A page that may be signed in is there: what the cookie store has for it. */
    val onCookies: (List<MAISSignInPolicy.Cookie>) -> Unit,
    /** The page could not be loaded: offline, no certificate to trust, no WebView. */
    val onFailed: () -> Unit,
    /** The page's process ended; a new page is needed. */
    val onCrashed: () -> Unit,
)

/** One university's sign-in page for the web view: the rules are its policy's ([MAISSignInPolicy], [AISSignInPolicy]). */
class SignInSite(
    /** The sign-in page; null when the policy does not allow it. */
    val page: String?,
    val navigation: (url: String?, isMainFrame: Boolean, isLinkTap: Boolean) -> Navigation,
    /** A page finished: the session cookies to check, or null when it is not worth a check. */
    val cookies: (url: String?, store: (address: String) -> String?) -> List<MAISSignInPolicy.Cookie>?,
) {
    fun allows(url: String?): Boolean = navigation(url, true, false) == Navigation.allow

    companion object {
        /** MAIS: the student host only. */
        fun of(university: MAISUniversity) = SignInSite(
            university.signInPage.takeIf { MAISSignInPolicy.allows(it, university) }, { url, main, tap -> MAISSignInPolicy.navigation(url, main, tap, university) },
            { url, store -> if (MAISSignInPolicy.mayBeSignedIn(url, university)) MAISSignInPolicy.cookies(university, store) else null },
        )

        /** AIS: the university's host and the sign-in hosts the core lists for it. [shouldCheck]: the sheet's `AISSignInGate`. */
        fun of(university: AISUniversity, shouldCheck: (String?) -> Boolean) = SignInSite(
            university.signInURL.takeIf { AISSignInPolicy.allows(it, university) }, { url, main, tap -> AISSignInPolicy.navigation(url, main, tap, university) },
            { url, store -> if (shouldCheck(url)) AISSignInPolicy.cookies(university, store) else null },
        )
    }
}

/** The sign-in page of [site]; gone with everything it left as soon as it leaves the composition. */
@Composable
fun UniversitySignInPage(site: SignInSite, events: SignInPageEvents) {
    val data = LocalServices.current.signInPage
    val current by rememberUpdatedState(events)
    var isReady by remember { mutableStateOf(false) }
    var hasPage by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { if (data.open()) isReady = true else current.onFailed() }
    DisposableEffect(Unit) { onDispose { if (!hasPage) data.close(null) } }
    if (isReady) AndroidView(
        factory = { context ->
            hasPage = true
            webView(context, site) { current }
        },
        Modifier.fillMaxSize(), onRelease = data::close,
    )
}

@SuppressLint("SetJavaScriptEnabled")   // the universities' pages need their own scripts; none of ours runs, and there is no bridge to the app
private fun webView(context: Context, site: SignInSite, events: () -> SignInPageEvents) = WebView(context).apply {
    settings.apply {
        javaScriptEnabled = true
        allowFileAccess = false
        allowContentAccess = false
        cacheMode = WebSettings.LOAD_NO_CACHE
        mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
        setGeolocationEnabled(false)
        setSupportMultipleWindows(false)   // a link for a new window is judged like any other
        // The page is made for a desktop: shown whole, and can be enlarged.
        useWideViewPort = true
        loadWithOverviewMode = true
        builtInZoomControls = true
        displayZoomControls = false
    }
    // No WebChromeClient and no DownloadListener: no dialogs, file chooser, camera or location, and no downloads.
    webViewClient = Client(site, events)
    if (site.page != null) loadUrl(site.page) else post { events().onFailed() }
}

private class Client(private val site: SignInSite, private val events: () -> SignInPageEvents) : WebViewClient() {
    /** The address the page was last refused, so that one refusal is told once. */
    private var refused: String? = null
    /** A page is loading. WebView may call one page finished twice; it is checked once. */
    private var isLoading = false

    /** Links, scripts that move on, and redirects; not the sending of a form. */
    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val decision = site.navigation(request.url.toString(), request.isForMainFrame, request.hasGesture() && !request.isRedirect)
        if (decision == Navigation.linkElsewhere || decision == Navigation.signInElsewhere) events().onRefused(decision, false)
        return decision != Navigation.allow
    }

    /** Every request before it goes (a form that is sent, frames, pictures, scripts), on another thread. */
    override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
        val url = request.url.toString()
        if (!MAISSignInPolicy.blocks(url, site.allows(url), request.isForMainFrame, request.method, request.requestHeaders.orEmpty())) return null
        if (request.isForMainFrame) view.post { lostPage(url) }
        return WebResourceResponse("text/plain", "utf-8", 403, "Refused", emptyMap(), ByteArrayInputStream(ByteArray(0)))
    }

    override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
        isLoading = true
        if (site.allows(url)) events().onAddress(url)
        else if (url != "about:blank") {   // should not happen: whatever brought it here, it ends here
            view.stopLoading()
            lostPage(url)
        }
    }

    private fun lostPage(url: String?) {
        if (refused == url) return
        refused = url
        events().onRefused(Navigation.signInElsewhere, true)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        if (!isLoading) return
        isLoading = false
        site.cookies(url) { CookieManager.getInstance().getCookie(it) }?.let { events().onCookies(it) }
    }

    override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
        if (request.isForMainFrame && refused == null) events().onFailed()
    }

    /** A certificate the phone does not trust is always refused; WebView alone would leave an empty page without a word. */
    override fun onReceivedSslError(view: WebView, handler: SslErrorHandler, error: SslError) {
        handler.cancel()
        events().onFailed()
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
        events().onCrashed()
        return true
    }
}
