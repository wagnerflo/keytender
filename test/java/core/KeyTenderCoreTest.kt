package de.wagnerflo.keytender.core

import de.wagnerflo.keytender.ca.CaException
import de.wagnerflo.keytender.ca.FakeCaBackend
import de.wagnerflo.keytender.data.CertHealth
import de.wagnerflo.keytender.data.KeyTenderRepository
import de.wagnerflo.keytender.data.LogEventType
import de.wagnerflo.keytender.data.PolicyEntry
import de.wagnerflo.keytender.data.Problem
import de.wagnerflo.keytender.notify.Notices
import de.wagnerflo.keytender.platform.FakeCredentialPlatform
import de.wagnerflo.keytender.platform.PlatformException
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.security.ProviderException
import java.time.Duration

/** The aliases for the common names "phone" and "laptop". */
private const val PHONE = "keytender-phone"
private const val LAPTOP = "keytender-laptop"

class KeyTenderCoreTest {
    @get:Rule
    val tmp = TemporaryFolder()

    private val f by lazy { CoreFixture(tmp.root) }
    private val core get() = f.core

    private val ha = AppTarget(
        "io.homeassistant.companion.android", "ha.example.org", 443)
    private val browser =
        AppTarget("app.vanadium.browser", "ha.example.org", 443)

    @After
    fun tearDown() = f.close()

    private suspend fun prepare(
        cn: String = "phone",
        token: String = f.token(cn),
        targets: List<AppTarget> = listOf(ha, browser),
        core: KeyTenderCore = f.core,
    ) =
        core.prepareNewProfile(
            "https://ca.home.arpa:9000", "a".repeat(64), cn, token,
            targets,
        )

    /** New profile [PHONE], 30-day certificate issued now. */
    private suspend fun setUpProfile(
        cn: String = "phone",
        targets: List<AppTarget> = listOf(ha, browser),
    ) {
        val prepared = prepare(cn, targets = targets)
        assertEquals(Outcome.Done, f.confirm(prepared))
    }

    private suspend fun status(alias: String = PHONE) =
        f.repository.currentState().statuses.getValue(alias)
    private suspend fun config() = f.repository.currentConfig()
    private fun FakeCredentialPlatform.asks(app: AppTarget) =
        appAsks(app.packageName, app.host, app.port)
    private fun inFuture(d: Duration) = f.clock.instant().plus(d)
    private suspend fun log() = f.repository.currentState().log
    private suspend fun logTypes() = log().map { it.type }

    // --- New profile -------------------------------------------------

    @Test
    fun `new profile with one dialog`() =
        runTest {
            setUpProfile()

            assertTrue(f.platform.hasKey(PHONE))
            val chain = f.platform.certificateChain(PHONE)!!
            assertArrayEquals(
                f.platform.publicKey(PHONE)!!.encoded,
                chain.first().publicKey.encoded,
            )
            // Apps get the alias without crashing KeyChain.
            assertEquals(PHONE, f.platform.asks(ha))
            assertEquals(PHONE, f.platform.asks(browser))

            val profile = config().profiles.single()
            assertNotNull(profile.publicKey)
            assertEquals(2, f.repository.currentConfig().policy.size)
            val s = status()
            assertEquals(
                chain.first().serialNumber.toString(16), s.serial)
            assertEquals(chain.first().notAfter.toInstant(), s.notAfter)
            assertNull(s.lastError)
            assertEquals(
                listOf(
                    LogEventType.ROLE_GRANTED, LogEventType.ENROLLED),
                logTypes(),
            )
        }

    @Test
    fun `new profile without apps uses an anchor`() =
        runTest {
            setUpProfile(targets = emptyList())
            assertTrue(f.platform.hasKey(PHONE))
            assertEquals(
                emptyList<PolicyEntry>(),
                f.platform.activePolicy(),
            )
        }

    @Test
    fun `cancelled dialog changes nothing`() =
        runTest {
            f.confirm(prepare(), confirmed = false)
            assertTrue(f.repository.currentConfig().profiles.isEmpty())
            assertFalse(f.platform.isManagementApp())
        }

    @Test
    fun `token problems are found before anything is sent`() =
        runTest {
            val wrongCn = prepare(token = f.token("laptop"))
            assertTrue(wrongCn is Prepared.Invalid)
            val expired = prepare(
                token = f.token(validFor = Duration.ofMinutes(-1)))
            assertTrue(expired is Prepared.Invalid)
            assertTrue(prepare(token = "garbage") is Prepared.Invalid)
            assertTrue(f.ca.calls.isEmpty())
        }

    @Test
    fun `wizard checks the token on its own`() =
        runTest {
            val good = f.token("phone")
            assertTrue(core.checkToken(good, " phone ").isEmpty())
            val other = f.token("laptop")
            assertEquals(1, core.checkToken(other, "phone").size)
            val expired = f.token(validFor = Duration.ofMinutes(-1))
            assertEquals(1, core.checkToken(expired, "phone").size)
            assertEquals(1, core.checkToken("garbage", "phone").size)
        }

