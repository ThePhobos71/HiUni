package de.transio.hiuni.feature.about.ui

import android.content.Intent
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.QrCode2
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.SystemUpdate
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import de.transio.hiuni.BuildConfig
import de.transio.hiuni.R
import de.transio.hiuni.core.design.HiUniColors
import de.transio.hiuni.core.design.HiUniRadii
import de.transio.hiuni.feature.about.ABOUT_DATA_SOURCES
import de.transio.hiuni.feature.about.ABOUT_OSS_LIBRARIES
import de.transio.hiuni.feature.about.HIUNI_RELEASES_URL
import de.transio.hiuni.feature.about.QrMatrix
import de.transio.hiuni.feature.about.buildQrMatrix
import de.transio.hiuni.feature.about.formatVersionLine
import de.transio.hiuni.feature.settings.ui.SectionCard
import kotlinx.coroutines.delay

/**
 * Über-Seite: App-Infos, Weitergabe per QR-Code, Datenquellen, Datenschutz und
 * Lizenzen. Tab-Screen, daher eigener Kopf ohne Zurück-Pfeil (wie Einstellungen).
 */
@Composable
fun AboutScreen(onOpenUpdates: () -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        AboutHeader()
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item { AppInfoCard() }
            item { ShareAppCard() }
            item { UpdatesRow(onClick = onOpenUpdates) }
            item { DataSourcesCard() }
            item { PrivacyCard() }
            item { LicensesCard() }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
}

@Composable
private fun AboutHeader() {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.surface)
            .statusBarsPadding()
            .padding(start = 22.dp, end = 22.dp, top = 22.dp, bottom = 18.dp)
    ) {
        Text(
            text = "Über HiUni",
            style = MaterialTheme.typography.headlineLarge,
            color = colors.onSurface
        )
        Text(
            text = "Version, Weitergabe und Hintergründe",
            style = MaterialTheme.typography.bodyMedium,
            color = HiUniColors.semantics.onSurfaceMuted,
            modifier = Modifier.padding(top = 4.dp)
        )
    }
}

// --- Kopf-Karte -------------------------------------------------------------

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AppInfoCard() {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                AppIcon()
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "HiUni",
                        style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface
                    )
                    Text(
                        text = "Begleit-App für Studierende der Universität Hildesheim",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantics.onSurfaceMuted
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Stundenplan, Noten, Mails, Mensa und mehr an einem Ort. " +
                    "Privat und freiwillig entwickelt, kostenlos und ohne Werbung.",
                style = MaterialTheme.typography.bodyMedium,
                color = colors.onSurface
            )
            Spacer(Modifier.height(12.dp))
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                InfoPill(
                    text = "Version " + formatVersionLine(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE),
                    background = colors.primaryContainer,
                    content = colors.primary
                )
                InfoPill(
                    text = if (BuildConfig.DEBUG) "Debug" else "Release",
                    background = if (BuildConfig.DEBUG) semantics.amberSurface else semantics.greenSurface,
                    content = if (BuildConfig.DEBUG) semantics.amber else semantics.green
                )
                if (BuildConfig.GIT_COMMIT.isNotBlank()) {
                    InfoPill(
                        text = BuildConfig.GIT_COMMIT,
                        background = semantics.surfaceAlt,
                        content = semantics.onSurfaceMuted
                    )
                }
            }
        }
    }
}

/**
 * Standard-Launcher-Icon aus Hinter- und Vordergrund-Vektor. Adaptive Icons sind
 * 108dp groß, sichtbar sind die inneren 72dp: deshalb überdimensioniert gezeichnet
 * und auf die Kachel zugeschnitten.
 */
@Composable
private fun AppIcon() {
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(HiUniRadii.tile)),
        contentAlignment = Alignment.Center
    ) {
        Image(
            painter = painterResource(R.drawable.ic_launcher_background),
            contentDescription = null,
            modifier = Modifier.requiredSize(84.dp)
        )
        Image(
            painter = painterResource(R.drawable.ic_launcher_foreground),
            contentDescription = "HiUni-Logo",
            modifier = Modifier.requiredSize(84.dp)
        )
    }
}

@Composable
private fun InfoPill(text: String, background: Color, content: Color) {
    Surface(color = background, shape = RoundedCornerShape(HiUniRadii.smallPill)) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = content,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
        )
    }
}

