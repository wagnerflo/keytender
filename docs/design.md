# Design: KeyTender – client certificate manager for Android

@wagnerflo · updated Dec 23, 2026

## Goal and scope

KeyTender obtains client certificates from a private CA, renews them
automatically and hands them to selected apps such as the browser –
without MDM and without certificate prompts. Access to the CA sits
behind a backend interface so that other implementations after the
initial one (step-ca) can follow.

Assumptions:

- **CA:** a private step-ca.
- **Verification:** a server, e.g. a reverse proxy, requires client
  certificates (mTLS), grants access by CN and checks the CRL.
- **Target device:** an Android device without MDM or work profile. The
  required Android role exists since Android 12.
- **Development:** Android Studio, Kotlin, Jetpack Compose. App ID
  `de.wagnerflo.keytender`, `minSdk 31`, `targetSdk 37`.

Out of scope: MDM features, installing CA certificates (the role does
not allow it), SCEP, ACME and CMP, Wear OS, distribution through the
Play Store. Support for EST servers is planned (see `todo.md`).

## How it works

The app generates the key itself in the Android key store, has it
certified once by step-ca using a token, and from then on only renews
the certificate – authenticating with the current one.

```
 Android device
 ┌──────────────────────┐   POST /1.0/sign (CSR + token)
 │ KeyTender            │ ───────────────────────────────▶ ┌─────────┐
 │  key in key store    │   POST /1.0/renew (mTLS)         │ step-ca │
 │                      │ ◀─────────────────────────────── └─────────┘
 │  policy: app +       │      certificate chain
 │  host:port → alias   │
 │          │           │                       webserver/reverse proxy
 │          ▼           │   TLS with client    ┌───────────────────────┐
 │ apps in the policy   │ ───────────────────▶ │   checks the client   │
 └──────────────────────┘   certificate        │   certificate         │
                                               └───────────────────────┘
```

### Role and policy

- The app requests the “credential management app” role once:
  `KeyChain.createManageCredentialsIntent(policy)`. Android shows a
  confirmation dialog.
- The policy (`AppUriAuthenticationPolicy`) maps each app and
  `host:port` to an alias. Android then picks the matching certificate
  without a prompt.
- **Policy URIs are authority-only: `//host:port`**, built with
  `Uri.Builder().authority("host:port")`. Apps pass host and port to
  `KeyChain.choosePrivateKeyAlias` and it builds the URI the same way.
  The builder encodes the colon, so
  `getCredentialManagementAppPolicy` returns `//host%3A443`; reading
  the policy back must decode it.
- Changing the policy means requesting the role again; the user confirms
  again. Keys and certificates of all aliases the new policy still names
  stay.
- **Android deletes the key of every alias that drops out of the
  policy**, whoever installed it, even if the user did (AOSP:
  `KeyChainService.removeOrphanedKeyPairs`). So the policy must never
  name an alias that is not KeyTender's.
- Every alias in the policy must have a key. If an app asks for an alias
  that has none, the KeyChain system process crashes
  (`IllegalArgumentException: Alias not associated with a key` in
  `KeyChainService.setGrant`).
- **`DevicePolicyManager` only touches keys whose alias is in the active
  policy:** `generateKeyPair`, `hasKeyPair`, `setKeyPairCertificate` and
  `removeKeyPair` throw `SecurityException: The alias provided must be
  contained in the aliases specified in the credential management app's
  authentication policy`.
  So the key can only be generated after the role dialog, and there is a
  short window in which an app could ask for an alias without a key. The
  app closes it by generating the key right after the dialog returned
  OK, and on every start it generates missing keys for aliases in the
  policy.
- **A key without a certificate is harmless:** between key generation
  and enrollment KeyChain hands the alias to an asking app as usual and
  does not crash; the app just has no certificate to send.
- **Android cancels the role dialog for an empty policy**
  (`RESULT_CANCELED`, logcat:
  `ManageCredentials: Invalid authentication policy`).
- **Anchors:** an alias that no app entry names – a profile without
  apps, or a profile being removed – stays in the policy through an
  anchor entry: KeyTender's own package,
  `//<alias>.keytender.internal:443`. No app ever asks for it, so it
  cannot trigger the crash. The system dialog and the settings show apps
  and URLs but not aliases, so the alias goes into the host name.
  Anchors are added when the policy is sent and hidden when it is read
  back; user entries may not use the `keytender.internal` domain.
- **Aliases** are derived from the profile's CN when the profile is
  created (`keytender-` and the CN in lowercase, other characters become
  `-` and `-2`, `-3`, … is added on collision, at most 63 characters)
  and never change. They are host name labels, so they fit into the
  anchor's host name. The user does not type them; the profile detail
  shows them read-only.

  KeyChain has one namespace for all keys, also those the user installs,
  and an app cannot ask whether an alias is taken before it is in the
  policy. The prefix keeps the two apart: without it a profile “phone”
  would delete the user's own certificate “phone”. UI and notifications
  leave the prefix out; only Android shows it, in the host names of
  anchors.
- There is only one such app per device. If another app requests the
  role, ours loses it, so every run checks
  `KeyChain.isCredentialManagementApp()`.
- If the app gives up the role
  (`KeyChain.removeCredentialManagementApp()`), Android deletes the keys
  and certificates of all aliases in its policy. The same happens when
  the user removes the role in the settings and when another app takes
  the role over. The core handles all three the same way: keys
  regenerated, profiles need new tokens.

### Platform APIs

- `KeyChain.createManageCredentialsIntent`: request the role with a
  policy.
- `KeyChain.isCredentialManagementApp`,
  `getCredentialManagementAppPolicy`: check the role and the active
  policy.
- `DevicePolicyManager.generateKeyPair`: generate the key in the key
  store.
- `DevicePolicyManager.setKeyPairCertificate`: set or replace the
  certificate.