    @Test
    fun `unreachable CA is reported before the dialog`() =
        runTest {
            f.ca.failNext = CaException.Unreachable("away")
            val prepared = prepare() as Prepared.Failed
            assertEquals(
                Failure.Kind.UNREACHABLE, prepared.failure.kind)
        }

    @Test
    fun `enrollment failing after OK can be retried with the same token`() =
        runTest {
            val token = f.token()
            val prepared = prepare(token = token)
            // hits enroll; fetchRoot was in prepare
            f.ca.failNext = CaException.Unreachable("away")
            val outcome = f.confirm(prepared) as Outcome.Failed
            assertEquals(Failure.Kind.UNREACHABLE, outcome.failure.kind)
            assertTrue(f.platform.hasKey(PHONE))
            assertNull(f.platform.certificateChain(PHONE))
            assertNotNull(status().lastError)

            val key = f.platform.publicKey(PHONE)
            assertEquals(Outcome.Done, core.enroll(PHONE, token))
            // same key
            assertEquals(key, f.platform.publicKey(PHONE))
            assertNull(status().lastError)
        }

    // --- New profile, other keys in KeyChain -------------------------

    @Test
    fun `key the user installed survives`() =
        runTest {
            // E.g. for a VPN, with the common name as its alias.
            f.platform.installForeignKey("phone")
            val foreign = f.platform.publicKey("phone")
            setUpProfile()
            setUpProfile("laptop", targets = emptyList())
            assertTrue(core.check().profiles.none { it.needsToken })
            for (alias in listOf(PHONE, LAPTOP)) {
                val delete = core.prepareDeleteProfile(alias)
                assertEquals(Outcome.Done, f.confirm(delete))
            }
            // The role is gone too, and with it all keys it covered.
            assertFalse(f.platform.isManagementApp())
            assertEquals(foreign, f.platform.publicKey("phone"))
        }

    @Test
    fun `own key left over without a profile is reused`() =
        runTest {
            setUpProfile()
            val key = f.platform.publicKey(PHONE)
            // As after a corrupt config.json: key and role remain.
            f.repository.setPolicy(emptyList())
            f.repository.removeProfile(PHONE)

            setUpProfile()
            assertEquals(PHONE, config().profiles.single().alias)
            assertEquals(key, f.platform.publicKey(PHONE))
        }

    // --- New profile, app died ---------------------------------------

    /** The user confirms, but the core does not hear of it. */
    private fun confirmAtAndroid(prepared: Prepared): RoleChange {
        val change = (prepared as Prepared.Ready).change
        assertTrue(
            f.platform.confirmRole(
                change.entries, change.managedAliases),
        )
        return change
    }

    @Test
    fun `confirmed draft becomes a profile after a restart`() =
        runTest {
            confirmAtAndroid(prepare())
            val core = f.restartedCore()
            val result = core.check()

            assertEquals(PHONE, config().profiles.single().alias)
            assertNull(config().draft)
            assertEquals(2, config().policy.size)
            // There is a key, so KeyChain does not crash.
            assertEquals(PHONE, f.platform.asks(ha))
            assertTrue(result.profiles.single().needsToken)
            assertEquals(1, Notices.noticesFor(result).size)

            assertEquals(Outcome.Done, core.enroll(PHONE, f.token()))
            assertFalse(status().needsToken)
        }

    @Test
    fun `check leaves the draft to the running dialog`() =
        runTest {
            val change = confirmAtAndroid(prepare())
            core.check()   // the worker is faster than the UI
            assertTrue(config().profiles.isEmpty())
            assertFalse(f.platform.hasKey(PHONE))

            assertEquals(Outcome.Done, core.confirm(change))
            assertNull(config().draft)
        }

    @Test
    fun `draft waits until the dialog is confirmed`() =
        runTest {
            val prepared = prepare()
            val core = f.restartedCore()
            core.check()   // the dialog is still open
            assertTrue(config().profiles.isEmpty())

            confirmAtAndroid(prepared)
            core.check()
            assertEquals(PHONE, config().profiles.single().alias)
        }

    @Test
    fun `cancelled dialog removes the draft`() =
        runTest {
            prepare()
            assertNotNull(config().draft)
            core.releaseDraft(confirmed = false)
            assertNull(config().draft)
        }

    @Test
    fun `draft is taken over if only the UI lost the change`() =
        runTest {
            confirmAtAndroid(prepare())
            core.releaseDraft(confirmed = true)
            core.check()
            assertEquals(PHONE, config().profiles.single().alias)
            assertTrue(status().needsToken)
        }

    /**
     * Leaves "laptop", and the alias of "phone" in Android's policy:
     * the anchor of a deleted profile stays until the next dialog.
     */
    private suspend fun deletePhoneButNotItsAnchor() {
        setUpProfile()
        setUpProfile("laptop", targets = emptyList())
        val delete = core.prepareDeleteProfile(PHONE)
        assertEquals(Outcome.Done, f.confirm(delete))
        assertTrue(PHONE in f.platform.policyAliases()!!)
    }

