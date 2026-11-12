package de.wagnerflo.keytender.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ValidationTest {
    private fun assertProblem(
        problems: List<Problem>,
        expected: Problem,
    ) =
        assertTrue(
            "expected $expected in $problems",
            expected in problems,
        )

    private fun assertProblem(p: Profile, expected: Problem) =
        assertProblem(Validation.profile(p), expected)

    private val aliases = setOf("ha-client")

    private fun assertProblem(e: PolicyEntry, expected: Problem) =
        assertProblem(Validation.policy(listOf(e), aliases), expected)

    private fun where(e: PolicyEntry) = "${e.packageName} ${e.hostPort}"

    @Test
    fun `example profile is valid`() =
        assertEquals(
            emptyList<Problem>(), Validation.profile(profile()))

    @Test
    fun `profile problems`() {
        val alias = Problem.AliasInvalid
        assertProblem(profile(alias = "ha client"), alias)
        assertProblem(profile(alias = "HA-client"), alias)
        assertProblem(profile(alias = "ha.client"), alias)
        assertProblem(profile(alias = "ha_client"), alias)
        assertProblem(profile(alias = "-ha"), alias)
        assertProblem(profile(alias = "a".repeat(64)), alias)
        assertProblem(
            profile().copy(commonName = " "), Problem.CommonNameEmpty)
        assertProblem(
            profile().copy(caUrl = "http://ca.example.org:9000"),
            Problem.CaUrlNotHttps,
        )
        assertProblem(
            profile().copy(caUrl = "https://"), Problem.CaUrlInvalid)
        assertProblem(
            profile().copy(caUrl = "https:///path"),
            Problem.CaUrlNoHost,
        )
        assertProblem(
            profile().copy(rootFingerprint = "A".repeat(64)),
            Problem.FingerprintInvalid,
        )
        assertProblem(
            profile().copy(rootFingerprint = "a".repeat(63)),
            Problem.FingerprintInvalid,
        )
        assertProblem(
            profile(renewBeforeDays = 0, warnBeforeDays = 0),
            Problem.RenewOutOfRange,
        )
        assertProblem(
            profile(renewBeforeDays = 7, warnBeforeDays = 7),
            Problem.WarnNotBeforeRenew,
        )
    }

    @Test
    fun `valid policy`() {
        val entries =
            listOf(entry(), entry(packageName = "app.vanadium.browser"))
        assertEquals(
            emptyList<Problem>(),
            Validation.policy(entries, aliases),
        )
    }

    @Test
    fun `policy problems`() {
        fun check(e: PolicyEntry, problem: (String) -> Problem) =
            assertProblem(e, problem(where(e)))
        val other = entry(alias = "other")
        assertProblem(
            other, Problem.NoSuchProfile(where(other), "other"))
        check(entry(port = 0), Problem::PortInvalid)
        check(entry(port = 70000), Problem::PortInvalid)
        check(entry(host = "HA.example.org"), Problem::HostInvalid)
        check(
            entry(host = "https://ha.example.org"),
            Problem::HostInvalid,
        )
        check(
            entry(packageName = "nodots"), Problem::PackageInvalid)
        check(
            entry(host = "ha-client.keytender.internal"),
            Problem::HostReserved,
        )
        assertProblem(
            Validation.policy(listOf(entry(), entry()), aliases),
            Problem.ListedTwice(where(entry())),
        )
    }

    @Test
    fun `settings problems`() {
        assertEquals(
            emptyList<Problem>(),
            Validation.settings(Settings()),
        )
        assertProblem(
            Validation.settings(Settings(checkIntervalHours = 0)),
            Problem.IntervalOutOfRange,
        )
    }
}