- `DevicePolicyManager.hasKeyPair`, `removeKeyPair`: check, remove an
  alias.
- `KeyChain.getPrivateKey`, `getCertificateChain`: sign the CSR, mTLS to
  the CA.
- `KeyInfo.getSecurityLevel`: show where the key lives (TEE, StrongBox,
  secure hardware of unknown kind, software on an emulator, or
  unknown).

### Platform layer

Everything that touches KeyChain and `DevicePolicyManager` sits behind
one interface (`platform/CredentialPlatform.kt`); the core never calls
Android directly and is tested against an in-memory fake with software
keys (`test/java/platform/FakeCredentialPlatform.kt`).

- The interface uses the app's own types (`PolicyEntry`, `KeyStorage`,
  `X509Certificate`, `PrivateKey`), not `Uri` or
  `AppUriAuthenticationPolicy`: those are stubs in JVM unit tests. The
  policy URI strings (`//host:port`) are built and parsed in plain
  Kotlin (`platform/Policies.kt`); only wrapping them in `Uri` is
  Android code.
- Calls are `suspend` and switch to the IO dispatcher themselves.
  Android's mix of exceptions and `null`/`false` results becomes
  `PlatformException`: `RoleMissing` (request the role again),
  `KeyMissing` (enroll again), `AliasInUse`, `AliasNotInPolicy`
  (request the role again), `Failed` (retry later). A
  `SecurityException` becomes `RoleMissing` if the role is not held,
  `AliasNotInPolicy` if the alias is not in the policy, `Failed`
  otherwise.
- The role intent needs an Activity and lives outside the interface
  (`platform/RoleRequest.kt`). It adds the anchors and refuses an
  empty policy; the caller generates missing keys right after
  `RESULT_OK`.
- Keys are always generated in the TEE, with all four digests. The
  status records where the key actually is, as `KeyInfo` reports it:
  `tee`, `strongbox`, `secure-hardware` (secure hardware, but `KeyInfo`
  does not say which kind), `software` (emulator) or `unknown`
  (`KeyInfo` says nothing about where the key is).

### Certificate lifecycle

1. **Generate key:**
   `DevicePolicyManager.generateKeyPair(null, "EC", spec, 0)` with EC
   P-384 under the alias from the policy. P-384 rather than P-256,
   because browsers are moving away from P-256 (Chrome distrusts P-256
   CA keys from March 2027); CSR and renew token are signed with SHA-384
   to match. The key is not exportable and lives in the TEE. Allowed
   digests: NONE, SHA-256, SHA-384 and SHA-512, TLS stacks of apps sign
   with NONE or with a full digest (see “App compatibility”). The app
   stores the public key with the profile: KeyChain returns none until a
   certificate is set, and the CSR needs it.
2. **Build CSR:** PKCS#10 with the CN from the profile and the SANs from
   the token's `sans` claim (step-ca rejects a CSR whose SANs differ
   from the token's). BouncyCastle only assembles the structure;
   `java.security.Signature` signs it with the key from
   `KeyChain.getPrivateKey()`.
3. **Enrollment:** `POST /1.0/sign` to step-ca with `{"csr", "ott"}`.
   An admin machine creates the one-time token with `step ca token <cn>
   --provisioner <name>`; the app reads it from the clipboard. Before
   sending, the app checks that the token's subject matches the CN and
   that the token has not expired; the signature is checked by step-ca.
4. **Set certificate:**
   `DevicePolicyManager.setKeyPairCertificate(null, alias, chain,
   false)`. Apps in the policy can use it; it is not user-selectable.
5. **Renew:** `POST /1.0/renew` over mTLS with the current certificate.
   step-ca issues a new one for the same key; the app sets it with
   `setKeyPairCertificate` again.
   - **After expiry** mTLS no longer works: step-ca rejects the expired
     client certificate in the TLS handshake. The app then sends
     `POST /1.0/renew` without a client certificate and with
     `Authorization: Bearer <renew token>`, like `step ca renew` does
     for an expired certificate. The renew token is a JWT signed (ES384)
     with the certificate's key from the KeyChain, with the expired
     chain in the `x5cInsecure` header and the audience
     `https://<ca>/renew`. step-ca checks signature and chain without
     the validity period and renews only if the provisioner has
     `allowRenewalAfterExpiry` set. `java.security.Signature` returns a
     DER signature; JWS needs raw `R‖S` (96 bytes), so it is converted.
   - If step-ca refuses (provisioner does not allow it, certificate
     revoked), the profile needs a new token.
6. **Remove:** `DevicePolicyManager.removeKeyPair(null, alias)`.

Why is only the certificate being replaced: some apps hold on to key and
chain until they restart, and hang with a new key (see “App
compatibility”). With the same key they keep working and send the new
certificate after their next restart at the latest.

The token is the only way to the first certificate.

### App compatibility

How apps handle the certificate; other apps are likely to behave like
one of these.

- **Home Assistant Companion** holds on to key and chain until it
  restarts. With a new key it hangs; with the same key it keeps sending
  the old, still valid certificate until its next restart. Its TLS stack
  asks the key store for SHA-384 or SHA-512 signatures.
- **Chromium-based browsers** (e.g. Vanadium) send a renewed
  certificate from the next request on. They remember “no certificate
  available for host” on a per host basis until they restart. BoringSSL
  hashes itself and has the key sign with NONE.
- **All apps** keep the alias they got for a host until they restart.
  After the first setup and after a policy change they must be
  force-stopped once.

### Connection to the CA

- For step-ca, the app trusts only the private root. Like
  `step ca bootstrap`, it fetches the root with `GET /root/<sha256>` and
  checks the fingerprint from the profile. This one request is made
  without checking the server certificate (it sends nothing secret);
  afterwards the app checks the root's fingerprint and that the server's
  TLS chain leads to that root. All later requests trust only that root,
  not the system trust store.