    private suspend fun aliases() = config().profiles.map { it.alias }

    @Test
    fun `leftover anchor does not confirm a draft`() =
        runTest {
            deletePhoneButNotItsAnchor()
            val prepared = prepare()
            val core = f.restartedCore()
            core.check()   // the dialog is still open
            assertEquals(listOf(LAPTOP), aliases())

            confirmAtAndroid(prepared)
            core.check()
            assertEquals(listOf(LAPTOP, PHONE), aliases())
            assertEquals(PHONE, f.platform.asks(ha))
        }

    @Test
    fun `leftover anchor does not confirm a draft without apps`() =
        runTest {
            // The requested policy is the one Android has already, so
            // nothing shows whether the user confirmed.
            deletePhoneButNotItsAnchor()
            prepare(targets = emptyList())
            f.restartedCore().check()
            assertEquals(listOf(LAPTOP), aliases())
        }

    @Test
    fun `result of the dialog confirms a draft without apps`() =
        runTest {
            deletePhoneButNotItsAnchor()
            confirmAtAndroid(prepare(targets = emptyList()))
            // Restarted, but the UI still gets the OK.
            val core = f.restartedCore()
            core.releaseDraft(confirmed = true)
            core.check()
            assertEquals(listOf(LAPTOP, PHONE), aliases())
        }

    @Test
    fun `new profile does not replace a confirmed draft`() =
        runTest {
            confirmAtAndroid(prepare())
            // The wizard is faster than the first check.
            val core = f.restartedCore()
            val next =
                prepare("laptop", targets = emptyList(), core = core)
            assertEquals(listOf(PHONE), aliases())
            assertTrue(status().needsToken)

            val change = confirmAtAndroid(next)
            assertEquals(Outcome.Done, core.confirm(change))
            assertEquals(listOf(PHONE, LAPTOP), aliases())
            // The apps of the first profile keep their access.
            assertEquals(2, config().policy.size)
            assertEquals(PHONE, f.platform.asks(ha))
        }

    @Test
    fun `same common name as a confirmed draft gets its own alias`() =
        runTest {
            confirmAtAndroid(prepare())
            val core = f.restartedCore()
            val next = prepare(targets = emptyList(), core = core)
            val change = confirmAtAndroid(next)
            assertEquals(Outcome.Done, core.confirm(change))
            assertEquals(listOf(PHONE, "$PHONE-2"), aliases())
            assertEquals(PHONE, f.platform.asks(ha))
        }

    @Test
    fun `alias taken while the wizard asks the CA is not used`() =
        runTest {
            val first = prepare()
            // Restarted, but the dialog is still open.
            val core = f.restartedCore()
            f.ca.duringFetchRoot = {
                confirmAtAndroid(first)
                core.check()
            }
            val next = prepare(targets = emptyList(), core = core)
            val change = confirmAtAndroid(next)
            assertEquals(Outcome.Done, core.confirm(change))
            assertEquals(listOf(PHONE, "$PHONE-2"), aliases())
            assertEquals(PHONE, f.platform.asks(ha))
        }

    @Test
    fun `confirming an alias that exists by now fails cleanly`() =
        runTest {
            // E.g. two windows, each with a wizard.
            val first = prepare()
            val second = prepare()
            val created = core.confirm(confirmAtAndroid(first))
            assertEquals(Outcome.Done, created)
            val before = status()

            val outcome = core.confirm(confirmAtAndroid(second))
            assertEquals(
                Outcome.Invalid(listOf(Problem.ProfileExists)), outcome)
            // The existing profile stays as it is.
            assertEquals(listOf(PHONE), aliases())
            assertEquals(before, status())
        }

    @Test
    fun `draft of an existing profile does not stop the check`() =
        runTest {
            setUpProfile()
            // Must not happen, but would stop every renewal for good.
            f.repository.setDraft(config().profiles.single())
            val result = f.restartedCore().check()
            assertFalse(result.profiles.single().needsToken)
            assertNull(config().draft)
        }

    @Test
    fun `enrolling cut off by a restart asks for a new token`() =
        runTest {
            val prepared = prepare()
            // Stands in for the app dying while it waits for the CA.
            f.ca.failNext = IllegalStateException("App died")
            assertTrue(runCatching { f.confirm(prepared) }.isFailure)

            val core = f.restartedCore()
            val result = core.check()
            assertTrue(result.profiles.single().needsToken)
            assertNotNull(status().lastError)
            assertEquals(1, Notices.noticesFor(result).size)

            assertEquals(Outcome.Done, core.enroll(PHONE, f.token()))
            assertFalse(status().needsToken)
            assertNull(status().lastError)
        }

    // --- Check and renewal -------------------------------------------

