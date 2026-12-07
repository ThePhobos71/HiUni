package de.transio.hiuni.feature.learnweb.files

import java.util.Locale

/**
 * Dateitypen der Learnweb-Dateien. Die Kursseite nennt den Typ nur über den
 * Symbolnamen (`.../f/pdf`, `.../f/document`), nach dem Laden kennen wir die
 * echte Endung. Beides wird hier auf Anzeige-Label und MIME-Typ abgebildet.
 */
object LearnwebFileTypes {

    private val EXTENSION_TO_TYPE = mapOf(
        "pdf" to "pdf",
        "doc" to "document", "docx" to "document", "odt" to "document", "rtf" to "document",
        "xls" to "spreadsheet", "xlsx" to "spreadsheet", "ods" to "spreadsheet", "csv" to "spreadsheet",
        "ppt" to "powerpoint", "pptx" to "powerpoint", "odp" to "powerpoint",
        "zip" to "archive", "rar" to "archive", "7z" to "archive", "gz" to "archive",
        "png" to "image", "jpg" to "image", "jpeg" to "image", "gif" to "image", "svg" to "image",
        "txt" to "text", "md" to "text",
        "mp4" to "video", "mov" to "video", "webm" to "video",
        "mp3" to "audio", "m4a" to "audio", "wav" to "audio",
        "html" to "markup", "htm" to "markup", "xml" to "markup",
        "java" to "sourcecode", "py" to "sourcecode", "kt" to "sourcecode", "c" to "sourcecode",
        "js" to "sourcecode", "sql" to "sourcecode"
    )

    private val TYPE_LABELS = mapOf(
        "pdf" to "PDF",
        "document" to "Word",
        "spreadsheet" to "Excel",
        "powerpoint" to "PowerPoint",
        "archive" to "ZIP",
        "image" to "Bild",
        "text" to "Text",
        "video" to "Video",
        "audio" to "Audio",
        "markup" to "Web",
        "sourcecode" to "Code"
    )

    private val EXTENSION_TO_MIME = mapOf(
        "pdf" to "application/pdf",
        "doc" to "application/msword",
        "docx" to "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
        "odt" to "application/vnd.oasis.opendocument.text",
        "rtf" to "application/rtf",
        "xls" to "application/vnd.ms-excel",
        "xlsx" to "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
        "ods" to "application/vnd.oasis.opendocument.spreadsheet",
        "csv" to "text/csv",
        "ppt" to "application/vnd.ms-powerpoint",
        "pptx" to "application/vnd.openxmlformats-officedocument.presentationml.presentation",
        "odp" to "application/vnd.oasis.opendocument.presentation",
        "zip" to "application/zip",
        "png" to "image/png", "jpg" to "image/jpeg", "jpeg" to "image/jpeg", "gif" to "image/gif",
        "svg" to "image/svg+xml",
        "txt" to "text/plain", "md" to "text/markdown",
        "html" to "text/html", "htm" to "text/html",
        "mp4" to "video/mp4", "webm" to "video/webm", "mov" to "video/quicktime",
        "mp3" to "audio/mpeg", "m4a" to "audio/mp4", "wav" to "audio/wav"
    )

    private val GENERIC_MIMES = setOf("application/octet-stream", "application/force-download", "binary/octet-stream")

    fun extensionOf(name: String): String? =
        name.substringAfterLast('.', "").lowercase(Locale.ROOT).takeIf { it.isNotBlank() && it.length <= 5 }

    /** Moodle-Symbolname aus der Endung, null wenn unbekannt oder ohne Endung. */
    fun typeKeyForName(name: String): String? = extensionOf(name)?.let { EXTENSION_TO_TYPE[it] }

    /**
     * Kurzes Label für die Liste. Ist die Datei geladen ([localName]), zählt ihre
     * Endung; sonst der Symbolname der Kursseite.
     */
    fun label(typeKey: String?, localName: String?): String {
        val ext = localName?.let(::extensionOf)
        if (ext != null) {
            EXTENSION_TO_TYPE[ext]?.let { TYPE_LABELS[it] }?.let { return it }
            return ext.uppercase(Locale.ROOT)
        }
        return typeKey?.let { TYPE_LABELS[it] } ?: "Datei"
    }

    /** MIME-Typ fürs Öffnen: konkreter Server-Typ, sonst aus der Endung, sonst beliebiger Typ. */
    fun mimeFor(fileName: String, serverContentType: String?): String {
        val server = serverContentType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT)
        if (!server.isNullOrBlank() && server !in GENERIC_MIMES) return server
        return extensionOf(fileName)?.let { EXTENSION_TO_MIME[it] } ?: "*/*"
    }

    fun extensionForMime(mime: String?): String? {
        val clean = mime?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT) ?: return null
        return EXTENSION_TO_MIME.entries.firstOrNull { it.value == clean }?.key
    }

    /** Dateiname ohne Pfadtrenner und Steuerzeichen, nie leer. */
    fun safeFileName(name: String): String {
        val cleaned = name.replace(Regex("""[/\\:*?"<>|\u0000-\u001f]"""), "_").trim()
        return if (cleaned.trim('.', ' ').isEmpty()) "datei" else cleaned.take(120)
    }

    fun formatSize(bytes: Long): String {
        if (bytes < 1024) return "$bytes B"
        val units = listOf("KB", "MB", "GB")
        var value = bytes / 1024.0
        var unit = 0
        while (value >= 1000 && unit < units.lastIndex) {
            value /= 1024
            unit++
        }
        return String.format(Locale.GERMAN, "%.1f %s", value, units[unit])
    }
}