- For renewal it authenticates with the key from the KeyChain: a custom
  `X509KeyManager` returns alias and chain (after expiry: a renew token
  signed with that key instead, see above). Each request gets a fresh
  `SSLContext`, so no TLS session made with the previous certificate is
  resumed.
- The app gets access to its own keys without a policy entry for itself:
  `generateKeyPair` grants the calling app access, and the grant
  survives an app restart. The policy therefore only lists the consuming
  apps; the CA's `host:port` does not appear in it.
- HTTP uses the platform's `HttpsURLConnection`; it accepts the custom
  trust and key managers, so no HTTP library is needed.
- If the CA is reachable only from the local network, renewal only
  works there; the margin before expiry must cover time away.
- Certificate Transparency, on by default from target 37, does not
  reject the connection: the CA is private and has no SCTs, but the app
  checks the chain with its own trust manager. No network security
  config is needed.

### CA backends

A backend is the part of the app that talks to a CA. The core decides
*when* a profile needs a certificate; the backend knows *how* to get
one from its kind of CA. Key, KeyChain, policy, UI and scheduling do
not depend on the CA. Each profile stores its backend type, and
`caBackendFor` creates the matching backend. There is one
implementation so far, for step-ca (`ca/StepCaBackend.kt`), so the
wizard offers no choice.

#### The interface

```kotlin
// ca/CaBackend.kt
interface CaBackend {
    suspend fun fetchRoot(): X509Certificate
    suspend fun enroll(
        csr: ByteArray,
        credential: Credential,
    ): List<X509Certificate>
    suspend fun renew(identity: ClientIdentity): List<X509Certificate>
}

class ClientIdentity(
    val alias: String,
    val key: PrivateKey,
    val chain: List<X509Certificate>,
)

sealed interface Credential {
    class Token(val jwt: String) : Credential
}
```

A backend is created with the profile's CA URL and root fingerprint, so
the calls only take what changes between them.

- **`fetchRoot()`** returns the CA's root certificate after checking it
  against the pinned fingerprint. step-ca: `GET /root/<sha256>` (see
  “Connection to the CA”). The wizard's **Check** calls it directly;
  `enroll` and `renew` call it first, because every connection to the
  CA trusts only that root. The backend fetches the root once and keeps
  it in memory. It is not stored: with the fingerprint it can always be
  fetched again. A worker run creates a new backend, so the root is
  fetched once per run.
- **`enroll(csr, credential)`** gets the first certificate for a new
  key. `csr` is the DER-encoded request, signed with the new key;
  `credential` is what authorizes it, for step-ca the one-time token.
  step-ca: `POST /1.0/sign`.
- **`renew(identity)`** gets a new certificate for the same key.
  `identity` is the current state: alias, the key and the current
  chain. The backend decides how: while the certificate is valid,
  step-ca renews over mTLS with it; once it has expired, with a renew
  token (see below). The core does not need to know the difference.
  step-ca: `POST /1.0/renew` in both cases.

What all three have in common:

- **They return the chain, leaf first.** Installing it
  (`setKeyPairCertificate`), the status and the log are the core's job.
- **Every answer is checked against the key.** Before returning a
  chain, the backend checks that the leaf certificate contains the
  public key it asked for: on enrollment the one in the CSR, on renewal
  the one in the current certificate. A certificate for any other key
  is useless, because KeyChain cannot pair it with our key, so it
  counts as a broken answer (`ServerError`).
- **The backend never holds key material.** `ClientIdentity.key` is a
  KeyChain handle: the backend can sign with it (in the TLS handshake,
  for the renew token), but the key itself cannot be read or exported.

#### Errors

The backend turns every failure into one of five `CaException`s. Each
one tells the core how to react.

Each also carries two texts. `message` is KeyTender's own: the
request, the HTTP status and a fixed sentence for the case, e.g.
“POST /1.0/sign: HTTP 401: the token is invalid, used or expired, or
the names do not match”. It is stored as the profile's last error,
logged and shown in notifications. `serverMessage` is the CA's error
text. It helps to see what went wrong, but KeyTender does not control
it, and a future CA version might put something secret into it. So
it is only shown once, in the screen that started the request (as
“The CA said: …”), and never stored, logged or notified
(`failureText` in `ui/common` adds it; everything else uses
`Failure.message`). The fake backend behaves the same way.

These messages stay English, also in the log, so a shared log can be
read by whoever looks into the problem. Failures KeyTender words
itself – the token lost by an interruption (`INTERRUPTED`), a lost key
(`KEY_MISSING`), no certificate to renew (`NO_CERTIFICATE`) – are
stored and logged in English as well, but shown translated:
`failureText` picks the string resource by the failure's kind.

- **`Unreachable`:** no connection, a timeout, DNS, or any TLS failure
  other than the check against the pinned root. Typically the device is
  outside the CA's network. The core retries later (backoff), logs only
  the first failure in a row and does not notify before the warning
  threshold. Deliberately broad, so that a flaky network never looks
  like a configuration error.
- **`Untrusted`:** the CA has no root with this fingerprint, the fetched
  root does not match it, or the server's TLS chain does not lead to
  it. A configuration error: the core shows it and retries later.
- **`Rejected`:** the CA refused the request (HTTP 4xx, except the case
  below). On enrollment this means the token is invalid, used or
  expired, or the CSR's names do not match the token; a new token is
  needed. The core shows the error and retries later.
- **`RenewalRefused`:** HTTP 401 or 403 on a renewal with a renew
  token: the provisioner does not allow renewal after expiry, or the
  certificate was revoked. Only a new token helps, so the core marks the
  profile `needsToken` and stops trying on its own.
- **`ServerError`:** HTTP 5xx, an answer that is too large, cannot be
  parsed or contains no certificate, or a certificate for another key.
  The core retries later.

