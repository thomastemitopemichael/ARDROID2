package com.example.ardroid.ui.screens

import android.content.Intent
import android.net.Uri
import android.webkit.MimeTypeMap
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import com.example.ardroid.editor.MarkdownRenderer
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Made-up host: requests to it are answered from the project folder, so relative images and links work. */
private const val HOST = "project.local"

/** Read-only rendered view of a Markdown file. JavaScript stays disabled. */
@Composable
fun MarkdownPreview(
    markdown: String,
    projectRoot: File,
    relativePath: String,
    dark: Boolean,
    onOpenFile: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val html by produceState<String?>(null, markdown, dark) {
        value = withContext(Dispatchers.Default) { MarkdownRenderer.toHtml(markdown, dark) }
    }
    val folder = relativePath.substringBeforeLast('/', "")
    val baseUrl = "https://$HOST/" +
        if (folder.isEmpty()) "" else folder.split('/').joinToString("/") { Uri.encode(it) } + "/"

    AndroidView(
        modifier = modifier,
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = false
                settings.allowFileAccess = false
                settings.allowContentAccess = false
            }
        },
        update = { web ->
            web.webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val url = request.url
                    // "#section" links scroll inside the page.
                    if (url.fragment != null && url.toString().substringBefore('#') == baseUrl) return false
                    if (url.host == HOST) {
                        val file = localFile(projectRoot, url)
                        if (file != null && file.isFile) {
                            onOpenFile(file.relativeTo(projectRoot.canonicalFile).invariantSeparatorsPath)
                        }
                    } else if (url.scheme in setOf("http", "https", "mailto")) {
                        runCatching { view.context.startActivity(Intent(Intent.ACTION_VIEW, url)) }
                    }
                    return true
                }

                override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                    val url = request.url
                    if (url.host != HOST) return null
                    val file = localFile(projectRoot, url)?.takeIf { it.isFile }
                        ?: return WebResourceResponse("text/plain", "utf-8", "".byteInputStream())
                    val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(file.extension.lowercase())
                        ?: "application/octet-stream"
                    return WebResourceResponse(mime, null, file.inputStream())
                }
            }
            val page = html
            // Reload only when the page changed, so scrolling is not reset by recomposition.
            if (page != null && web.tag != page) {
                web.tag = page
                web.loadDataWithBaseURL(baseUrl, page, "text/html", "utf-8", baseUrl)
            }
        },
        onRelease = { it.destroy() },
    )
}

/** The project file a URL points at, or null if it would leave the project folder. */
private fun localFile(projectRoot: File, url: Uri): File? {
    val root = projectRoot.canonicalFile
    val file = File(root, url.path.orEmpty().trimStart('/')).canonicalFile
    return file.takeIf { it.path.startsWith(root.path + File.separator) }
}
