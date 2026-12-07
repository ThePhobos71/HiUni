package de.transio.hiuni.feature.lecturers.data

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import de.transio.hiuni.di.IoDispatcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext
import okhttp3.CookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Öffentliche LSF-Seiten der Lehrenden-Übersicht (ohne Login). Eigene Schnittstelle,
 * damit das Repository ohne Netz testbar ist.
 */
interface LsfLecturerSource {
    /** Personensuche nach Nachname (Teiltreffer). */
    suspend fun fetchPersonSearch(lastName: String): String

    /** Veranstaltungen von Person [pid] im Semester [semesterCode] (`20262`). */
    suspend fun fetchCourseList(pid: Int, semesterCode: String): String

    /** Detailseite einer Veranstaltung. */
    suspend fun fetchCourseDetail(publishId: Long): String

    /** Gruppen-iCal; nur URLs des LSF werden abgerufen. */
    suspend fun fetchIcs(url: String): String
}

/**
 * Abruf über den App-weiten OkHttp-Client ohne Cookies, wie im Raumfinder: eine
 * LSF-Sitzung des Nutzers soll die öffentlichen Seiten nicht verändern. Der
 * [de.transio.hiuni.core.network.PolitenessInterceptor] des Basis-Clients bremst
 * zusätzlich.
 */
@Singleton
class OkHttpLsfLecturerSource @Inject constructor(
    httpClient: OkHttpClient,
    @IoDispatcher private val io: CoroutineDispatcher
) : LsfLecturerSource {

    private val client: OkHttpClient = httpClient.newBuilder()
        .cookieJar(CookieJar.NO_COOKIES)
        .build()

    override suspend fun fetchPersonSearch(lastName: String): String = get(
        LSF_BASE.toHttpUrl().newBuilder()
            .addQueryParameter("state", "wsearchv")
            .addQueryParameter("search", "7")
            .addQueryParameter("purge", "y")
            .addQueryParameter("moduleParameter", "person/person")
            .addQueryParameter("personal.nachname", lastName)
            .addQueryParameter("P_start", "0")
            .addQueryParameter("P_anzahl", PERSON_PAGE_SIZE.toString())
            .addQueryParameter("_form", "display")
            .build().toString()
    )

    override suspend fun fetchCourseList(pid: Int, semesterCode: String): String = get(
        LSF_BASE.toHttpUrl().newBuilder()
            .addQueryParameter("state", "wsearchv")
            .addQueryParameter("search", "1")
            .addQueryParameter("subdir", "veranstaltung")
            .addQueryParameter("personal.pid", pid.toString())
            .addQueryParameter("veranstaltung.semester", semesterCode)
            .addQueryParameter("P_start", "0")
            .addQueryParameter("P_anzahl", COURSE_PAGE_SIZE.toString())
            .addQueryParameter("_form", "display")
            .build().toString()
    )

    override suspend fun fetchCourseDetail(publishId: Long): String = get(
        "$LSF_BASE?state=verpublish&status=init&vmfile=no&publishid=$publishId" +
            "&moduleCall=webInfo&publishConfFile=webInfo&publishSubDir=veranstaltung"
    )

    override suspend fun fetchIcs(url: String): String {
        if (!url.startsWith("$LSF_BASE?")) throw IOException("Keine LSF-Adresse")
        return get(url)
    }

    private suspend fun get(url: String): String = withContext(io) {
        val request = Request.Builder()
            .url(url)
            .header("Accept", "text/html,text/calendar,*/*;q=0.8")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("LSF antwortete mit HTTP ${response.code}")
            response.body?.string() ?: throw IOException("LSF lieferte keine Daten")
        }
    }

    companion object {
        const val LSF_BASE = "https://lsf.uni-hildesheim.de/qisserver/rds"
        const val PERSON_PAGE_SIZE = 50
        const val COURSE_PAGE_SIZE = 100
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LsfLecturerSourceModule {
    @Binds
    @Singleton
    abstract fun bindLsfLecturerSource(impl: OkHttpLsfLecturerSource): LsfLecturerSource
}