Every request is limited to 60 seconds in total and its answer's body to
1 MiB; running out of time counts as `Unreachable`. Before the root is
verified anybody on the network can answer, and the read timeout alone
does not stop a server that keeps sending single bytes.
`HttpsURLConnection` ignores cancellation, so the backend stops waiting
for it and closes the connection in the background; otherwise it would
hold the core's mutex.

Deliberately not limited: the size of the response headers. Android's
HTTP code reads them itself and has no limit, so an attacker on the
network could make the app run out of memory within the 60 seconds. The
next check simply tries again. A limit would have to wrap the TLS
sockets, which is too much code for that.

#### Renew token

After expiry step-ca rejects the old certificate in the TLS handshake,
so mTLS is no longer possible. Instead the app sends `POST /1.0/renew`
without a client certificate and with
`Authorization: Bearer <renew token>`: a short-lived JWT signed with
the certificate's key, which proves that the app still holds it.
`ca/RenewToken.kt` builds it the way `step ca renew` does
(smallstep/cli `RenewWithToken`):

- **Header:** `alg` ES384, `typ` JWT, and `x5cInsecure` with the
  expired chain (each certificate as standard Base64 of its DER, not
  URL-safe Base64).
- **Claims:** `iss` `step-ca-client/1.0`; `sub` the leaf's CN; `aud`
  `<CA URL>/renew` (step-ca ignores the port when comparing);
  `iat` and `nbf` now; `exp` now + 5 minutes; a random `jti`, because
  step-ca rejects a token it has seen before.
- **Signature:** made with the KeyChain key through
  `java.security.Signature`, which returns DER. JWS needs the raw
  values `R‖S` with a fixed length (2 × 48 bytes for P-384), so the
  signature is converted.

step-ca (`AuthorizeRenewToken`) checks the chain against its root
ignoring the validity period, the signature with the leaf's key and the
claims with one minute leeway. It renews only if the provisioner has
`allowRenewalAfterExpiry`; otherwise the answer is `RenewalRefused`.

#### Tests

- The core is tested against a fake backend with a small test CA
  (`test/java/ca/`), without a step-ca.
- The protocol parts – parsing the answers, mapping errors to
  `CaException`s, the renew token – are unit tested without a network.
- The size limit, and that a slow answer can be cancelled, are unit
  tested against a small TLS server on localhost that misbehaves on
  purpose. The 60 seconds themselves are not: the test would take that
  long.
- Otherwise the step-ca backend is tested against a real step-ca.

### Core

Everything the app does – enroll, renew, check, change the policy,
delete a profile – goes through one class (`core/KeyTenderCore.kt`) that
combines the repository, the platform layer and the CA backend. UI and
worker only call the core.

- **One operation at a time:** a mutex covers every operation; worker
  and UI run in the same process.
- **KeyChain is the truth about certificates:** after every operation
  and on every check the status (serial, validity, key storage) is read
  again from the actual chain.
- **Android is the truth about the policy:** if the active policy
  differs from the stored one (e.g. the app died between the dialog and
  saving), the core adopts Android's and logs it. Only a policy that
  names every profile's alias (app entry or anchor) is adopted, as only
  such a policy can come from KeyTender's own dialog; anything else is
  left alone, because the stored policy is what “Request role again”
  sends and must not be lost. Nor is a policy adopted that contains a
  URI KeyTender cannot read.
- **Expected failures are not thrown:** the core writes them to status
  and log and returns an outcome for UI and worker. Exceptions are for
  programming errors.
- **Changes with the role dialog have two phases:** `prepare…` checks
  the input and computes entries and anchors without changing anything
  (only a new profile leaves a draft, see below); the UI opens the
  dialog; only after `RESULT_OK` does `confirm` apply the change. A
  cancelled dialog changes nothing.

  - **New profile:** prepare: check the token (subject = CN, not
    expired), fetch the root, derive the alias. After OK: save profile
    and policy, generate the key at once, CSR, enroll, set the
    certificate.

    If the app dies during the dialog, the result is lost. So prepare
    stores a draft: the profile without the token, which is secret and
    expires within minutes. The next check after a restart takes it over
    if Android's policy names its alias, which means the user confirmed:
    it stores the profile, generates the key and marks the profile as
    needing a new token. If the policy named the alias before (the
    leftover anchor of a deleted profile), only an app entry for it
    counts, or the dialog's OK if the restarted UI still gets it. While
    the app still expects the dialog's result, the check leaves the
    draft alone; otherwise `confirm` would find the profile the check
    just stored. Cancelling removes the draft.

    There is only one draft, so the next new profile first takes over an
    earlier one that is confirmed. It does so, and derives its alias,
    only after the CA has answered and in one step with storing its own
    draft: a check can add a profile while the CA is asked. Should the
    alias be taken all the same when the dialog returns OK, `confirm`
    reports a failure and leaves the existing profile alone.

    The app can also die while it enrolls. So a new profile starts out
    marked as needing a new token; success clears the mark, and so does
    an ordinary failure, after which the same token may still work.
  - **Policy (Access screen):** prepare: validate the entries. After OK:
    save the policy, generate missing keys at once.
  - **Delete profile:** prepare: policy without the profile's app
    entries; its alias gets an anchor. After OK: save the policy, remove
    the key, delete the profile; after the last profile give up the
    role.

  After a restart during the dialog the UI no longer knows the change,
  but still gets the OK. It then says so instead of reporting a
  cancelled dialog, and starts a check, which adopts Android's policy. A
  deletion has to be repeated.

  What `prepare…` computed must still hold when the dialog returns OK:
  if a profile were deleted in between, Android's policy would name an
  alias without a key. So `prepare…` reads the profiles only once no
  other operation is running, e.g. a deletion that waits for a check;
  “Save” then reports the missing profile instead of opening the dialog.
  Renewing, enrolling again and changing the thresholds report it too.

  There is also only one window (`launchMode="singleTask"`): opening
  KeyTender again closes an open role dialog, which counts as cancelled.

  If something fails once the change is saved (e.g. the CA is
  unreachable), profile and key stay and the status shows the error;
  “Enroll again” continues from there, often with the same token,
  because step-ca only uses it up on success.
