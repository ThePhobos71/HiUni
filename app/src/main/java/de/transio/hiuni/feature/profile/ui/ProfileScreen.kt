package de.transio.hiuni.feature.profile.ui

import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.KeyboardArrowRight
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Mail
import androidx.compose.material.icons.outlined.Numbers
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import de.transio.hiuni.core.design.HiUniColors
import de.transio.hiuni.core.design.HiUniRadii
import de.transio.hiuni.core.design.components.HiUniTopBar
import de.transio.hiuni.feature.profile.ProfileRow
import de.transio.hiuni.feature.profile.ProfileSection
import de.transio.hiuni.feature.profile.ProfileUiState
import de.transio.hiuni.feature.profile.ProfileViewModel
import de.transio.hiuni.navigation.Destination

/** Größte Breite der Liste; auf Tablets bleibt sie so lesbar statt quer über den Schirm. */
private val MaxContentWidth = 640.dp

@Composable
fun ProfileScreen(
    onNavigate: (Destination) -> Unit,
    onBack: () -> Unit,
    viewModel: ProfileViewModel = hiltViewModel()
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val haptics = LocalHapticFeedback.current
    val itemModifier = Modifier.widthIn(max = MaxContentWidth).fillMaxWidth()

    Scaffold(
        containerColor = colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0)
    ) { padding ->
        Column(modifier = Modifier.fillMaxSize().padding(padding)) {
            HiUniTopBar(title = "Profil", onBack = onBack)

            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                item(key = "account") {
                    AccountBlock(
                        state = state,
                        modifier = itemModifier,
                        onLogin = { onNavigate(Destination.Settings) },
                        onMailClick = { mail ->
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_SENDTO, Uri.parse("mailto:$mail"))
                                )
                            }
                        },
                        onCopyMatrikel = { mtknr ->
                            haptics.performHapticFeedback(HapticFeedbackType.TextHandleMove)
                            clipboard.setText(AnnotatedString(mtknr))
                            Toast.makeText(context, "Matrikelnummer kopiert", Toast.LENGTH_SHORT).show()
                        }
                    )
                }

                state.sections.forEach { section ->
                    item(key = "label-${section.group.name}") {
                        GroupLabel(text = section.group.label, modifier = itemModifier)
                    }
                    item(key = "group-${section.group.name}") {
                        GroupCard(section = section, modifier = itemModifier, onNavigate = onNavigate)
                    }
                }

                item(key = "bottom-space") { Spacer(Modifier.height(80.dp)) }
            }
        }
    }
}

/**
 * Kontodaten als ein kompakter Block: Avatar links, Name und UID daneben, darunter
 * je eine Zeile für die Mail (Tippen schreibt eine Mail) und die Matrikelnummer
 * (Tippen kopiert sie).
 */