    @Test
    fun `check renews only from the threshold, keeping the key`() =
        runTest {
            setUpProfile()
            val key = f.platform.publicKey(PHONE)

            f.clock.advance(Duration.ofDays(9))
            val early = core.check().profiles.single()
            assertFalse(early.renewed)
            assertEquals(CertHealth.VALID, early.assessment.health)

            f.clock.advance(Duration.ofDays(1))   // 20 days left
            val due = core.check().profiles.single()
            assertTrue(due.renewed)
            assertEquals(CertHealth.VALID, due.assessment.health)
            assertEquals(key, f.platform.publicKey(PHONE))
            assertEquals(
                inFuture(Duration.ofDays(30)), status().notAfter)
            assertEquals("renew-mtls", f.ca.calls.last())
            assertEquals(LogEventType.RENEWED, logTypes().last())
        }

    @Test
    fun `expired certificate is renewed with a token`() =
        runTest {
            setUpProfile()
            f.clock.advance(Duration.ofDays(40))
            assertTrue(core.check().profiles.single().renewed)
            assertEquals("renew-token", f.ca.calls.last())
        }

    @Test
    fun `refused renewal after expiry needs a token and stops automatic attempts`() =
        runTest {
            setUpProfile()
            f.ca.allowRenewalAfterExpiry = false
            f.clock.advance(Duration.ofDays(40))
            val result = core.check().profiles.single()
            assertEquals(
                Failure.Kind.RENEWAL_REFUSED,
                result.failure!!.kind,
            )
            assertTrue(result.needsToken)
            assertEquals(CertHealth.EXPIRED, result.assessment.health)

            val calls = f.ca.calls.size
            f.clock.advance(Duration.ofDays(1))
            val later = core.check()
            assertFalse(later.profiles.single().renewed)
            assertEquals(calls, f.ca.calls.size)   // no attempt
            assertNull(later.nextAttempt)   // no automatic retry either
            assertEquals(
                Failure.Kind.RENEWAL_REFUSED,
                later.profiles.single().lastFailure!!.kind,
            )

            // "Renew now" still tries
            assertTrue(core.renew(PHONE) is Outcome.Failed)
            assertEquals(calls + 1, f.ca.calls.size)

            assertEquals(Outcome.Done, core.enroll(PHONE, f.token()))
            assertFalse(status().needsToken)
        }

    @Test
    fun `unreachable CA backs off and is logged once`() =
        runTest {
            setUpProfile()
            f.clock.advance(Duration.ofDays(10))
            val errorsBefore = log().count { it.isError }

            f.ca.failNext = CaException.Unreachable("away")
            val failed = core.check().profiles.single()
            assertEquals(
                Failure.Kind.UNREACHABLE, failed.failure!!.kind)
            assertEquals(1, status().failedAttempts)
            val in15 = inFuture(Duration.ofMinutes(15))
            assertEquals(in15, status().nextAttempt)

            val calls = f.ca.calls.size
            // before nextAttempt: no attempt
            val waiting = core.check()
            assertEquals(calls, f.ca.calls.size)
            assertNull(waiting.profiles.single().failure)
            // still known
            assertEquals(
                Failure.Kind.UNREACHABLE,
                waiting.profiles.single().lastFailure!!.kind,
            )
            assertEquals(in15, waiting.nextAttempt)

            f.clock.advance(Duration.ofMinutes(15))
            f.ca.failNext = CaException.Unreachable("away")
            core.check()
            assertEquals(2, status().failedAttempts)
            val in30 = inFuture(Duration.ofMinutes(30))
            assertEquals(in30, status().nextAttempt)
            // logged once
            assertEquals(errorsBefore + 1, log().count { it.isError })

            f.clock.advance(Duration.ofMinutes(30))
            val done = core.check()
            assertTrue(done.profiles.single().renewed)
            assertNull(done.profiles.single().lastFailure)
            assertNull(done.nextAttempt)
            assertEquals(0, status().failedAttempts)
            assertNull(status().lastError)
        }

    // A nextAttempt in the past makes the worker run again at once, so
    // a check must never leave one behind.

    @Test
    fun `failed manual renewal plans no retry if nothing is due`() =
        runTest {
            setUpProfile()
            f.clock.advance(Duration.ofDays(5))   // 25 days left
            f.ca.failNext = CaException.Unreachable("away")
            assertTrue(core.renew(PHONE) is Outcome.Failed)

            val calls = f.ca.calls.size
            f.clock.advance(Duration.ofMinutes(15))
            assertNull(core.check().nextAttempt)
            assertEquals(calls, f.ca.calls.size)   // no attempt
            assertNull(status().nextAttempt)
            assertEquals(0, status().failedAttempts)
        }

