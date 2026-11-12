# KeyTender

KeyTender is an Android app that gets client certificates from your own
[step-ca](https://smallstep.com/docs/step-ca/), renews them
automatically and lets the apps you choose use them for mutual TLS – for
example the Home Assistant app and Chromium-based browsers such as
Vanadium. No certificate prompts and no MDM: KeyTender becomes Android's
*credential management app* (Android 12 and later), the key is generated
in the phone's secure hardware and never leaves it.

The design and the decisions behind it are in
[docs/design.md](docs/design.md), open work and planned features in
[docs/todo.md](docs/todo.md).

## Status

Version 1.0. Tested on a Pixel 8 with GrapheneOS (Android 17), with
the Home Assistant app and Vanadium. Only step-ca is supported so far;
a backend for EST servers is planned.

## Requirements

- Android 12 or later, without MDM or work profile: Android grants the
  credential management role only on such devices. Only one app per
  Android user can hold it.
- A step-ca with a JWK provisioner (see below).
- A server that asks for client certificates (mTLS) and accepts EC
  P-384 keys, e.g. a reverse proxy in front of the services.

## Installing

Releases will be on F-Droid, which builds and signs them from the
tagged source. Until then, build the app yourself (see “Building”).

## Using it

1. In KeyTender, set up a profile: the CA's URL and root fingerprint,
   the common name, the apps and `host:port` that get the
   certificate, and a one-time token from step-ca.
2. Confirm Android's dialog. KeyTender generates the key in the
   device's secure hardware and gets the certificate.
3. Force-stop the chosen apps once (App info, Force stop): until they
   restart they keep using what they knew before, e.g. no
   certificate.

From then on KeyTender renews the certificate in the background, keeps
the key, and notifies you only if renewal keeps failing or a new token
is needed. Renewal needs the CA to be reachable; if it is only
reachable at home, the renewal threshold (20 days by default) must
cover the time away.

## Setting up step-ca

A separate JWK provisioner for phones; renewal after expiry is optional
but saves new tokens when a phone was off for a while:

```
step ca provisioner add android --type JWK --create \
  --x509-default-dur 720h --x509-max-dur 720h \
  --allow-renewal-after-expiry
```

The root fingerprint the app asks for:

```
step certificate fingerprint $(step path)/certs/root_ca.crt
```

A one-time token for a certificate with the common name `phone` (it is
valid for a few minutes; paste it into the app):

```
step ca token phone --provisioner android
```

Your server then grants access by the certificate's common name. Have
it check the CA's CRL too, so that a revoked certificate
(`step ca revoke`) loses access at once. KeyTender's keys are EC P-384;
the certificates are signed by your CA as usual.

## Building

```
./gradlew testDebugUnitTest assembleDebug
```

Debug builds are a separate app, `de.wagnerflo.keytender.debug`
(“KeyTender Debug”), next to the release app. Only one app per Android
user can be the credential management app, and taking the role over
deletes the other app's keys; so test debug builds in another Android
user, such as the Private Space (see “Builds and distribution” in the
design document). `.run/private-space.sh debug` (or `releaseTest`,
the R8 build) builds the app, installs it into the Private Space of the
connected phone and starts it; Android Studio has it as the run
configurations “Private Space: …”.

Notes on the Private Space:

- It is an Android user of its own (`adb shell pm list users`) that runs
  next to the main user. The debug app there only serves apps in the
  Private Space, e.g. the browser installed there. Unlike a second full
  user, the main user stays in the foreground, so wireless debugging
  stays connected.
- Your own run configuration needs `--user <id>` as install flags and
  as launch flags. The Private Space must be unlocked, otherwise starts
  are dropped silently. Use Run, not “Apply Changes”.
- Only the default home app can unlock the Private Space; launchers
  without support (e.g. Nova) cannot. Setting “Lock private space
  automatically” to “only after device restarts” keeps it open between
  test sessions.

Releases are built and signed by F-Droid.

### A step-ca for testing

A throwaway CA in Docker, reachable only from this computer. The
password protects nothing of value:

```
docker run -d --name testca -p 127.0.0.1:9000:9000 \
  -e DOCKER_STEPCA_INIT_NAME=Test \
  -e DOCKER_STEPCA_INIT_DNS_NAMES=localhost \
  -e DOCKER_STEPCA_INIT_PROVISIONER_NAME=android \
  -e DOCKER_STEPCA_INIT_PASSWORD=test-only \
  smallstep/step-ca
```

Forward the port to the connected phone; the CA URL in the app is then
`https://localhost:9000`:

```
adb reverse tcp:9000 tcp:9000
```

The root fingerprint:

```
docker exec testca step certificate fingerprint \
  /home/step/certs/root_ca.crt
```

A one-time token for the common name `phone`, valid for a few minutes:

```
docker exec testca step ca token phone --provisioner android \
  --provisioner-password-file /home/step/secrets/password
```

## Code style

Preferences rather than strict rules; readability wins where they
clash.

- **Line length:** at most 72 characters, in code and documents, for
  reading in a terminal. Exceptions: imports, test names in backticks
  and URLs. Documents use lists, not tables.
- **`if` without `else`:** the body goes on its own line. One
  statement of up to three lines gets no braces; longer bodies and
  several statements do.

  ```kotlin
  if (busy)
      return
  ```

- **`if` with `else`** used as an expression may stay on one line:
  `val text = if (held) a else b`.
- **Arguments:** if they fit on the line after the call, the closing
  parenthesis ends that line, without a trailing comma. If they have to
  be wrapped, each line ends with a comma and the closing parenthesis
  gets its own line.

  ```kotlin
  throw CaException.ServerError(
      "CA returned a certificate for a different key")

  enrollWith(
      profile, token.trim(), claims!!.sans,
      keyFor(profile),
  )
  ```

- **Parameter lists:** on the declaration's line only if the whole
  declaration up to `{` or `=` fits; otherwise one parameter per line,
  with trailing comma and the closing parenthesis on its own line.
- **Expression bodies:** if the expression spans several lines, break
  after `=` and indent it. One-line expression bodies stay on one
  line.

  ```kotlin
  suspend fun check(): CheckResult =
      lock.withLock {
          …
      }

  private fun now(): Instant = clock.instant()
  ```

- **Few indirections:** no injectable parameter nobody injects (such
  as a dispatcher), top-level functions instead of an `object` with a
  single function, and code used in one place where it is used.

## Security

To report a vulnerability, see [SECURITY.md](SECURITY.md). How
KeyTender handles keys, tokens and the connection to the CA is
described under “Security” in the design document.

## License

Copyright © 2026 Florian Wagner

This program is free software: you can redistribute it and/or modify it
under the terms of the GNU General Public License as published by the
Free Software Foundation, either version 3 of the License, or (at your
option) any later version. See [LICENSE](LICENSE).
