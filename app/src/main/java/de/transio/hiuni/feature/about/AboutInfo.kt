package de.transio.hiuni.feature.about

import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel

// ---------------------------------------------------------------------------
// Reine Logik und Inhalte der Über-Seite, ohne Android-Abhängigkeit, damit sie
// in JVM-Unit-Tests prüfbar bleiben.
// ---------------------------------------------------------------------------

/** Link, über den Kommiliton:innen die neueste APK finden (GitHub Releases). */
const val HIUNI_RELEASES_URL = "https://github.com/ThePhobos71/HiUni/releases/latest"

/**
 * Quadratische QR-Modulmatrix ohne Ruhezone. `true` heißt dunkles Modul.
 * Die Ruhezone zeichnet die UI selbst als weißen Rand.
 */
class QrMatrix(val size: Int, private val modules: BooleanArray) {
    init {
        require(modules.size == size * size) { "Matrix ist nicht quadratisch" }
    }

    operator fun get(x: Int, y: Int): Boolean = modules[y * size + x]
}

/**
 * Kodiert [content] als QR-Code (Fehlerkorrektur M, ohne Rand). Mit Rand 0 liefert
 * ZXing genau ein Pixel pro Modul, die Matrix lässt sich daher direkt übernehmen.
 */
fun buildQrMatrix(content: String): QrMatrix {
    val hints = mapOf(
        EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M,
        EncodeHintType.MARGIN to 0,
        EncodeHintType.CHARACTER_SET to "UTF-8"
    )
    val bits = QRCodeWriter().encode(content, BarcodeFormat.QR_CODE, 0, 0, hints)
    val size = bits.width
    val modules = BooleanArray(size * size) { i -> bits[i % size, i / size] }
    return QrMatrix(size, modules)
}

/** Eine Datenquelle der App: was kommt woher. */
data class DataSource(val title: String, val detail: String)

/** Aus den Clients unter feature/x/data und core abgeleitet (Hosts im Code). */
val ABOUT_DATA_SOURCES: List<DataSource> = listOf(
    DataSource("Anmeldung", "Single Sign-on der Uni (CAS), www.uni-hildesheim.de/sso"),
    DataSource(
        "LSF",
        "Stundenplan, Kurse, Prüfungen, Noten, Dozierende und Raumfinder (lsf.uni-hildesheim.de)"
    ),
    DataSource("Learnweb", "Kurse, Termine und Dateien aus dem Moodle der Uni"),
    DataSource("Uni-Mail", "IMAP und SMTP über mail.uni-hildesheim.de"),
    DataSource("Mensa", "Speiseplan-API des Studentenwerks OstNiedersachsen (stw-on.de)"),
    DataSource("Mensakarte", "Guthaben wird per NFC direkt von der Karte gelesen"),
    DataSource("Bibliothek", "Gruppenraumbuchung der Universitätsbibliothek (ubwww.uni-hildesheim.de)"),
    DataSource("Hochschulsport", "Kursplan auf supersaas.de"),
    DataSource("Uni-Kino", "Programm von unifilm.de, Filmdetails von TMDB (themoviedb.org)"),
    DataSource("App-Updates", "Releases auf GitHub (api.github.com)")
)

/** Eine eingebundene Bibliothek samt Lizenz. */
data class OssLibrary(val name: String, val license: String)

/** Wichtigste Laufzeit-Bibliotheken laut gradle/libs.versions.toml (ohne Test- und Debug-Abhängigkeiten). */
val ABOUT_OSS_LIBRARIES: List<OssLibrary> = listOf(
    OssLibrary("AndroidX (Core, Lifecycle, Activity, Fragment, Navigation)", "Apache 2.0"),
    OssLibrary("Jetpack Compose und Material 3", "Apache 2.0"),
    OssLibrary("Glance (Widgets)", "Apache 2.0"),
    OssLibrary("Room", "Apache 2.0"),
    OssLibrary("DataStore", "Apache 2.0"),
    OssLibrary("WorkManager", "Apache 2.0"),
    OssLibrary("AndroidX Security Crypto und Biometric", "Apache 2.0"),
    OssLibrary("Hilt / Dagger", "Apache 2.0"),
    OssLibrary("Kotlin Coroutines und Serialization", "Apache 2.0"),
    OssLibrary("OkHttp", "Apache 2.0"),
    OssLibrary("Coil", "Apache 2.0"),
    OssLibrary("Timber", "Apache 2.0"),
    OssLibrary("ZXing Core (QR-Code)", "Apache 2.0"),
    OssLibrary("Firebase Cloud Messaging", "Apache 2.0 (Play-Dienste: Android SDK License)"),
    OssLibrary("SQLCipher for Android", "BSD-artige Lizenz (Zetetic)"),
    OssLibrary("Jsoup", "MIT"),
    OssLibrary("Jakarta Mail API", "EPL 2.0 oder GPL 2.0 mit Classpath Exception"),
    OssLibrary("Eclipse Angus Mail", "EPL 2.0, GPL 2.0 mit Classpath Exception oder EDL 1.0"),
    OssLibrary("biweekly (iCalendar)", "BSD 2-Clause"),
    OssLibrary("Schrift Plus Jakarta Sans", "SIL Open Font License 1.1")
)

/** Versionszeile für den Kopf, z.B. "1.4.2 (10402)". */
fun formatVersionLine(versionName: String, versionCode: Int): String = "$versionName ($versionCode)"