- **Enroll again** reuses the existing key. Only a key that has neither
  a certificate nor a stored public key is replaced: without a public
  key there is no CSR, and without a certificate no app uses the key.
- **Deliberately not handled: a key the user installs under an alias of
  KeyTender**, e.g. a `.p12` named `keytender-phone`. KeyTender takes it
  for its own, and it is deleted with the profile or the role. This is
  an extreme edge case, and no check would be complete: once the alias
  is in the policy, Android deletes the key when the role ends, whatever
  KeyTender does.
- **Checks** (on worker and app start): take over a confirmed draft;
  role held? (log once when it is lost or back); adopt Android's policy
  if it differs; generate missing keys for aliases in the policy (a
  profile that lost its key is marked as needing a new token; a failure
  is recorded in its profile and does not stop the others); per profile
  read the status from KeyChain, assess it, and renew if due and the
  next attempt is reached. The result per profile (OK, renewed, warning,
  expired, needs a token, failed, role lost) is what the worker turns
  into notifications.
- **Failures and retries:**

  - **CA unreachable:** status: last error, failed attempts + 1; logged
    only the first failure in a row; next attempt: backoff.
  - **Server error, untrusted, rejected:** status: same as above; logged
    every time; next attempt: backoff.
  - **Renewal after expiry refused:** status: `needsToken`; logged every
    time; next attempt: none; “Renew now” or a new token.
  - **Role missing, alias not in policy, key missing:** status: last
    error; logged every time; next attempt: after the role is requested
    again or the profile is enrolled again.

  Backoff: 15 minutes, doubling with each failure, at most the check
  interval. Success resets failed attempts, last error and `needsToken`.
  A check that finds nothing to renew resets failed attempts and next
  attempt, and with a valid certificate also the last error. Without a
  certificate the last error says why there is none, so an error during
  a check goes only to the log.

### Storage

Typed DataStore with kotlinx.serialization. Two files: `config`
(profiles, policy, settings, servers used before; changes when the user
edits something) and `state` (certificate status and log; written by the
worker). The log is capped at 500 events, because every write rewrites
the file, and log details at 300 characters. The data is a few kilobytes
and is filtered in memory.

- All access goes through one repository
  (`data/KeyTenderRepository.kt`): reads are Flows, writes are atomic
  per file and validated first. A status change and its log event are
  written together.
- The stored policy is the one Android last confirmed; it changes only
  after the role dialog returned OK.
- A profile cannot be removed while policy entries name its alias.
  Deleting a profile: the role dialog without the profile's app
  entries (its anchor keeps the alias in the policy), then
  `removeKeyPair`, then the profile. The leftover anchor is harmless
  and disappears with the next role dialog. After the last profile the
  app gives up the role: no key is left that could be lost, and the
  settings no longer list KeyTender as credential management app.
- While profiles exist the app never gives up the role, because
  Android deletes all keys of the credential management app with it.
  Keys are not exportable, so a lost key cannot be restored: the
  profile needs a new token.
- A corrupt file is replaced by an empty one. The files are JSON; new
  fields get default values, and fields and serial names are never
  renamed.

### Background work

- All jobs run the same worker (`work/CheckWorker.kt`): the core's
  check, then the next retry, then the notifications. It always reports
  success; retries are the core's backoff, not WorkManager's.

  - `check` (periodic): every check interval (default 6 hours);
    scheduled at app start and again when the interval changes.
    Constraint: none: offline the CA is “unreachable” (logged once,
    backoff), and warnings still come.
  - `retry` (once): at the earliest backoff retry of all profiles;
    replaced by every check, cancelled when none is pending. Constraint:
    connected, so it runs as soon as the network is back.
  - `check-now` (once): app start, and after actions in the app (renew,
    enroll, thresholds, role request), so notifications and the retry
    follow. Constraint: none.
  - `renew-<alias>` (once): “Retry” in a notification: renew now, then
    check. Constraint: none.

  WorkManager keeps the jobs across reboots. Doze defers them to
  maintenance windows, which is fine for a 6-hour interval and renewal
  20 days ahead. Even in the worst standby bucket (`restricted`) the job
  runs at least daily and is kept across reboots. The battery
  optimization exemption is therefore not needed. “Renew now” in the UI
  calls the core directly.

  Each run is recorded with its job in `state.json` (the last 100), not
  in the log: routine, but it shows whether Doze and standby buckets let
  the jobs run. The settings can show it next to the battery
  optimization.
- Renewal starts once the remaining validity drops below the profile's
  threshold. Failures are retried with growing intervals (see “Core”).
- The threshold is capped at two thirds of the certificate's lifetime.
  The CA decides the lifetime; if it issues shorter certificates than
  the threshold assumes, every fresh certificate would be due at once
  and the worker would renew on every check. With 30-day certificates
  and “renew from 20 days” the cap does not apply.
- The warning threshold shrinks in the same proportion, so a warning
  always comes after renewal starts. With the default thresholds (20 and
  7 days), a 24-hour certificate is renewed from 16 hours before expiry,
  and the warning comes from 5.6 hours.
- An expired certificate is still due: the worker tries a renewal with a
  renew token (see “Certificate lifecycle”). The status stays *Expired*
  until it succeeds. If step-ca refuses, the status is marked
  `needsToken` and the worker stops trying for it; “Renew now” still
  tries.
- When the remaining validity drops below the warning threshold while
  renewal keeps failing, a notification appears (see “Notifications”).

