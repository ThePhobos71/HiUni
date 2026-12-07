package de.transio.hiuni.feature.learnweb.files

import de.transio.hiuni.di.IoDispatcher
import de.transio.hiuni.feature.learnweb.data.LearnwebClient
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import okhttp3.Call
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import javax.inject.Inject
import javax.inject.Singleton
import kotlin.coroutines.coroutineContext

/** Was ein Download über die geladene Datei verrät. */
data class DownloadMeta(
    /** URL nach allen Weiterleitungen (bei Dateien der `pluginfile.php`-Link mit Revision). */
    val finalUrl: String,
    val contentType: String?,
    val contentDisposition: String?
)

/** Netzseite der Learnweb-Dateien, getrennt vom Repository, damit es ohne Netz testbar bleibt. */
interface LearnwebFileSource {
    /** HTML einer Learnweb-Seite (Kurs, Ordner, Abschnitt); meldet sich bei Bedarf neu an. */
    suspend fun fetchPage(url: String): String

    /**
     * Lädt [url] nach [target] und folgt Weiterleitungen.
     * @param onProgress gelesene Bytes und Gesamtgröße (null, wenn der Server sie nicht nennt).
     */
    suspend fun download(url: String, target: File, onProgress: (Long, Long?) -> Unit): DownloadMeta

    /** Ziel der Weiterleitung von [url], ohne ihr zu folgen; null, wenn es keine gibt. */
    suspend fun redirectTarget(url: String): String?
}

/**
 * Echte Quelle über den gemeinsamen OkHttp-Client (CookieJar mit MoodleSession).
 * Landet ein Abruf auf der Login-Seite, wird einmal über CAS neu angemeldet.
 */
@Singleton
class LearnwebHttpFileSource @Inject constructor(
    private val client: LearnwebClient,
    httpClient: OkHttpClient,
    @IoDispatcher private val io: CoroutineDispatcher
) : LearnwebFileSource {

    private val downloadClient = httpClient.newBuilder()
        .cache(null)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val noRedirectClient = httpClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    override suspend fun fetchPage(url: String): String = client.fetchPageHtml(url)

    override suspend fun download(url: String, target: File, onProgress: (Long, Long?) -> Unit): DownloadMeta =
        withContext(io) {
            target.parentFile?.mkdirs()
            var response = execute(downloadClient.newCall(Request.Builder().url(url).build()))
            if (isLoginRedirect(response)) {
                response.close()
                client.fetchDashboardHtml()
                response = execute(downloadClient.newCall(Request.Builder().url(url).build()))
                if (isLoginRedirect(response)) {
                    response.close()
                    throw IOException("Learnweb-Anmeldung fehlgeschlagen")
                }
            }
            response.use { resp ->
                if (!resp.isSuccessful) throw IOException("Learnweb antwortete mit HTTP ${resp.code}")
                val body = resp.body ?: throw IOException("Leere Antwort")
                val total = body.contentLength().takeIf { it > 0 }
                var written = 0L
                body.byteStream().use { input ->
                    target.outputStream().use { output ->
                        val buffer = ByteArray(BUFFER_SIZE)
                        while (true) {
                            coroutineContext.ensureActive()
                            val read = input.read(buffer)
                            if (read < 0) break
                            output.write(buffer, 0, read)
                            written += read
                            onProgress(written, total)
                        }
                    }
                }
                DownloadMeta(
                    finalUrl = resp.request.url.toString(),
                    contentType = resp.header("Content-Type"),
                    contentDisposition = resp.header("Content-Disposition")
                )
            }
        }

    override suspend fun redirectTarget(url: String): String? = withContext(io) {
        suspend fun once(): String? {
            val request = Request.Builder().url(url).build()
            return execute(noRedirectClient.newCall(request)).use { resp ->
                if (resp.code !in 300..399) return@use null
                resp.header("Location")?.let { request.url.resolve(it)?.toString() }
            }
        }
        val first = once()
        if (first != null && first.contains("/login/")) {
            client.fetchDashboardHtml()
            once()?.takeUnless { it.contains("/login/") }
        } else {
            first
        }
    }

    private fun isLoginRedirect(response: Response): Boolean =
        response.request.url.encodedPath.contains("/login/")

    private suspend fun execute(call: Call): Response = suspendCancellableCoroutine { cont ->
        cont.invokeOnCancellation { call.cancel() }
        try {
            cont.resumeWith(Result.success(call.execute()))
        } catch (e: IOException) {
            cont.resumeWith(Result.failure(e))
        }
    }

    private companion object {
        const val BUFFER_SIZE = 64 * 1024
    }
}
