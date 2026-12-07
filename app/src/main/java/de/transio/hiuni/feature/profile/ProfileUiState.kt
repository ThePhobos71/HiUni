package de.transio.hiuni.feature.profile

import de.transio.hiuni.core.auth.UserProfile
import de.transio.hiuni.navigation.Destination

/**
 * Eine Zeile der Profilseite. [info] steht rechts: eine Live-Info ([isLive]) oder
 * der ruhige Untertitel des Ziels, `null` für eine Zeile ohne Zusatz.
 */
data class ProfileRow(
    val destination: Destination,
    val info: String?,
    val isLive: Boolean
)

/** Ein Abschnitt der Profilseite mit fertigen Zeilen. */
data class ProfileSection(val group: ProfileGroup, val rows: List<ProfileRow>)

/**
 * Snapshot der Profil-Seite. `profile` ist immer non-null (siehe [UserProfile.EMPTY]),
 * `isAuthenticated` entscheidet, ob der Anmelde-Hinweis oder die Kontodaten erscheinen.
 */
data class ProfileUiState(
    val profile: UserProfile,
    val isAuthenticated: Boolean,
    val sections: List<ProfileSection> = emptyList()
) {
    companion object {
        val EMPTY = ProfileUiState(profile = UserProfile.EMPTY, isAuthenticated = false)
    }
}
