#!/bin/bash
# Rehearses sign-release.sh with throwaway keys, so that a release is not the first time it runs.
# Wants an APK in apk/ and the version it has: test-sign-release.sh 15.1.0
set -euo pipefail
version=$1
here=$(cd "$(dirname "$0")" && pwd)
work=$(mktemp -d); trap 'rm -rf "$work"' EXIT
export KEYSTORE_PASSWORD='a b:c=d$e' KEY_ALIAS=newzuku KEY_PASSWORD='a b:c=d$e' GITHUB_ENV=$work/env GITHUB_REF_TYPE=tag
make() { keytool -genkeypair -keystore "$1" -storepass "$2" -alias "$3" -keyalg RSA -keysize 2048 -validity 99 -dname CN=Rehearsal 2>/dev/null; }
make "$work/new" "$KEYSTORE_PASSWORD" newzuku
make "$work/old" android androiddebugkey
KEYSTORE=$(base64 -w0 "$work/new"); export KEYSTORE
DEVELOPMENT_KEYSTORE=$(base64 -w0 "$work/old"); export DEVELOPMENT_KEYSTORE
own=$(keytool -list -v -keystore "$work/new" -storepass "$KEYSTORE_PASSWORD" | sed -n 's/.*SHA256: //p' | head -n 1 | tr -d ':' | tr 'A-F' 'a-f')
cp -r apk "$work/apk"; cd "$work"

try() { # WHAT, the exit code it has to have, and what is different this time
  local what=$1 wanted=$2 code=0; shift 2
  rm -rf signed handover
  env "$@" bash "$here/sign-release.sh" >log 2>&1 || code=$?
  if [ "$code" != "$wanted" ]; then echo "FAILED: $what (exit code $code)"; cat log; exit 1; fi
  echo "ok: $what"
}
try 'signs a release' 0 CERTIFICATE="$own" GITHUB_REF_NAME="v$version"
[ -s "signed/Newzuku-$version.apk" ] && [ -s "handover/Newzuku-$version-handover.apk" ]
signer=$(ls -d "$ANDROID_HOME"/build-tools/*/apksigner | sort -V | tail -n 1)
"$signer" verify --min-sdk-version 28 --print-certs "handover/Newzuku-$version-handover.apk" | grep -q "$own" ||
  { echo 'FAILED: the handover does not end at the new key'; exit 1; }
echo 'ok: the handover ends at the new key'
try 'stops at a tag for another version' 1 CERTIFICATE="$own" GITHUB_REF_NAME=v0.0.1
try 'stops without a key' 1 CERTIFICATE="$own" GITHUB_REF_NAME="v$version" KEYSTORE=
try "stops at somebody else's key" 1 CERTIFICATE="${own//[0-9]/0}" GITHUB_REF_NAME="v$version"
try 'does without a development key' 0 CERTIFICATE="$own" GITHUB_REF_NAME="v$version" DEVELOPMENT_KEYSTORE=
[ ! -e "handover/Newzuku-$version-handover.apk" ]
