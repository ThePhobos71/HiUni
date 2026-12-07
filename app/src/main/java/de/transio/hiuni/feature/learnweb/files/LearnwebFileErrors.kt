package de.transio.hiuni.feature.learnweb.files

import java.io.IOException

/** Fehler beim Laden einer Learnweb-Datei, jeweils mit einer Meldung für die Oberfläche. */
open class LearnwebFileException(message: String) : IOException(message)

/** Learnweb hat auf die Anmeldeseite umgeleitet, auch nach einer erneuten Anmeldung. */
class LearnwebAuthExpiredException :
    LearnwebFileException("Anmeldung im Learnweb abgelaufen, bitte in den Einstellungen neu anmelden")

/** Die Datei ist kein Typ, den die App an eine andere App weitergibt (etwa APK oder HTML). */
class LearnwebNotOpenableException :
    LearnwebFileException("Diese Datei lässt sich in der App nicht öffnen, bitte im Browser öffnen")

/** Der Link oder die Weiterleitung führt aus der Learnweb-Instanz heraus. */
class LearnwebForeignHostException :
    LearnwebFileException("Die Datei liegt nicht im Learnweb und wird nicht geladen, bitte im Browser öffnen")

/** Learnweb hat statt der Datei eine Seite geliefert. */
class LearnwebUnexpectedPageException :
    LearnwebFileException("Learnweb hat statt der Datei eine Seite geliefert, bitte im Browser öffnen")