## Feature scope

Role, policy, certificate profiles, enrollment with a token and
automatic renewal, with access to the CA behind a backend interface.

- **Role**: Request the role, show its status, give it up.
- **Policy**: Entries app × `host:port` → alias; pick the app from the
  installed apps; a change requests the role again.
- **Certificate profile**: Alias, CN, CA URL, root fingerprint, key
  type EC P-384; several profiles possible.
- **Certificate profile**: Renewal and warning threshold per profile.
- **Enrollment**: Token from the clipboard, key generated on the
  device in the TEE.
- **Renewal**: Automatic in the background, manual via “Renew now”.
- **CA backend**: Interface for CA access (CA certificates, enroll,
  renew); step-ca as the only implementation.
- **Status**: Serial number, valid from/to, key storage
  (TEE/StrongBox/secure hardware/software/unknown), last renewal, next
  attempt, last error.
- **Notifications**: Expiry approaching, renewal failed, role lost.
- **Log**: Recent events stored locally, without secrets.
- **Renewal after expiry**: With a renew token signed by the key, if
  the provisioner allows it.

### Configuration options

- **Profile:** alias (`keytender-device`, shown as `device`): Name in
  the KeyChain; the policy refers to it. Derived from the CN, not
  editable.
- **Profile:** common name (`device`): Name in the certificate; the
  server grants access based on it.
- **Profile:** backend (`step-ca`): Which CA backend serves the profile;
  only step-ca in the MVP.
- **Profile:** CA URL (`https://ca.example.org:9000`): step-ca.
- **Profile:** root fingerprint (SHA-256, 64 hex characters): The only
  root the app trusts for the CA connection.
- **Profile:** key type (EC P-384): Key algorithm.
- **Profile:** renew from (20 days remaining): Threshold for automatic
  renewal.
- **Profile:** warn from (7 days remaining): Threshold for the
  notification.
- **Policy:** app (`org.example.app`): Package name, chosen from the
  installed apps.
- **Policy:** host:port (`app.example.org:443`): Target the alias
  applies to.
- **Policy:** alias (`device`): Which profile the app gets there.
- **General:** check interval (6 hours): Interval of the background
  check.
- **General:** notifications (on): Report warnings and errors.

## UI

Six screens, English texts in `strings.xml` (a translation is a second
file). Navigation: a bottom bar with **Certificates**, **Access** and
**Log**; Settings via a wrench button at the top right of the three main
screens. Everything that changes the policy or a key asks for
confirmation first.

### 1. Overview (Certificates)

- A banner at the top shows the role status: green “Managing
  credentials”, or red “Not active” with a **Request role** button
  (sends the stored policy). Only shown once profiles exist; before
  that, not holding the role is normal. Refreshed on every resume, since
  the role can be removed in the settings.
