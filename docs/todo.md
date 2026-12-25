# To do

## Next

1. **Everyday test:** `releaseTest` in the main user for several days,
   with the HA app and Vanadium, background renewal without opening the
   app and across reboots (Settings → background runs), renewal after
   expiry with a renew token (optional; for short certificates set the
   provisioner's `defaultTLSCertDuration`, e.g. `5m`, since
   `--not-after` on `step ca token` only limits the token). Switching to
   the F-Droid app later takes the role over and deletes the debug
   app's keys, so each profile needs a new token once.
2. **Release:** tag `v1.0` and submit merge request to fdroiddata.
3. **HA app patch:** the HA app drops its cached key and chain when the
   TLS handshake fails or the certificate changes.

## Changing the key type

The key type is fixed: EC P-384, with SHA-384 for CSR and renew token
(`ES384`). When a further key type comes (another curve, RSA), existing
profiles must keep working. That needs code that derives the algorithms
from the profile's public key instead of constants: the curve or RSA
from the key, then the signature algorithm for the CSR (`pki/Csr.kt`)
and the JWS `alg` and signature size for the renew token
(`ca/RenewToken.kt`), and the curve when generating the key
(`AndroidCredentialPlatform.generate`). `KeyType` then gets a second
value, and the old one must stay readable.

## Planned features

- **Profile via QR code**: CA URL, fingerprint and token in one code,
  so nothing has to be copied to the device.
  - Content: a URI,
    `keytender://enroll?ca=<url>&fp=<sha256>&token=<jwt>` with the CA
    URL URL-encoded. The CN needs no field: the token carries it as
    `sub`, and the wizard checks both against each other anyway. A
    step-ca token has roughly 700–1000 characters; the code gets dense
    but stays well readable (a QR code holds almost 3000 bytes).
  - Generating it: no tool of our own; a script
    `scripts/profile-qr.sh <cn>` around `step ca token` and
    `qrencode -t ANSIUTF8`, which draws the code in the terminal. CA
    URL and root fingerprint come from step's own configuration,
    `$(step path)/config/defaults.json` (`ca-url`, `fingerprint`), as
    `step ca bootstrap` writes it; so the code always matches the CA
    the token comes from. Further `step ca token` options (e.g.
    `--provisioner`) are passed through. Described in the README.
  - Reading it: KeyTender registers for `keytender://enroll` (intent
    filter). Any QR app or the system camera offers to open the link,
    and KeyTender starts the wizard with the fields filled in. No
    camera permission, no new library.
  - Security: the code is as secret as the token, and as short-lived
    (single-use, expires within minutes): showing it in the terminal is
    fine, photographing or sending it is not. The scanner app sees the
    token and may keep it in its history; acceptable for a single-use
    token, but mentioned in the README. Any app can open such a link,
    also with another CA and fingerprint, so the wizard only fills in
    the fields: the user still sees them and runs the check as before.
- **Config export**: Back up profiles and policy, without keys.

## On request

Not planned. Built only when someone has a concrete use case and asks
for it.

- **Import a `.p12`:** key and certificate created elsewhere (e.g.
  `step ca certificate` plus `step certificate p12` on an admin
  machine), installed with `DevicePolicyManager.installKeyPair` (not
  user-selectable), then renewed as usual. Possible uses: taking over an
  existing certificate, or a CA without a token procedure. Reasons
  against it for now:
  - The key has existed outside the device, and renewal keeps it; the
    guarantee “the key never leaves the device” does not hold for it.
  - The token covers every known use case.
  - It adds a file picker, password handling and a second path through
    the wizard.
  - Open point if it is ever built: the app probably only gets access to
    the imported key with the flag
    `INSTALLKEY_REQUEST_CREDENTIALS_ACCESS`.