@Composable
private fun AccountBlock(
    state: ProfileUiState,
    modifier: Modifier,
    onLogin: () -> Unit,
    onMailClick: (String) -> Unit,
    onCopyMatrikel: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    val profile = state.profile
    val initials = buildString {
        profile.firstName?.take(1)?.let { append(it) }
        profile.nachname?.take(1)?.let { append(it) }
    }.uppercase().ifBlank { "?" }
    val mail = profile.mail?.takeIf { state.isAuthenticated && it.isNotBlank() }
    val matrikel = profile.matrikel?.takeIf { state.isAuthenticated && it.isNotBlank() }

    Surface(
        color = colors.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = modifier
    ) {
        Column {
            Row(
                modifier = Modifier.padding(16.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(52.dp)
                        .clip(CircleShape)
                        .background(colors.primaryContainer),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = initials,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.ExtraBold,
                        color = colors.primary
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = profile.fullName?.takeIf { state.isAuthenticated } ?: "Nicht angemeldet",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = colors.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    val subline = if (state.isAuthenticated) {
                        profile.uid?.takeIf { it.isNotBlank() }?.let { "UID $it" }
                    } else {
                        "Melde dich an, um dein Uni-Profil zu sehen."
                    }
                    subline?.let {
                        Text(
                            text = it,
                            style = MaterialTheme.typography.bodySmall,
                            color = semantics.onSurfaceMuted
                        )
                    }
                }
                if (!state.isAuthenticated) {
                    Surface(
                        color = colors.primary,
                        shape = RoundedCornerShape(HiUniRadii.pill),
                        onClick = onLogin
                    ) {
                        Text(
                            text = "Anmelden",
                            style = MaterialTheme.typography.labelLarge,
                            color = colors.onPrimary,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp)
                        )
                    }
                }
            }
            if (mail != null) {
                RowDivider(startIndent = 16.dp)
                AccountLine(
                    icon = Icons.Outlined.Mail,
                    text = mail,
                    clickLabel = "Mail schreiben",
                    onClick = { onMailClick(mail) }
                )
            }
            if (matrikel != null) {
                RowDivider(startIndent = 16.dp)
                AccountLine(
                    icon = Icons.Outlined.Numbers,
                    text = "Matrikel $matrikel",
                    clickLabel = "Matrikelnummer kopieren",
                    trailingIcon = Icons.Outlined.ContentCopy,
                    onClick = { onCopyMatrikel(matrikel) }
                )
            }
        }
    }
}

@Composable
private fun AccountLine(
    icon: ImageVector,
    text: String,
    clickLabel: String,
    onClick: () -> Unit,
    trailingIcon: ImageVector? = null
) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(onClickLabel = clickLabel, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = semantics.onSurfaceMuted,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = text,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        trailingIcon?.let {
            Icon(
                imageVector = it,
                contentDescription = null,
                tint = semantics.onSurfaceMuted,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** Abschnittsüberschrift in kleinen Versalien, wie "LAYOUT" in den Einstellungen. */
@Composable
private fun GroupLabel(text: String, modifier: Modifier) {
    Text(
        text = text.uppercase(),
        style = MaterialTheme.typography.labelSmall,
        color = HiUniColors.semantics.onSurfaceMuted,
        modifier = modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp)
    )
}

@Composable
private fun GroupCard(
    section: ProfileSection,
    modifier: Modifier,
    onNavigate: (Destination) -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        shape = RoundedCornerShape(HiUniRadii.card),
        modifier = modifier
    ) {
        Column {
            section.rows.forEachIndexed { index, row ->
                if (index > 0) RowDivider(startIndent = 60.dp)
                DestinationRow(row = row, onClick = { onNavigate(row.destination) })
            }
        }
    }
}

/**
 * Eine schlanke Zeile: Icon, Titel, rechts die Info und ein Pfeil. Die ganze Zeile ist
 * ein Button; TalkBack liest Titel und Info zusammen vor ("Noten, Schnitt 2,1").
 */
@Composable
private fun DestinationRow(row: ProfileRow, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val semantics = HiUniColors.semantics
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClickLabel = "öffnen", role = Role.Button, onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(RoundedCornerShape(HiUniRadii.smallPill))
                .background(colors.primaryContainer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = row.destination.icon,
                contentDescription = null,
                tint = colors.primary,
                modifier = Modifier.size(18.dp)
            )
        }
        Text(
            text = row.destination.label,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f)
        )
        row.info?.let { info ->
            Text(
                text = info,
                style = if (row.isLive) {
                    MaterialTheme.typography.labelLarge
                } else {
                    MaterialTheme.typography.bodyMedium
                },
                fontWeight = if (row.isLive) FontWeight.SemiBold else FontWeight.Normal,
                color = if (row.isLive) colors.primary else semantics.onSurfaceMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.widthIn(max = 180.dp)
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

@Composable
private fun RowDivider(startIndent: androidx.compose.ui.unit.Dp) {
    HorizontalDivider(
        color = MaterialTheme.colorScheme.outline.copy(alpha = 0.3f),
        modifier = Modifier.padding(start = startIndent)
    )
}
