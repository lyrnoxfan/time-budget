#!/usr/bin/env bash
# A no-permission, non-system launcher target, built only on the disposable CI runner.
set -euo pipefail
out=$(realpath -m "${1:?fixture output directory required}")
pkg=${2:-dev.screentime.fixture}
[[ $pkg == dev.screentime.fixture || $pkg == dev.screentime.quotafixture ]]
pkg_dir=${pkg//./\/}
sdk=${ANDROID_HOME:?}
bt="$sdk/build-tools/35.0.0"
jar="$sdk/platforms/android-35/android.jar"
mkdir -p "$out/classes" "$out/dex"
cat > "$out/AndroidManifest.xml" <<XML
<manifest xmlns:android="http://schemas.android.com/apk/res/android" package="$pkg">
 <uses-sdk android:minSdkVersion="29" android:targetSdkVersion="35"/>
 <application android:label="Time budget test fixture"><activity android:name=".FixtureActivity" android:exported="true"><intent-filter><action android:name="android.intent.action.MAIN"/><category android:name="android.intent.category.LAUNCHER"/></intent-filter></activity></application>
</manifest>
XML
cat > "$out/FixtureActivity.java" <<JAVA
package $pkg;
public final class FixtureActivity extends android.app.Activity {
 @Override public void onCreate(android.os.Bundle state) {
  super.onCreate(state);
  android.widget.TextView view = new android.widget.TextView(this);
  view.setText("Time budget foreground fixture"); setContentView(view);
 }
}
JAVA
javac --release 8 -cp "$jar" -d "$out/classes" "$out/FixtureActivity.java"
"$bt/d8" --lib "$jar" --min-api 29 --output "$out/dex" "$out/classes/$pkg_dir/FixtureActivity.class"
"$bt/aapt" package -f -M "$out/AndroidManifest.xml" -I "$jar" -F "$out/base.apk"
(cd "$out/dex" && "$bt/aapt" add "$out/base.apk" classes.dex)
"$bt/zipalign" -f 4 "$out/base.apk" "$out/aligned.apk"
keytool -genkeypair -keystore "$out/fixture.jks" -storepass android -keypass android -alias fixture -dname 'CN=Disposable Test Fixture' -keyalg RSA -validity 30 >/dev/null 2>&1
"$bt/apksigner" sign --ks "$out/fixture.jks" --ks-pass pass:android --out "$out/fixture.apk" "$out/aligned.apk"