    @Test
    fun `retry is dropped if a new threshold makes it not due`() =
        runTest {
            setUpProfile()
            f.clock.advance(Duration.ofDays(10))   // 20 days left
            f.ca.failNext = CaException.Unreachable("away")
            assertNotNull(core.check().nextAttempt)

            assertEquals(
                emptyList<Problem>(),
                core.updateThresholds(PHONE, 10, 5),
            )
            f.clock.advance(Duration.ofMinutes(15))
            assertNull(core.check().nextAttempt)
            assertNull(status().nextAttempt)
            assertEquals(0, status().failedAttempts)
        }

    @Test
    fun `read error during backoff moves the retry on`() =
        runTest {
            setUpProfile()
            f.clock.advance(Duration.ofDays(10))
            f.ca.failNext = CaException.Unreachable("away")
            core.check()

            f.clock.advance(Duration.ofMinutes(15))
            f.platform.failNextCall["certificateChain"] =
                PlatformException.Failed("getCertificateChain")
            val next = core.check().nextAttempt!!
            assertTrue(next.isAfter(f.clock.instant()))

            // Reading works again: the retry renews.
            f.clock.instant = next
            assertTrue(core.check().profiles.single().renewed)
        }

    @Test
    fun `transient read error is gone after the next good check`() =
        runTest {
            setUpProfile()
            f.platform.failNextCall["certificateChain"] =
                PlatformException.Failed("getCertificateChain")
            val failed = core.check().profiles.single()
            assertEquals(Failure.Kind.PLATFORM, failed.failure!!.kind)
            assertEquals(CertHealth.ERROR, failed.assessment.health)

            val good = core.check()
            val profile = good.profiles.single()
            assertEquals(CertHealth.VALID, profile.assessment.health)
            assertNull(profile.lastFailure)
            assertNull(status().lastError)
            assertTrue(Notices.noticesFor(good).isEmpty())
        }

    @Test
    fun `rejected token is forgotten while the certificate is valid`() =
        runTest {
            val token = f.token()
            assertEquals(
                Outcome.Done, f.confirm(prepare(token = token)))

            // "Enroll again" with a used token; the UI shows the error.
            val again = core.enroll(PHONE, token) as Outcome.Failed
            assertEquals(Failure.Kind.REJECTED, again.failure.kind)
            assertNotNull(status().lastError)

            // The old certificate still works: nothing to report.
            val good = core.check()
            val profile = good.profiles.single()
            assertEquals(CertHealth.VALID, profile.assessment.health)
            assertNull(profile.lastFailure)
            assertNull(status().lastError)
            assertTrue(Notices.noticesFor(good).isEmpty())
        }

    @Test
    fun `failed enrollment is still known after a good check`() =
        runTest {
            val prepared = prepare()
            f.ca.failNext = CaException.Unreachable("away")
            assertTrue(f.confirm(prepared) is Outcome.Failed)

            // Reading works, but there is still no certificate.
            val result = core.check().profiles.single()
            assertEquals(
                Failure.Kind.UNREACHABLE, result.lastFailure!!.kind)
            // The same token may still work.
            assertFalse(result.needsToken)
            assertNotNull(status().lastError)
        }

    @Test
    fun `unreachable CA does not notify at once for short certificates`() =
        runTest {
            f.ca.lifetime = Duration.ofHours(24)
            setUpProfile()
            f.clock.advance(Duration.ofHours(8))   // renewal starts
            f.ca.failNext = CaException.Unreachable("away")
            val result = core.check()
            assertNotNull(result.profiles.single().failure)
            assertTrue(Notices.noticesFor(result).isEmpty())
        }

    @Test
    fun `read error does not hide why enrolling failed`() =
        runTest {
            val prepared = prepare()
            f.ca.failNext = CaException.Rejected(401, "Token used")
            assertTrue(f.confirm(prepared) is Outcome.Failed)

            f.platform.failNextCall["certificateChain"] =
                PlatformException.Failed("getCertificateChain")
            val failed = core.check().profiles.single()
            assertEquals(Failure.Kind.PLATFORM, failed.failure!!.kind)
            assertTrue("getCertificateChain" in log().last().detail)

            val good = core.check().profiles.single()
            assertEquals(
                Failure.Kind.REJECTED, good.lastFailure!!.kind)
        }

    // --- Signing fails -----------------------------------------------

    @Test
    fun `unusable key fails only its own profile`() =
        runTest {
            setUpProfile()
            setUpProfile("laptop", targets = emptyList())
            // Expired: the renew token is signed with the key.
            f.clock.advance(Duration.ofDays(40))
            f.platform.breakKey(PHONE)

            val result = core.check()
            val phone = result.profiles.single { it.alias == PHONE }
            assertEquals(Failure.Kind.PLATFORM, phone.failure!!.kind)
            val laptop = result.profiles.single { it.alias == LAPTOP }
            assertTrue(laptop.renewed)

            // Recorded and retried like any failed renewal.
            assertNotNull(status().lastError)
            assertEquals(1, status().failedAttempts)
            assertEquals(
                inFuture(Duration.ofMinutes(15)), result.nextAttempt)
        }