// --- App weitergeben ----------------------------------------------------------

@Composable
private fun ShareAppCard() {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val semantics = HiUniColors.semantics
    var copied by remember { mutableStateOf(false) }

    // Kurze Bestätigung im Button, danach wieder Ausgangszustand.
    LaunchedEffect(copied) {
        if (copied) {
            delay(2_000)
            copied = false
        }
    }

    SectionCard(
        icon = Icons.Outlined.QrCode2,
        title = "App weitergeben",
        subtitle = "QR-Code scannen und die neueste APK laden"
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            QrCode(content = HIUNI_RELEASES_URL)
            Spacer(Modifier.height(10.dp))
            Text(
                text = HIUNI_RELEASES_URL.removePrefix("https://"),
                style = MaterialTheme.typography.bodySmall,
                color = semantics.onSurfaceMuted,
                textAlign = TextAlign.Center
            )
            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                ActionPill(
                    icon = Icons.Outlined.Share,
                    label = "Link teilen",
                    filled = true,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_SUBJECT, "HiUni")
                            putExtra(
                                Intent.EXTRA_TEXT,
                                "HiUni, die Begleit-App für die Uni Hildesheim: $HIUNI_RELEASES_URL"
                            )
                        }
                        context.startActivity(Intent.createChooser(send, "HiUni teilen"))
                    }
                )
                ActionPill(
                    icon = if (copied) Icons.Outlined.Check else Icons.Outlined.ContentCopy,
                    label = if (copied) "Kopiert" else "Link kopieren",
                    filled = false,
                    modifier = Modifier.weight(1f),
                    onClick = {
                        clipboard.setText(AnnotatedString(HIUNI_RELEASES_URL))
                        copied = true
                    }
                )
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = "Beim ersten Installieren fragt Android, ob Installationen aus " +
                    "unbekannten Quellen erlaubt werden sollen.",
                style = MaterialTheme.typography.bodySmall,
                color = semantics.onSurfaceMuted,
                textAlign = TextAlign.Center
            )
        }
    }
}

/**
 * QR-Code immer dunkel auf Weiß mit Ruhezone, auch im Dark Mode: invertierte Codes
 * lesen viele Scanner nicht. Die Matrix entsteht einmal pro Inhalt.
 */
@Composable
private fun QrCode(content: String) {
    val matrix = remember(content) { buildQrMatrix(content) }
    Surface(
        color = Color.White,
        shape = RoundedCornerShape(HiUniRadii.tile),
        modifier = Modifier.semantics { contentDescription = "QR-Code zur Download-Seite von HiUni" }
    ) {
        QrCanvas(
            matrix = matrix,
            modifier = Modifier
                .padding(16.dp)
                .size(184.dp)
        )
    }
}

@Composable
private fun QrCanvas(matrix: QrMatrix, modifier: Modifier) {
    Canvas(modifier = modifier) {
        val module = size.minDimension / matrix.size
        val cell = Size(module + 0.5f, module + 0.5f) // leichte Überlappung gegen Haarlinien
        for (y in 0 until matrix.size) {
            for (x in 0 until matrix.size) {
                if (matrix[x, y]) {
                    drawRect(
                        color = Color.Black,
                        topLeft = Offset(x * module, y * module),
                        size = cell
                    )
                }
            }
        }
    }
}

@Composable
private fun ActionPill(
    icon: ImageVector,
    label: String,
    filled: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (filled) colors.primary else colors.primaryContainer,
        shape = RoundedCornerShape(HiUniRadii.pill),
        onClick = onClick,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center
        ) {
            val tint = if (filled) colors.onPrimary else colors.primary
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.labelLarge,
                color = tint
            )
        }
    }
}

// --- Updates ------------------------------------------------------------------