- Below it, if notifications are on in KeyTender but Android blocks them
  (permission, app switch or the channel): a red banner with **Allow**
  (permission dialog or Android's notification settings) and **Turn
  off** (switches KeyTender's setting off, for users who want no
  notifications). Also refreshed on every resume.
- Likewise if “Allow background usage” is off (App battery usage:
  Restricted): a red banner with **App info**, since renewal then
  silently stops.
- Likewise on Android 17 without the local network permission
  (`ACCESS_LOCAL_NETWORK`, needed with target 37 to reach a CA on the
  local network): a red banner with **Allow**. The wizard asks for it at
  the first contact with the CA (**Check**); Settings show it too. If
  Android no longer shows the dialog (denied for good), the next
  **Allow** opens the app's settings – never right after a denial;
  revoking in the settings counts as a first denial. Without the
  permission, connections to the local network time out (no immediate
  error), so a profile's last error “unreachable” gets the hint that
  this may be the reason, with **Allow** – only on Android 17 and only
  while the permission is missing.
- One card per profile: alias as the title, CN below, a progress bar for
  the remaining validity (“18 of 30 days left”), and a status chip:
  *Valid*, *Renewal due*, *Error*, *Expired*, or *New token needed*,
  which overrides the others. The unit follows the lifetime (days; hours
  or minutes for short test certificates); it is recomputed every
  minute.
- Floating action button **+** starts the profile wizard.
- Empty state: a short explanation of what the app does and one button
  **Set up first certificate**.

### 2. Profile detail

- Header: alias, CN, status chip.
- Section **Certificate**: serial number, issuer, valid from/to, SHA-256
  fingerprint (tap to copy), key storage (TEE, StrongBox, secure
  hardware of unknown kind, software or unknown).
- Section **Renewal**: renew from / warn from (**Edit**: the only
  editable values; CA URL, fingerprint and CN belong to key and
  certificate, changing them means a new profile; for a short-lived
  certificate the shortened values), last renewal, last check, next
  retry and failed attempts while backing off, last error with time.
- Section **Used by**: the policy entries that point to this alias, with
  a link to the Access screen.
- Actions: **Renew now**, **Enroll again** (with a new token; keeps the
  key, so apps that cache it keep working), and under an overflow menu
  **Delete profile**: removes the profile together with its key and
  certificate, after a warning that the apps listed under “Used by” lose
  access; the warning also explains the anchor
  `<alias>.keytender.internal` that the system dialog lists under
  KeyTender. It opens the system dialog (the profile's policy entries go
  away), then deletes the key and the profile. There is no separate
  “Remove key”: a profile without a key is useless, and enrolling again
  reuses the existing key anyway.

### 3. Profile wizard

Five steps with a progress indicator:

1. **CA**: CA URL (`https://ca.example.org:9000`) and root fingerprint
   (colons and spaces ignored). A **Check** button fetches
   `/root/<fingerprint>` and shows the root's subject, so typos surface
   immediately; **Next** only after a successful check. For a further
   profile both are prefilled from the last one (the most likely case is
   another certificate from the same CA, and it avoids retyping the
   fingerprint); a line “Taken from profile …” says so, and **Other CA**
   clears both fields.
2. **Identity**: CN (`device`), key type (EC P-384, fixed).
   The alias is derived from the CN and shown below it.
3. **Access**: the apps and `host:port` targets that get this
   certificate, chosen from a searchable list of apps with a launcher
   entry (the same dialog as in “Access”); may be left empty.
4. **Enrollment**: paste the token. The token's subject must match the
   CN and it must not have expired; otherwise the step shows the
   problem. It shows until when the token is valid. The token is kept in
   memory only, not in saved state.
5. **Summary**: everything at a glance, then **Create**. One system
   dialog confirms the role and the new policy entries (an anchor if
   there are none); right after OK the app generates the key, then
   requests the certificate. Afterwards it tells the user to force-stop
   the consuming apps once, with an **App info** button per app, since
   apps keep their earlier choice until they restart (see “App
   compatibility”). If enrolling
   fails after OK (e.g. the CA became unreachable), the profile exists
   anyway; the last page says so and points to “Enroll again” in the
   profile.

Before the dialog returns OK only a draft without the token is stored,
for the case that the app dies meanwhile (see “Core”). If it is
cancelled, the wizard stays open on the summary with the entered values
(to try again); leaving the wizard discards them. A cancelled system
dialog leaves Android's policy, the role and all keys as they were.

### 4. Access (policy)

- A list grouped by app: app icon and name, below it the `host:port`
  entries with the alias they get.
- **Add**: choose the app from a searchable list of installed apps,
  enter `host:port` (`app.example.org:443`), pick the alias from the
  existing profiles. An entry for the same app and `host:port` is
  replaced (KeyChain hands out one alias per app and URI). Under the
  server field the dialog suggests servers used before, filtered by what
  is typed, those used with the chosen app first; a tap fills the field.
  KeyTender records every `host:port` of a policy Android confirmed (or
  that was adopted from Android; not anchors), together with the apps,
  in `config` (`servers`, at most 50, the least recently used dropped
  first); servers of the current policy, and those of entries added in
  the open screen but not yet saved (Access draft, wizard), are always
  suggested, the unsaved ones first. They stay after their entries are
  removed, e.g. to set up a new profile for the same servers; × forgets
  one that no entry uses.
- **Remove** per entry. Changes are a draft at first: a bar “Unsaved
  changes” offers **Discard** and **Save**.
- Saving shows a note that Android will ask for confirmation, then opens
  the system dialog.
- If the system dialog is cancelled, the old policy stays in force, the
  draft stays, and the screen says so.
- Apps pick up a change only after they restart (force stop). The note
  before saving says so.
- Without profiles: a hint and **Set up first certificate**.

### 5. Log

- A chronological list: time, profile, event (enrolled, renewed, error,
  role granted/lost/given up, policy changed, profile deleted), short
  detail. Routine checks are not logged; the profile shows the last
  check.
- Newest first. Filter chips by profile (also deleted ones still in the
  log) and by *errors only*.
- **Share** exports the entries shown (with the filter applied) as text,
  for example for a bug report. No tokens, keys or certificate contents
  appear in it.

### 6. Settings

- On Android 17: whether KeyTender may access the local network, with
  **Allow**.
- Check interval (1, 3, 6, 12 or 24 hours; default 6), notifications
  on/off. If Android blocks the notifications although they are on, the
  screen says so and **Allow** asks for the permission or opens
  Android's notification settings.
- Battery: shows Optimized (default), Unrestricted, or – in red – that
  “Allow background usage” is off
  (`ActivityManager.isBackgroundRestricted`; then no background jobs run
  at all, unlike the automatic `restricted` standby bucket). **Set to
  unrestricted** opens Android's dialog directly
  (`ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`, permission
  `REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`; restricted on Google Play,
  which KeyTender does not use). Going back has no dialog, hence a link
  to App info. Optional: the job runs at least daily even in the
  `restricted` standby bucket (see “Background work”). Next to it the
  recorded background runs (last runs, longest gap).
- Recorded background runs: number since when, the longest gap
  (including the time since the last run) and the last five runs.
- About: version, the license (GPL-3.0-or-later), the libraries'
  licenses and a link to the source code
  (https://github.com/wagnerflo/keytender).

### Notifications

One channel (“Certificate problems”). At most one notification per
profile, showing its most severe problem; a lost role replaces them all.
From least to most severe:

- **Failing:** a lasting error: rejected, untrusted, server error,
  platform error. Text: “Renewal of device failed” + error. Actions:
  Open profile, Retry.
- **Warning:** warning threshold reached and renewal keeps failing (also
  an unreachable CA). Text: “device expires in 6 days” + error.
  Actions: Open profile, Retry.
- **Expired:** expired, renewal is still tried. Text: “device has
  expired”. Actions: Open profile, Retry.
- **Needs token:** renewal after expiry refused, or the key was lost.
  Text: “device needs a new token”. Actions: Open profile.
- **Role lost:** the role is not held although profiles exist. Text:
  “Credential management is no longer active”. Actions: Open app.

- **An unreachable CA alone does not notify**, only once the warning
  threshold is reached: a short outage of the CA 19 days before expiry
  is no news.
- **Dismissed notifications** return only when the problem gets worse
  (e.g. from warning to expired). The kind shown last is stored per
  profile in `state.json`; while a notification is shown, its text is
  updated silently.
- **Solved problems** (renewal succeeded, enrolled again, profile
  deleted) remove the notification.
- Successful renewals do not notify; they only appear in the log.
- Notifications need `POST_NOTIFICATIONS` (Android 13+); the wizard asks
  for it after the first profile. Without it, or with notifications off
  in the settings, nothing is shown.

The rules are pure Kotlin (`notify/Notices.kt`) and unit-tested.
They decide which notification each profile gets and pass on its kind
and values (alias, remaining validity, last failure), not text.
`notify/Notifier.kt` turns them into title and text from the string
resources, so the notifications can be translated, and shows them.

## Builds and distribution

- **Libraries:** Jetpack Compose (Material 3), Navigation Compose,
  Lifecycle (ViewModel, `collectAsStateWithLifecycle`), WorkManager,
  DataStore, kotlinx.serialization, BouncyCastle (`bcpkix`) for the
  CSR. Tests: JUnit and kotlinx-coroutines-test. Google Play services
  are not needed.
- **Duplicate files:** BouncyCastle's jars (`bcprov`, `bcutil`,
  `bcpkix`) all ship `META-INF/LICENSE.md`; the build keeps one copy
  (`pickFirsts`) and excludes the duplicated OSGi manifest. No foojay
  toolchain resolver.
- **Build types:** three, all from the same source.
  - `release`: what F-Droid builds and publishes. R8 shrinks, optimizes
    and obfuscates it; the keep rules are in `src/keepRules/rules.keep`
    (the libraries bring their own).
  - `releaseTest`: the same R8 build, but signed with the debug key and
    installed as the debug app. It exists to test R8's output on the
    device: a missing keep rule only shows when the app runs.
  - `debug`: without R8.

  `debug` and `releaseTest` are a separate app
  (`de.wagnerflo.keytender.debug`, named “KeyTender Debug”) with its own
  data, installed next to the release app.
- **Test in another Android user:** only one app per Android user can
  hold the credential management role. A debug build that requests it
  takes it from the release app, and Android removes the release app's
  keys; taking the role back works, but every profile then needs a new
  token. So test builds run in another Android user, and everyday use
  stays untouched.
- **No Baseline Profile in `releaseTest`:** Android Studio installs a
  Baseline Profile along with every non-debuggable build, and in
  another Android user that install fails
  (`INSTALL_BASELINE_PROFILE_FAILED`). The build therefore disables the
  profile tasks for `releaseTest`.
- **Distribution:** only on F-Droid. F-Droid builds the app from the
  tagged source and signs it with its own key, so the project has no
  release keystore. What F-Droid requires, and how it is met:
  - a free license: GPL-3.0-or-later (`LICENSE`)
  - only free dependencies: AndroidX, Kotlin, kotlinx.serialization,
    Bouncy Castle
  - no dependency-info block in the APK: `dependenciesInfo` is off
  - store texts and the icon: under `fastlane/metadata/android/en-US/`
- **Self-built and F-Droid APKs do not mix:** they have different
  signatures, so switching means reinstalling, which loses role, keys
  and profiles. If that becomes a need: reproducible builds, where
  F-Droid publishes the developer-signed APK.

## Security

- **Private key:** Generated in the KeyChain, in the TEE, never leaves
  it, not exportable. *Why:* The app never holds key material; a lost
  backup cannot leak it.
- **Key on renewal:** Keep the key, replace only the certificate with
  `setKeyPairCertificate`. *Why:* Apps that cache the key keep working
  (see “App compatibility”); no new policy confirmation needed.
- **Trust in the CA:** Only the root pinned by fingerprint in the
  profile, not the system trust store. *Why:* A compromised public CA
  cannot impersonate step-ca.
- **Enrollment token:** Used once, kept only in memory, never logged or
  stored. *Why:* A token is a one-time password for a certificate.
- **Renewal:** Via mTLS with the current certificate, after expiry with
  a renew token signed by the same key. *Why:* No secret
  needs to be stored for renewals.
- **Validity:** Short (e.g. 30 days) via the provisioner, renewal well
  before expiry. *Why:* A lost device that cannot reach the CA loses
  access after a few weeks at most.
- **Lost device:** Revoke its certificate (`step ca revoke`); the server
  checks the CRL, step-ca refuses to renew revoked certificates. *Why:*
  With renewal after expiry, expiry alone no longer cuts a device off:
  once it reaches the CA again it can renew.
- **Policy:** Exact `host:port` per app, no wildcards. *Why:* Each app
  gets the key only where it needs it.
- **Log:** Events and KeyTender's own error texts only, no tokens,
  keys, certificate contents or error texts from the CA (see “Errors”
  under “CA backends”). *Why:* The log can be shared without second
  thoughts, and the CA's texts are not under KeyTender's control.
- **Network:** Cleartext traffic disabled (network security config).
  *Why:* The app only talks to the CA, and only over TLS.
- **Backup:** `android:allowBackup="false"` plus data extraction rules
  that exclude everything (on Android 12+, `allowBackup` alone does not
  stop device-to-device transfer). *Why:* Keys are tied to the device
  anyway.

### Not in scope

- Protection against an attacker with root on the device or an unlocked
  bootloader.
- Revocation on loss: done centrally on step-ca and through the CRL the
  server checks; the app could trigger it for its own certificate (see
  “Revocation” in `todo.md`).
- Devices with an MDM or work profile: Android allows the credential
  management role only on devices without one.

## Sources

- [Android 12 for enterprise: credential management
  app](https://developer.android.com/work/versions/android-12)
- [KeyChain API
  reference](https://developer.android.com/reference/android/security/KeyChain)
- [AppUriAuthenticationPolicy API
  reference](https://developer.android.com/reference/android/security/AppUriAuthenticationPolicy)
- [step-ca documentation](https://smallstep.com/docs/step-ca/)
- [Home Assistant Companion for Android (source
  code)](https://github.com/home-assistant/android)
- [RFC 7030: Enrollment over Secure
  Transport](https://www.rfc-editor.org/rfc/rfc7030)
- [Ultimate Certificate Manager
  (UCM)](https://github.com/NeySlim/ultimate-ca-manager)
- [EJBCA: EST](https://docs.keyfactor.com/ejbca/latest/est)
