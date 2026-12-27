#!/bin/bash
# Signs the one APK in apk/ and puts it in signed/. For release.yml, which gives it the keys and the
# CERTIFICATE they have to have. With a DEVELOPMENT_KEYSTORE it also makes handover/, see below.
set -euo pipefail
umask 077
if [ -z "$KEYSTORE" ]; then
  echo "::error::The signing key is not here yet. Run tools/set-signing-key.ps1 on the computer that has it."
  exit 1
fi
tools=$(ls -d "$ANDROID_HOME"/build-tools/* | sort -V | tail -n 1)
keys=$(mktemp -d); trap 'rm -rf "$keys"' EXIT
printf %s "$KEYSTORE" | base64 -d > "$keys/newzuku"

apk=$(ls apk/*.apk); [ "$(wc -l <<< "$apk")" = 1 ]
version=$("$tools/aapt2" dump badging "$apk" | sed -n "s/^package:.* versionName='\([^']*\)'.*/\1/p")
if [ "$GITHUB_REF_TYPE" = tag ] && [ "$GITHUB_REF_NAME" != "v$version" ]; then
  echo "::error::The tag is $GITHUB_REF_NAME and the app says it is $version. Change build.gradle or the tag."
  exit 1
fi

mkdir -p signed handover
new=(--ks "$keys/newzuku" --ks-pass env:KEYSTORE_PASSWORD --ks-key-alias "$KEY_ALIAS" --key-pass env:KEY_PASSWORD)
"$tools/apksigner" sign "${new[@]}" --out "signed/Newzuku-$version.apk" "$apk"
rm -f signed/*.idsig
"$tools/apksigner" verify --print-certs "signed/Newzuku-$version.apk" | tee certs
if [ "$(grep -c 'certificate SHA-256 digest' certs)" != 1 ] || ! grep -q "$CERTIFICATE" certs; then
  echo "::error::This is not the key Newzuku is signed with. Nothing was published."
  exit 1
fi
echo "VERSION=$version" >> "$GITHUB_ENV"

# A phone with a build from the development computer has that computer's key on it. This one
# is signed by both, which is Android's way of handing over from one key to the next.
if [ -n "$DEVELOPMENT_KEYSTORE" ]; then
  printf %s "$DEVELOPMENT_KEYSTORE" | base64 -d > "$keys/development"
  old=(--ks "$keys/development" --ks-pass pass:android --ks-key-alias androiddebugkey --key-pass pass:android)
  "$tools/apksigner" rotate --out "$keys/lineage" --old-signer "${old[@]}" --new-signer "${new[@]}"
  "$tools/apksigner" sign --lineage "$keys/lineage" --rotation-min-sdk-version 28 "${old[@]}" --next-signer "${new[@]}" \
    --out "handover/Newzuku-$version-handover.apk" "$apk"
  rm -f handover/*.idsig
fi
