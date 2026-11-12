package de.wagnerflo.keytender.notify

import de.wagnerflo.keytender.core.CheckResult
import de.wagnerflo.keytender.core.Failure
import de.wagnerflo.keytender.core.ProfileCheck
import de.wagnerflo.keytender.data.Assessment
import de.wagnerflo.keytender.data.CertHealth
import de.wagnerflo.keytender.data.NoticeKind
import de.wagnerflo.keytender.notify.NoticeAction.Cancel
import de.wagnerflo.keytender.notify.NoticeAction.Show
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration

class NoticesTest {
    private val key = Notices.profileKey("phone")
    private val unreachable = Failure(Failure.Kind.UNREACHABLE, "away")
    private val rejected = Failure(Failure.Kind.REJECTED, "no")

    private fun profile(
        health: CertHealth = CertHealth.VALID,
        remaining: Duration? = Duration.ofDays(25),
        warn: Boolean = false,
        failure: Failure? = null,
        needsToken: Boolean = false,
        alias: String = "phone",
    ) =
        ProfileCheck(
            alias,
            Assessment(
                health,
                renewalDue = false,
                warn = warn,
                remaining = remaining,
                lifetime = Duration.ofDays(30),
            ),
            renewed = false,
            failure = null,
            needsToken = needsToken,
            lastFailure = failure,
        )

    private fun result(
        vararg p: ProfileCheck,
        roleLost: Boolean = false,
    ) = CheckResult(roleLost, p.toList())

    private fun kinds(r: CheckResult) =
        Notices.noticesFor(r).map { it.kind }

    /** The kinds of notices for one profile. */
    private fun kinds(p: ProfileCheck) = kinds(result(p))

    private fun single(p: ProfileCheck) =
        Notices.noticesFor(result(p)).single()

    private val none = emptyList<NoticeKind>()

    // --- What is shown -----------------------------------------------

    @Test
    fun `healthy and freshly renewed profiles show nothing`() {
        assertEquals(emptyList<NoticeKind>(), kinds(result(profile())))
    }

    @Test
    fun `unreachable CA alone does not notify`() {
        assertEquals(
            none,
            kinds(profile(CertHealth.ERROR, failure = unreachable)),
        )
    }

    @Test
    fun `lasting errors notify at once`() {
        assertEquals(
            listOf(NoticeKind.FAILING),
            kinds(profile(CertHealth.ERROR, failure = rejected)),
        )
    }

    @Test
    fun `warning threshold notifies only while renewal fails`() {
        val days5 = Duration.ofDays(5)
        val warnOnly = profile(remaining = days5, warn = true)
        assertEquals(none, kinds(warnOnly))
        val n = single(
            profile(
                CertHealth.ERROR, days5,
                warn = true, failure = unreachable,
            ),
        )
        assertEquals(NoticeKind.WARNING, n.kind)
        assertEquals(days5, n.remaining)
        assertEquals(unreachable, n.failure)
        assertTrue(n.retry)
    }

    @Test
    fun `expired and needs token`() {
        assertEquals(
            listOf(NoticeKind.EXPIRED),
            kinds(
                profile(
                    CertHealth.EXPIRED, Duration.ZERO,
                    failure = unreachable,
                ),
            ),
        )
        val refused = Failure(Failure.Kind.RENEWAL_REFUSED, "refused")
        val n = single(
            profile(
                CertHealth.EXPIRED, Duration.ZERO,
                failure = refused, needsToken = true,
            ),
        )
        assertEquals(NoticeKind.NEEDS_TOKEN, n.kind)
        assertEquals(false, n.retry)
    }

    @Test
    fun `failed setup without certificate is left to the UI`() {
        assertEquals(
            none,
            kinds(
                profile(
                    CertHealth.NO_CERTIFICATE, null, failure = rejected,
                ),
            ),
        )
    }

    @Test
    fun `lost role replaces the profile notifications`() {
        val r = result(
            profile(CertHealth.ERROR, failure = rejected),
            roleLost = true,
        )
        val n = Notices.noticesFor(r).single()
        assertEquals(Notices.ROLE_KEY, n.key)
        assertEquals(NoticeKind.ROLE_LOST, n.kind)
    }

    // --- Plan --------------------------------------------------------

    private val failing =
        result(profile(CertHealth.ERROR, failure = rejected))
    private val expired = result(
        profile(
            CertHealth.EXPIRED, Duration.ZERO, failure = unreachable),
    )
    private val wasFailing = mapOf(key to NoticeKind.FAILING)

    @Test
    fun `new problem alerts and is stored`() {
        val plan = Notices.plan(
            failing,
            enabled = true,
            previous = emptyMap(),
            active = emptySet(),
        )
        assertEquals(1, plan.actions.size)
        assertTrue((plan.actions.single() as Show).alert)
        assertEquals(mapOf(key to NoticeKind.FAILING), plan.notified)
    }

    @Test
    fun `same problem still shown updates silently`() {
        val plan = Notices.plan(failing, true, wasFailing, setOf(key))
        assertEquals(false, (plan.actions.single() as Show).alert)
    }

    @Test
    fun `dismissed stays dismissed until it gets worse`() {
        val same =
            Notices.plan(failing, true, wasFailing, active = emptySet())
        assertEquals(emptyList<NoticeAction>(), same.actions)
        assertEquals(mapOf(key to NoticeKind.FAILING), same.notified)

        val worse =
            Notices.plan(expired, true, wasFailing, active = emptySet())
        assertTrue((worse.actions.single() as Show).alert)
        assertEquals(NoticeKind.EXPIRED, worse.notified[key])
    }

    @Test
    fun `solved problem is removed and forgotten`() {
        val plan = Notices.plan(
            result(profile()), true,
            mapOf(key to NoticeKind.EXPIRED), setOf(key),
        )
        assertEquals(listOf<NoticeAction>(Cancel(key)), plan.actions)
        assertEquals(emptyMap<String, NoticeKind>(), plan.notified)
    }

    @Test
    fun `deleted profile loses its notification`() {
        val plan = Notices.plan(result(), true, wasFailing, setOf(key))
        assertEquals(listOf<NoticeAction>(Cancel(key)), plan.actions)
    }

    @Test
    fun `disabled cancels everything`() {
        val plan = Notices.plan(
            failing,
            enabled = false,
            previous = wasFailing,
            active = setOf(key),
        )
        assertEquals(listOf<NoticeAction>(Cancel(key)), plan.actions)
        assertEquals(emptyMap<String, NoticeKind>(), plan.notified)
    }

    @Test
    fun `role lost and recovered`() {
        val roleLost = result(roleLost = true)
        val lost = Notices.plan(roleLost, true, wasFailing, setOf(key))
        val roleNotice = Notices.noticesFor(roleLost).single()
        assertEquals(
            listOf(Cancel(key), Show(roleNotice, alert = true)),
            lost.actions,
        )

        val text = "The key was lost; enroll again with a new token"
        val needsToken = result(
            profile(
                CertHealth.NO_CERTIFICATE, null,
                needsToken = true,
                failure = Failure(Failure.Kind.KEY_MISSING, text),
            ),
        )
        val back = Notices.plan(
            needsToken, true, lost.notified, setOf(Notices.ROLE_KEY))
        assertEquals(Cancel(Notices.ROLE_KEY), back.actions.first())
        val shown = back.actions.last() as Show
        assertTrue(shown.alert)
        assertEquals(text, shown.notice.failure?.message)
    }
}
