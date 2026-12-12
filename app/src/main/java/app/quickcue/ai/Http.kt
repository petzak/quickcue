package app.quickcue.ai

import kotlinx.coroutines.suspendCancellableCoroutine
import okhttp3.Call
import okhttp3.Callback
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.io.InterruptedIOException
import kotlin.coroutines.resume

class HttpReply(val code: Int, val body: String, val retryAfter: String?)

/**
 * Runs a request without blocking a thread. Network failures come back as [AiError.Offline] or
 * [AiError.Timeout]; any HTTP status, including errors, comes back as a reply for the caller to read.
 */
suspend fun OkHttpClient.execute(request: Request): HttpReply =
    suspendCancellableCoroutine<Result<HttpReply>> { cont ->
        val call = newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        fun failure(e: IOException) =
            Result.failure<HttpReply>(if (e is InterruptedIOException) AiError.Timeout() else AiError.Offline())
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                if (cont.isActive) cont.resume(failure(e))
            }

            override fun onResponse(call: Call, response: Response) {
                val result = try {
                    response.use { Result.success(HttpReply(it.code, it.body?.string().orEmpty(), it.header("retry-after"))) }
                } catch (e: IOException) {
                    failure(e)
                }
                if (cont.isActive) cont.resume(result)
            }
        })
    }.getOrThrow()
