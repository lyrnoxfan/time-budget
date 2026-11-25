#!/usr/bin/env bash
set -euo pipefail
[[ ${CI:-} == true && ${GITHUB_ACTIONS:-} == true ]]
root=$(pwd)
out=${1:?temporary directory required}
mkdir -p "$out"
chmod 700 "$out"
openssl req -x509 -newkey rsa:2048 -nodes -days 1 -subj '/CN=Time Budget disposable local CI CA' \
  -addext 'basicConstraints=critical,CA:TRUE' -addext 'keyUsage=critical,keyCertSign,cRLSign' \
  -keyout "$out/ca.key" -out "$out/ca.pem" >/dev/null 2>&1
openssl req -new -newkey rsa:2048 -nodes -subj '/CN=127.0.0.1' \
  -keyout "$out/server.key" -out "$out/server.csr" >/dev/null 2>&1
printf 'basicConstraints=critical,CA:FALSE\nextendedKeyUsage=serverAuth\nsubjectAltName=IP:127.0.0.1\n' > "$out/server.ext"
openssl x509 -req -in "$out/server.csr" -CA "$out/ca.pem" -CAkey "$out/ca.key" -CAcreateserial \
  -days 1 -extfile "$out/server.ext" -out "$out/server.pem" >/dev/null 2>&1
# Keep the normal Debug APK; create/provision the lab variant from a temporary project snapshot.
git archive HEAD android | tar -x -C "$out"
cd "$out/android"
p=app/src/debug
mkdir -p "$p/res/raw" "$p/res/xml" "$p/java/dev/screentime"
cp "$out/ca.pem" "$p/res/raw/local_ci_ca.pem"
cp "$root/android/scripts/ci/RestSyncProbe.kt" "$p/java/dev/screentime/"
cat > "$p/AndroidManifest.xml" <<'XML'
<manifest xmlns:android="http://schemas.android.com/apk/res/android">
    <application android:networkSecurityConfig="@xml/local_ci_trust" />
    <instrumentation android:name="dev.screentime.RestSyncProbe" android:targetPackage="dev.screentime" />
</manifest>
XML
cat > "$p/res/xml/local_ci_trust.xml" <<'XML'
<network-security-config>
    <base-config cleartextTrafficPermitted="false">
        <trust-anchors><certificates src="@raw/local_ci_ca" /></trust-anchors>
    </base-config>
</network-security-config>
XML
./gradlew :app:assembleDebug