    @Test
    fun `key store error while renewing is a failure`() =
        runTest {
            setUpProfile()
            f.ca.failNext = ProviderException("Keystore failed")
            val outcome = core.renew(PHONE) as Outcome.Failed
            assertEquals(Failure.Kind.PLATFORM, outcome.failure.kind)
            assertNotNull(status().lastError)
        }

    @Test
    fun `unusable key makes enrolling again fail`() =
        runTest {
            setUpProfile()
            f.platform.breakKey(PHONE)
            val calls = f.ca.calls.size

            val outcome = core.enroll(PHONE, f.token())
            assertEquals(
                Failure.Kind.PLATFORM,
                (outcome as Outcome.Failed).failure.kind,
            )
            assertNotNull(status().lastError)
            // The CSR is signed first: the token is still unused.
            assertEquals(calls, f.ca.calls.size)
        }

    // --- Role and policy ---------------------------------------------

    @Test
    fun `lost role is logged once and recovered with a new token`() =
        runTest {
            setUpProfile()
            f.platform.revokeRole()   // Android deletes the keys

            assertTrue(core.check().roleLost)
            assertTrue(core.check().roleLost)
            val lost = logTypes().count { it == LogEventType.ROLE_LOST }
            assertEquals(1, lost)

            // Request the role again with the stored policy.
            val again = core.preparePolicy(config().policy)
            assertEquals(Outcome.Done, f.confirm(again))
            // regenerated at once
            assertTrue(f.platform.hasKey(PHONE))
            assertTrue(status().needsToken)
            assertNull(status().serial)
            assertEquals(
                LogEventType.ROLE_GRANTED,
                logTypes().last { it != LogEventType.ERROR },
            )

            assertEquals(Outcome.Done, core.enroll(PHONE, f.token()))
            assertFalse(status().needsToken)
            assertNotNull(f.platform.certificateChain(PHONE))
        }

    @Test
    fun `role granted during a restart is logged once`() =
        runTest {
            setUpProfile()
            f.platform.revokeRole()
            core.check()
            // The app dies during the dialog that brings the role back.
            confirmAtAndroid(prepare("laptop", targets = emptyList()))
            val core = f.restartedCore()
            core.check()
            core.check()
            f.platform.revokeRole()
            core.check()

            val granted = LogEventType.ROLE_GRANTED
            val lost = LogEventType.ROLE_LOST
            assertEquals(
                listOf(granted, lost, granted, lost),
                logTypes().filter { it == granted || it == lost },
            )
        }

    @Test
    fun `role granted for the first profile in a restart is logged`() =
        runTest {
            confirmAtAndroid(prepare())
            val core = f.restartedCore()
            core.check()
            core.check()
            val granted =
                logTypes().count { it == LogEventType.ROLE_GRANTED }
            assertEquals(1, granted)
        }

    @Test
    fun `granted role is not logged again once its entry is gone`() =
        runTest {
            setUpProfile()
            // The log keeps only the latest entries.
            repeat(KeyTenderRepository.MAX_LOG_EVENTS) {
                f.repository.log(LogEventType.RENEWED, PHONE)
            }
            core.check()
            assertFalse(LogEventType.ROLE_GRANTED in logTypes())
        }

    @Test
    fun `key that cannot be generated does not stop the others`() =
        runTest {
            setUpProfile()
            setUpProfile("laptop", targets = emptyList())
            // The role was lost and given back: no keys.
            f.platform.revokeRole()
            f.platform.confirmRole(
                config().policy, setOf(PHONE, LAPTOP))

            f.platform.failNextCall["generateKey $PHONE"] =
                PlatformException.Failed("generateKeyPair")
            val result = core.check()
            assertTrue(f.platform.hasKey(LAPTOP))
            assertTrue(status(LAPTOP).needsToken)
            // The reason is known, not just "no certificate".
            val phone = result.profiles.single { it.alias == PHONE }
            assertEquals(
                Failure.Kind.PLATFORM, phone.lastFailure?.kind)

            core.check()
            assertTrue(f.platform.hasKey(PHONE))
            assertTrue(status().needsToken)
        }

    @Test
    fun `missing key of another profile does not stop a new one`() =
        runTest {
            setUpProfile()
            f.platform.removeKey(PHONE)
            f.platform.failNextCall["generateKey $PHONE"] =
                PlatformException.Failed("generateKeyPair")

            setUpProfile("laptop", targets = emptyList())
            assertNotNull(f.platform.certificateChain(LAPTOP))
            assertNull(status(LAPTOP).lastError)
            assertNotNull(status(PHONE).lastError)
        }

    @Test
    fun `policy differing at Android is adopted`() =
        runTest {
            setUpProfile()
            // e.g. the app died between the dialog and saving
            val onlyHa = listOf(
                PolicyEntry(ha.packageName, ha.host, ha.port, PHONE))
            f.platform.confirmRole(onlyHa, setOf(PHONE))
            core.check()
            assertEquals(onlyHa, f.repository.currentConfig().policy)
            assertTrue(LogEventType.POLICY_CHANGED in logTypes())
        }

