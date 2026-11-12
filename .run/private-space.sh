#!/bin/sh
# Builds a variant (debug or releaseTest), installs it into the Private Space of
# the connected phone and starts it. The Private Space must be unlocked.
set -eu
variant=${1:?usage: $0 debug|releaseTest}
cd "$(dirname "$0")/.."

adb=$(command -v adb || true)
if [ -z "$adb" ] && [ -f local.properties ]; then
    sdk=$(sed -n 's/^sdk\.dir=//p' local.properties | sed 's/\\:/:/g; s/\\\\/\\/g')
    adb="$sdk/platform-tools/adb"
fi
[ -x "$adb" ] || { echo "adb not found (PATH or sdk.dir in local.properties)" >&2; exit 1; }

# The Private Space is a profile of type profile.PRIVATE; its id differs per phone.
user=$("$adb" shell cmd user list -v | sed -n 's/.*id=\([0-9]*\),.*type=profile\.PRIVATE.*/\1/p' | head -n 1)
[ -n "$user" ] || { echo "No Private Space found on the phone" >&2; exit 1; }

task=assemble$(printf %s "$variant" | cut -c1 | tr a-z A-Z)$(printf %s "$variant" | cut -c2-)
./gradlew "$task"
"$adb" install -r --user "$user" "build/outputs/apk/$variant/KeyTender-$variant.apk"
# Both variants are the app de.wagnerflo.keytender.debug.
"$adb" shell am start --user "$user" -n de.wagnerflo.keytender.debug/de.wagnerflo.keytender.MainActivity
