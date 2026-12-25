package de.wagnerflo.keytender.screenshots

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.tooling.preview.Preview
import androidx.navigation.compose.rememberNavController
import com.android.tools.screenshot.PreviewTest
import de.wagnerflo.keytender.core.AppTarget
import de.wagnerflo.keytender.data.Assessment
import de.wagnerflo.keytender.data.CertHealth
import de.wagnerflo.keytender.data.CertStatus
import de.wagnerflo.keytender.data.KeyStorage
import de.wagnerflo.keytender.data.LogEvent
import de.wagnerflo.keytender.data.LogEventType
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.Profile
import de.wagnerflo.keytender.data.aliasFromCommonName
import de.wagnerflo.keytender.ui.AppNavigation
import de.wagnerflo.keytender.ui.KeyTenderTheme
import de.wagnerflo.keytender.ui.access.AccessContent
import de.wagnerflo.keytender.ui.common.InstalledApp
import de.wagnerflo.keytender.ui.common.InstalledApps
import de.wagnerflo.keytender.ui.common.LocalInstalledApps
import de.wagnerflo.keytender.ui.common.Remaining
import de.wagnerflo.keytender.ui.log.LogContent
import de.wagnerflo.keytender.ui.overview.OverviewContent
import de.wagnerflo.keytender.ui.overview.ProfileCard
import de.wagnerflo.keytender.ui.profile.CertificateInfo
import de.wagnerflo.keytender.ui.profile.ProfileContent
import de.wagnerflo.keytender.ui.profile.ProfileState
import de.wagnerflo.keytender.ui.wizard.AccessStepContent
import de.wagnerflo.keytender.ui.wizard.CaStepContent
import de.wagnerflo.keytender.ui.wizard.WizardContent
import de.wagnerflo.keytender.ui.wizard.WizardStep
import java.time.Duration
import java.time.Instant
import java.util.Locale
import java.util.TimeZone

// The screenshots for F-Droid (Screenshot1… to Screenshot6…, copied
// to fastlane/ by the Gradle task copyScreenshots). Fixed sample data
// with neutral names; nothing here ends up in an APK.

private const val PHONE = "spec:width=411dp,height=891dp"

private val NOW = Instant.parse("2026-12-24T10:00:00Z")
private val LIFETIME = Duration.ofDays(30)
private val HOME = aliasFromCommonName("home", emptySet())
private val WORK = aliasFromCommonName("work", setOf(HOME))
private val FINGERPRINT =
    "3b5c9e2f0a7d4c1e8b6f2a9d0c3e5f7a1b4d6e8f0a2c4e6b8d1f3a5c7e9b0d2f"

private const val HA = "io.homeassistant.companion.android"
private const val VANADIUM = "app.vanadium.browser"
private const val NEXTCLOUD = "com.nextcloud.client"
private const val JELLYFIN = "org.jellyfin.mobile"

private const val HOME_HOST = "home.example.org"
private const val MEDIA_HOST = "media.example.org"
private const val WORK_HOST = "cloud.example.com"

/** App names, and plain colored circles as icons. */
private object SampleApps : InstalledApps {
    private val apps = mapOf(
        HA to ("Home Assistant" to 0xFF18BCF2),
        VANADIUM to ("Vanadium" to 0xFF5C6BC0),
        NEXTCLOUD to ("Nextcloud" to 0xFF0082C9),
        JELLYFIN to ("Jellyfin" to 0xFFAA5CC3),
    )

    override fun label(packageName: String) =
        apps[packageName]?.first ?: packageName

    override fun icon(packageName: String): ImageBitmap? {
        val color = apps[packageName]?.second ?: return null
        val bitmap = ImageBitmap(96, 96)
        val paint = Paint().apply { this.color = Color(color) }
        Canvas(bitmap).drawCircle(Offset(48f, 48f), 48f, paint)
        return bitmap
    }

    override fun launcherApps() =
        apps.map { (pkg, app) -> InstalledApp(pkg, app.first) }
            .sortedBy { it.label }
}

/** Theme, sample apps and a navigation that goes nowhere. */
@Composable
private fun Screen(content: @Composable (AppNavigation) -> Unit) {
    // Dates in the same zone and format on every computer.
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"))
    Locale.setDefault(Locale.US)
    val nav = AppNavigation(rememberNavController())
    KeyTenderTheme {
        CompositionLocalProvider(
            LocalInstalledApps provides SampleApps) {
            content(nav)
        }
    }
}

private fun assessment(daysLeft: Long, health: CertHealth) =
    Assessment(
        health,
        renewalDue = health == CertHealth.RENEWAL_DUE,
        warn = false,
        remaining = Duration.ofDays(daysLeft),
        lifetime = LIFETIME,
    )

private fun card(alias: String, cn: String, daysLeft: Long) =
    assessment(daysLeft, CertHealth.VALID).let {
        ProfileCard(
            alias, cn, it, needsToken = false,
            remaining = Remaining.of(it.remaining, it.lifetime),
        )
    }

private val ENTRIES = listOf(
    PolicyEntry(HA, HOME_HOST, 443, HOME),
    PolicyEntry(JELLYFIN, MEDIA_HOST, 8920, HOME),
    PolicyEntry(VANADIUM, HOME_HOST, 443, HOME),
    PolicyEntry(VANADIUM, WORK_HOST, 443, WORK),
    PolicyEntry(NEXTCLOUD, WORK_HOST, 443, WORK),
)

