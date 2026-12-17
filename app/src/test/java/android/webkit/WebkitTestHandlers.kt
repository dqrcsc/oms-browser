package android.webkit

class RecordingHttpAuthHandler : HttpAuthHandler() {
    var proceeded: Pair<String, String>? = null
    var cancelled: Boolean = false

    override fun proceed(username: String?, password: String?) {
        proceeded = username.orEmpty() to password.orEmpty()
    }

    override fun cancel() {
        cancelled = true
    }
}

class RecordingSslErrorHandler : SslErrorHandler() {
    var proceeded: Boolean = false
    var cancelled: Boolean = false

    override fun proceed() {
        proceeded = true
    }

    override fun cancel() {
        cancelled = true
    }
}
