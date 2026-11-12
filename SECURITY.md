# Security policy

KeyTender manages client keys and certificates, so security reports
are welcome and taken seriously.

## Reporting a vulnerability

Please do not open a public issue. Use GitHub's private reporting
instead: on the repository's “Security” tab, “Report a
vulnerability”. Only the maintainer sees the report.

Helpful in a report:

- what an attacker can do, and what they need for it (e.g. an app
  installed on the device, a position in the network, access to the
  CA)
- the steps to reproduce it, with the KeyTender version, the Android
  version and the device
- the log from KeyTender's Log screen, if it helps; it contains no
  tokens or keys

KeyTender is maintained in spare time. Reports are answered as soon as
possible; a fix comes with the next release, and the report is made
public once that release is out, unless agreed otherwise.

## Supported versions

Only the latest release gets fixes.

## Scope

In scope is everything KeyTender itself does, for example:

- the handling of the private key, the enrollment token and the renew
  token
- the connection to the CA: pinning of the root, mTLS, the renew token
- the policy that decides which app gets the key for which `host:port`
- anything secret ending up in storage, the log or notifications

Not in scope, as described under “Security” in
[docs/design.md](docs/design.md):

- an attacker with root on the device or an unlocked bootloader
- weaknesses in step-ca, in the server checking the client
  certificates, or in Android itself (please report those to their
  projects)