- **StrongBox:** the key in the StrongBox secure element as an option
  per profile, falling back to the TEE on
  `StrongBoxUnavailableException`. Findings on the device:
  - `KeyGenParameterSpec.setIsStrongBoxBacked(true)` works with
    `generateKeyPair` in this role; the key reports security level
    StrongBox.
  - For EC, StrongBox only supports the digests NONE and SHA-256.
  - Apps whose TLS stack hashes itself and has the key sign with NONE
    (Chromium) work with a StrongBox key. Apps that ask the key store
    for a SHA-384 or SHA-512 signature fail with `INCOMPATIBLE_DIGEST`
    (keystore2 log).
  - Workaround on the server: limiting the signature algorithms offered
    for client certificates to ECDSA with SHA-256 makes those apps sign
    with SHA-256, and they connect again. For nginx:
    ```
    ssl_conf_command ClientSignatureAlgorithms ECDSA+SHA256;
    ```
    The UI would then note that such apps need this server setting.

  Reasons against it for now:
  - It only makes the key harder to copy out of the device. An attacker
    with root can use a TEE key as well as a StrongBox key; extraction
    needs a TEE exploit or hardware attack, which is out of the threat
    model, and short validity plus revocation limit the damage.
  - Losing SHA-384/512 costs no security for a P-256 key (128 bits,
    as SHA-256 has), but it breaks apps like the HA app without a
    server change.
  - StrongBox is noticeably slower, and the option adds UI and tests.
  - StrongBox only supports P-256, while keys are now P-384 (see
    “Generate key” in `design.md`). StrongBox profiles would need P-256
    keys again, i.e. a second key type (see “Changing the key type”).
- **Create the token in the app:** step-ca has no endpoint that hands
  out tokens. `step ca token` builds the token on the client: it fetches
  the JWK provisioner's encrypted private key (`GET /provisioners`,
  field `encryptedKey`, a JWE), decrypts it with the provisioner
  password and signs the JWT itself. The app could do the same (roughly
  200–300 lines, BouncyCastle suffices, plus a password field in the
  wizard) and copying the token would disappear. Reasons against it for
  now:
  - The provisioner password would have to be typed on the device.
    Whoever has it can issue any number of certificates for any name, as
    long as the CA is reachable; a token is single-use, for one name,
    and expires within minutes.
  - “Profile via QR code” (above) removes the copying without that
    downgrade.
  - If it is ever built: a separate provisioner only for devices,
    restricted to the allowed names by a provisioner policy and with
    short certificate lifetimes; the password is never stored and is
    discarded after enrollment. This is then about what EST's username
    and password are.
- **RSA key type**: For services that cannot do EC; see “Changing the
  key type”.
- **EST backend**: Second backend for EST servers such as UCM, EJBCA,
  Vault, DigiCert or Sectigo; see “EST backend” below.

### EST backend

A second backend for servers that speak EST (RFC 7030).

**Why EST:** it is a standard protocol and maps almost one to one onto
the step-ca operations.

- **CA certificates:** step-ca `GET /root/<sha256>`; EST
  `GET /.well-known/est/cacerts`.
- **Enroll:** step-ca `POST /1.0/sign`, CSR + token; EST
  `POST /.well-known/est/simpleenroll`, CSR + username/password.
- **Renew:** step-ca `POST /1.0/renew` over mTLS; EST
  `POST /.well-known/est/simplereenroll`, new CSR over mTLS.

**Who speaks EST:** UCM (open source), EJBCA (Enterprise edition),
HashiCorp Vault (Enterprise), DigiCert Private CA, Sectigo Certificate
Manager. Not covered: Microsoft ADCS (SCEP via NDES only, RSA only for
device enrollment) and step-ca itself (own API, hence the step-ca
backend).

**Differences from step-ca:**

- Enrollment credential: username and password or a one-time code via
  HTTP Basic instead of a token. A QR code can carry it just the same.
- Renewal needs a new CSR signed with the existing key; step-ca does
  without. A `newCsr` callback in `renew` covers this.
- Responses are base64-encoded PKCS#7 (certs-only). Android's
  `CertificateFactory` should read them; to be checked.
- Servers with several CAs use labels: `/.well-known/est/<label>/…`.
  That becomes a profile option.
- The server must allow renewal with the same key (EJBCA: option
  “Certificate Renewal with Same Keys”). If it enforces a new key, apps
  that cache the key hang (see “App compatibility” in `design.md`).
- Check whether target servers require the `tls-unique` channel binding
  (RFC 7030, section 3.5); TLS 1.3 does not define it.

**Testing:** UCM in a Docker container as the reference server, at least
v2.244 – earlier versions failed EST re-enrollment over mTLS.

**Not in this bundle:** SCEP (needed only for ADCS; CMS envelopes and
RSA), ACME (no fit for device identities), CMP (heavy), vendor REST APIs
(they need API keys that do not belong on a device).

**Effort (estimate):** a few hundred lines of Kotlin for the backend,
plus the credential fields and a backend choice in the wizard.