    @Test
    fun `stored policy survives the check after the dialog`() =
        runTest {
            setUpProfile()
            val stored = f.repository.currentConfig().policy
            assertEquals(2, stored.size)
            core.check()
            assertEquals(stored, f.repository.currentConfig().policy)
            assertFalse(LogEventType.POLICY_CHANGED in logTypes())
        }

    @Test
    fun `policy not naming every profile is not adopted`() =
        runTest {
            setUpProfile()
            val stored = f.repository.currentConfig().policy
            // not something our own dialog sends
            f.platform.replacePolicy(emptyList())
            core.check()
            assertEquals(stored, f.repository.currentConfig().policy)
            assertFalse(LogEventType.POLICY_CHANGED in logTypes())
        }

    /**
     * The user confirms the dialog for a second profile "laptop", but
     * the app dies before saving it: Android's policy then names an
     * alias without a profile.
     */
    private suspend fun confirmWithoutSaving() {
        val nas = AppTarget(
            "app.vanadium.browser", "nas.example.org", 443)
        val prepared = prepare("laptop", targets = listOf(nas))
        val change = (prepared as Prepared.Ready).change
        assertTrue(
            f.platform.confirmRole(
                change.entries, change.managedAliases),
        )
    }

    @Test
    fun `alias without a profile does not rewrite the policy`() =
        runTest {
            setUpProfile()
            confirmWithoutSaving()
            val before = config()

            // Later, so a rewrite would show in the servers' lastUsed.
            f.clock.advance(Duration.ofDays(1))
            core.check()
            assertEquals(before, config())
            assertFalse(LogEventType.POLICY_CHANGED in logTypes())
        }

    @Test
    fun `differing policy with an unknown alias is adopted once`() =
        runTest {
            setUpProfile()
            val known = PolicyEntry(
                ha.packageName, ha.host, ha.port, PHONE)
            val unknown = PolicyEntry(
                browser.packageName, "nas.example.org", 443, LAPTOP)
            f.platform.replacePolicy(listOf(known, unknown))

            core.check()
            core.check()
            assertEquals(listOf(known), config().policy)
            val adopted =
                logTypes().count { it == LogEventType.POLICY_CHANGED }
            assertEquals(1, adopted)
        }

    // --- CA backends -------------------------------------------------

    // The backend keeps the root in memory; a run should fetch it once
    // (see design.md, "CA backends").

    @Test
    fun `one check uses one backend for profiles of the same CA`() =
        runTest {
            setUpProfile()
            setUpProfile("laptop", targets = emptyList())
            f.clock.advance(Duration.ofDays(10))
            f.backendsFor.clear()

            assertTrue(core.check().profiles.all { it.renewed })
            assertEquals(1, f.backendsFor.size)
        }

    @Test
    fun `another root fingerprint gets its own backend`() =
        runTest {
            setUpProfile()
            // Same URL: the cached root must not be reused.
            val other = "b".repeat(64)
            val prepared = core.prepareNewProfile(
                "https://ca.home.arpa:9000", other, "laptop",
                f.token("laptop"), emptyList(),
            )
            assertEquals(Outcome.Done, f.confirm(prepared))
            f.clock.advance(Duration.ofDays(10))
            f.backendsFor.clear()

            assertTrue(core.check().profiles.all { it.renewed })
            assertEquals(
                listOf("a".repeat(64), other),
                f.backendsFor.map { it.rootFingerprint },
            )
        }

    // --- Delete ------------------------------------------------------

    @Test
    fun `deleting one of two profiles keeps the other and the role`() =
        runTest {
            setUpProfile()
            val nas = AppTarget(
                "app.vanadium.browser", "nas.example.org", 443)
            setUpProfile("laptop", targets = listOf(nas))

            val delete = core.prepareDeleteProfile(PHONE)
            assertEquals(Outcome.Done, f.confirm(delete))
            assertTrue(f.platform.hasKey(LAPTOP))
            assertTrue(f.platform.isManagementApp())
            val aliases = config().profiles.map { it.alias }
            assertEquals(listOf(LAPTOP), aliases)
            assertTrue(config().policy.none { it.alias == PHONE })
            assertNull(f.platform.asks(ha))
            assertEquals(
                LogEventType.PROFILE_DELETED, logTypes().last())
        }

    @Test
    fun `policy cannot name a profile that is being deleted`() =
        runTest {
            setUpProfile()
            setUpProfile("laptop", targets = emptyList())
            // Access still shows the entries of "phone" ...
            val shown = config().policy
            val delete =
                confirmAtAndroid(core.prepareDeleteProfile(PHONE))
            // ... while deleting it has only just begun.
            launch { core.confirm(delete) }
            yield()

            // Must be found before the dialog: afterwards Android would
            // hand out an alias without a key.
            assertTrue(core.preparePolicy(shown) is Prepared.Invalid)
        }

