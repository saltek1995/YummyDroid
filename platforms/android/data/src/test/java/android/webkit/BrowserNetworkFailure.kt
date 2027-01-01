package android.webkit

// Android exposes only a package-private constructor for the WebView callback value.
internal class BrowserNetworkFailure : WebResourceError() {
    override fun getErrorCode(): Int = WebViewClient.ERROR_TIMEOUT
    override fun getDescription(): CharSequence = "Timed out"
}