@PreviewTest
@Preview(device = PHONE)
@Composable
fun Screenshot1Overview() =
    Screen { nav ->
        OverviewContent(
            nav = nav,
            cards = listOf(
                card(HOME, "home", 18),
                card(WORK, "work", 27),
            ),
            roleHeld = true,
            busy = false,
            notificationsBlocked = false,
            backgroundRestricted = false,
            localNetworkBlocked = false,
            snackbar = remember { SnackbarHostState() },
            onRequestRole = {},
            onTurnOffNotifications = {},
            onAllowNotifications = {},
            onAllowLocalNetwork = {},
        )
    }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun Screenshot2Profile() =
    Screen { nav ->
        val assessment = assessment(18, CertHealth.VALID)
        val state = ProfileState.Shown(
            profile = Profile(
                HOME, "home", "https://ca.example.org:9000",
                FINGERPRINT,
            ),
            status = CertStatus(
                serial = "5e1f0c9a7b3d2e4f",
                notBefore = NOW.minus(Duration.ofDays(12)),
                notAfter = NOW.plus(Duration.ofDays(18)),
                keyStorage = KeyStorage.TEE,
                lastRenewal = NOW.minus(Duration.ofDays(12)),
                lastCheck = NOW.minus(Duration.ofHours(2)),
            ),
            assessment = assessment,
            remaining =
                Remaining.of(assessment.remaining, assessment.lifetime),
            usedBy = ENTRIES.filter { it.alias == HOME },
            isLastProfile = false,
        )
        ProfileContent(
            nav = nav,
            alias = HOME,
            state = state,
            certificate = CertificateInfo(
                "CN=Example Intermediate CA,O=Example", FINGERPRINT),
            busy = false,
            snackbar = remember { SnackbarHostState() },
            onRenew = {},
            onEnroll = {},
            onEditThresholds = {},
            onDelete = {},
            onMessage = {},
        )
    }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun Screenshot3WizardCa() =
    Screen { nav ->
        WizardContent(
            nav = nav,
            step = WizardStep.CA,
            created = null,
            busy = false,
            canProceed = true,
            canCreate = true,
            snackbar = remember { SnackbarHostState() },
            onBack = { false },
            onNext = {},
            onCreate = {},
        ) {
            CaStepContent(
                caUrl = "https://ca.example.org:9000",
                fingerprint = FINGERPRINT,
                prefilledFrom = null,
                rootSubject = "CN=Example Root CA,O=Example",
                problems = emptyList(),
                busy = false,
                onCaUrl = {},
                onFingerprint = {},
                onOtherCa = {},
                onCheck = {},
            )
        }
    }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun Screenshot4WizardApps() =
    Screen { nav ->
        WizardContent(
            nav = nav,
            step = WizardStep.ACCESS,
            created = null,
            busy = false,
            canProceed = true,
            canCreate = true,
            snackbar = remember { SnackbarHostState() },
            onBack = { true },
            onNext = {},
            onCreate = {},
        ) {
            AccessStepContent(
                targets = listOf(
                    AppTarget(HA, HOME_HOST, 443),
                    AppTarget(VANADIUM, HOME_HOST, 443),
                ),
                onRemove = {},
                onAdd = {},
            )
        }
    }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun Screenshot5Access() =
    Screen { nav ->
        AccessContent(
            nav = nav,
            entries = ENTRIES,
            hasProfiles = true,
            dirty = false,
            busy = false,
            snackbar = remember { SnackbarHostState() },
            onAdd = {},
            onRemove = {},
            onDiscard = {},
            onSave = {},
        )
    }

@PreviewTest
@Preview(device = PHONE)
@Composable
fun Screenshot6Log() =
    Screen { nav ->
        fun at(daysAgo: Long, hours: Long = 0) =
            NOW.minus(Duration.ofDays(daysAgo).plusHours(hours))
        LogContent(
            nav = nav,
            events = listOf(
                LogEvent(
                    at(42), LogEventType.ROLE_GRANTED,
                    detail = "2 app entries",
                ),
                LogEvent(
                    at(42), LogEventType.ENROLLED, HOME,
                    "serial 2c7e9a1b, valid until 2026-12-12T10:00Z",
                ),
                LogEvent(
                    at(33), LogEventType.POLICY_CHANGED,
                    detail = "5 app entries",
                ),
                LogEvent(
                    at(33), LogEventType.ENROLLED, WORK,
                    "serial 7d4b0e2f, valid until 2026-12-21T10:00Z",
                ),
                LogEvent(
                    at(12, 3), LogEventType.ERROR, HOME,
                    "POST /1.0/renew: SocketTimeoutException: " +
                        "connect timed out",
                ),
                LogEvent(
                    at(12), LogEventType.RENEWED, HOME,
                    "serial 5e1f0c9a7b3d2e4f, valid until " +
                        "2027-01-11T10:00Z",
                ),
                LogEvent(
                    at(3), LogEventType.RENEWED, WORK,
                    "serial 9a3c5e7f, valid until 2027-01-20T10:00Z",
                ),
            ),
            alias = null,
            errorsOnly = false,
            onAlias = {},
            onErrorsOnly = {},
        )
    }