    @Test
    fun `profile that is being deleted cannot be deleted again`() =
        runTest {
            setUpProfile()
            val delete =
                confirmAtAndroid(core.prepareDeleteProfile(PHONE))
            launch { core.confirm(delete) }
            yield()

            val again = core.prepareDeleteProfile(PHONE)
            assertTrue(again is Prepared.Invalid)
        }

    @Test
    fun `profile that is being deleted cannot be changed`() =
        runTest {
            setUpProfile()
            val token = f.token()
            val delete =
                confirmAtAndroid(core.prepareDeleteProfile(PHONE))
            val calls = f.ca.calls.size
            launch { core.confirm(delete) }
            yield()

            val gone = listOf(Problem.ProfileGone)
            assertEquals(Outcome.Invalid(gone), core.renew(PHONE))
            assertEquals(
                Outcome.Invalid(gone), core.enroll(PHONE, token))
            assertEquals(gone, core.updateThresholds(PHONE, 10, 5))
            // Nothing was sent, and no status is left behind.
            assertEquals(calls, f.ca.calls.size)
            assertTrue(f.repository.currentState().statuses.isEmpty())
        }

    @Test
    fun `confirmed delete lost in a restart can be repeated`() =
        runTest {
            setUpProfile()
            setUpProfile("laptop", targets = emptyList())
            confirmAtAndroid(core.prepareDeleteProfile(PHONE))

            val core = f.restartedCore()
            core.check()
            // The apps lost access; profile and key are still there.
            assertTrue(config().policy.isEmpty())
            assertEquals(listOf(PHONE, LAPTOP), aliases())
            assertNotNull(f.platform.certificateChain(PHONE))

            val again = core.prepareDeleteProfile(PHONE)
            assertEquals(Outcome.Done, f.confirm(again))
            assertEquals(listOf(LAPTOP), aliases())
        }

    @Test
    fun `deleting the last profile gives up the role`() =
        runTest {
            setUpProfile()
            val delete = core.prepareDeleteProfile(PHONE)
            assertEquals(Outcome.Done, f.confirm(delete))
            assertFalse(f.platform.isManagementApp())
            assertTrue(config().profiles.isEmpty())
            assertEquals(
                listOf(
                    LogEventType.PROFILE_DELETED,
                    LogEventType.ROLE_GIVEN_UP,
                ),
                logTypes().takeLast(2),
            )
            assertEquals(
                CheckResult(roleLost = false, profiles = emptyList()),
                core.check(),
            )
        }

    // --- Thresholds --------------------------------------------------

    @Test
    fun `thresholds are validated and saved`() =
        runTest {
            setUpProfile()
            assertEquals(
                emptyList<Problem>(),
                core.updateThresholds(PHONE, 15, 5),
            )
            val p = config().profiles.single()
            assertEquals(15 to 5, p.renewBeforeDays to p.warnBeforeDays)

            // warn must come after renew
            assertTrue(
                core.updateThresholds(PHONE, 5, 10).isNotEmpty())
            assertEquals(15, config().profiles.single().renewBeforeDays)
        }

    // --- Secrets -----------------------------------------------------

    @Test
    fun `tokens never reach the log`() =
        runTest {
            val token = f.token()
            f.confirm(prepare(token = token))
            f.ca.allowRenewalAfterExpiry = false
            f.clock.advance(Duration.ofDays(40))
            core.check()
            val second = f.token()
            core.enroll(PHONE, second)
            val text = log().joinToString("\n") { it.detail }
            assertFalse(token in text)
            assertFalse(second in text)
            assertFalse(token.split('.')[1] in text)
        }

    @Test
    fun `CA error texts are shown once but never stored`() =
        runTest {
            val token = f.token()
            f.confirm(prepare(token = token))

            // A used token: the CA's text only in the outcome.
            val used = core.enroll(PHONE, token) as Outcome.Failed
            assertEquals(
                FakeCaBackend.USED_TOKEN, used.failure.serverMessage)
            val afterEnroll = status().lastError?.message.orEmpty()

            // Renewal after expiry refused.
            f.ca.allowRenewalAfterExpiry = false
            f.clock.advance(Duration.ofDays(40))
            val result = core.check()

            val stored = buildList {
                addAll(log().map { it.detail })
                add(afterEnroll)
                add(status().lastError?.message.orEmpty())
                Notices.noticesFor(result).forEach {
                    add(it.failure?.message.orEmpty())
                    add(it.failure?.serverMessage.orEmpty())
                }
            }.joinToString("\n")
            // KeyTender's own texts are there …
            assertTrue("the token is invalid" in stored)
            assertTrue("renewal after expiry is not allowed" in stored)
            // … the CA's are not.
            assertFalse(FakeCaBackend.USED_TOKEN in stored)
            assertFalse(FakeCaBackend.NO_RENEWAL in stored)
        }
}