@Composable
private fun UpdatesRow(onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        onClick = onClick,
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            modifier = Modifier.padding(16.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Surface(color = colors.primaryContainer, shape = RoundedCornerShape(HiUniRadii.tile)) {
                Icon(
                    imageVector = Icons.Outlined.SystemUpdate,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.padding(8.dp)
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Updates",
                    style = MaterialTheme.typography.titleMedium,
                    color = colors.onSurface
                )
                Text(
                    text = "Nach neuen Versionen auf GitHub suchen",
                    style = MaterialTheme.typography.bodySmall,
                    color = semantics.onSurfaceMuted
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Outlined.KeyboardArrowRight,
                contentDescription = null,
                tint = semantics.onSurfaceMuted,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

// --- Datenquellen -------------------------------------------------------------

@Composable
private fun DataSourcesCard() {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    SectionCard(
        icon = Icons.Outlined.Dns,
        title = "Datenquellen",
        subtitle = "Woher die Inhalte in der App kommen"
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            ABOUT_DATA_SOURCES.forEach { source ->
                Column {
                    Text(
                        text = source.title,
                        style = MaterialTheme.typography.labelLarge,
                        color = colors.onSurface
                    )
                    Text(
                        text = source.detail,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantics.onSurfaceMuted
                    )
                }
            }
            Spacer(Modifier.height(2.dp))
            Surface(color = semantics.amberSurface, shape = RoundedCornerShape(HiUniRadii.smallPill)) {
                Text(
                    text = "HiUni ist keine offizielle App der Universität Hildesheim. " +
                        "Angaben ohne Gewähr, maßgeblich sind die Originalseiten.",
                    style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurface,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                )
            }
        }
    }
}

// --- Datenschutz --------------------------------------------------------------

@Composable
private fun PrivacyCard() {
    SectionCard(
        icon = Icons.Outlined.Shield,
        title = "Datenschutz",
        subtitle = "Was gespeichert und wohin gesendet wird"
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            PrivacyParagraph(
                "Alle Daten liegen nur auf deinem Gerät. Die Datenbank ist mit SQLCipher " +
                    "verschlüsselt, Zugangsdaten und der Datenbank-Schlüssel liegen in einem " +
                    "über den Android Keystore verschlüsselten Speicher."
            )
            PrivacyParagraph(
                "Die App spricht direkt mit den oben genannten Diensten. Es gibt kein " +
                    "Tracking, keine Werbung und keine Analyse-Tools."
            )
            PrivacyParagraph(
                "Push-Sync: Damit die App im Hintergrund aktualisiert, meldet sie ein " +
                    "Firebase-Push-Token beim HiUni-Push-Server an. Der Server kennt nur dieses " +
                    "Token, keine Zugangsdaten oder Inhalte. Abschaltbar unter Einstellungen, " +
                    "Synchronisation."
            )
            PrivacyParagraph(
                "Updates: Die App fragt die neueste Version bei GitHub ab und lädt die APK " +
                    "von dort."
            )
            PrivacyParagraph(
                "Die Schriftart lädt Android über die Google-Play-Dienste nach."
            )
        }
    }
}

@Composable
private fun PrivacyParagraph(text: String) {
    Text(
        text = text,
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurface
    )
}

// --- Lizenzen -----------------------------------------------------------------

@Composable
private fun LicensesCard() {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    var expanded by remember { mutableStateOf(false) }
    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { expanded = !expanded }
                    .padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Surface(color = colors.primaryContainer, shape = RoundedCornerShape(HiUniRadii.tile)) {
                    Icon(
                        imageVector = Icons.Outlined.Description,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.padding(8.dp)
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Open-Source-Lizenzen",
                        style = MaterialTheme.typography.titleMedium,
                        color = colors.onSurface
                    )
                    Text(
                        text = "${ABOUT_OSS_LIBRARIES.size} eingebundene Bibliotheken",
                        style = MaterialTheme.typography.bodySmall,
                        color = semantics.onSurfaceMuted
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Einklappen" else "Ausklappen",
                    tint = semantics.onSurfaceMuted
                )
            }
            if (expanded) {
                Column(modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp)) {
                    ABOUT_OSS_LIBRARIES.forEachIndexed { index, lib ->
                        if (index > 0) {
                            HorizontalDivider(color = colors.outlineVariant.copy(alpha = 0.5f))
                        }
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = lib.name,
                                style = MaterialTheme.typography.bodySmall,
                                color = colors.onSurface,
                                modifier = Modifier.weight(1f)
                            )
                            Text(
                                text = lib.license,
                                style = MaterialTheme.typography.bodySmall,
                                color = semantics.onSurfaceMuted,
                                textAlign = TextAlign.End,
                                modifier = Modifier.weight(0.8f)
                            )
                        }
                    }
                }
            }
        }
    }
}
