set -e
B=/tmp/b; mkdir -p $B/dl $B/sdk/platforms $B/sdk/build-tools; cd $B/dl
[ -d $B/jdk ] || { curl -sSL -o jdk.tgz "https://api.adoptium.net/v3/binary/latest/17/ga/linux/aarch64/jdk/hotspot/normal/eclipse"; mkdir $B/jdk; tar xzf jdk.tgz -C $B/jdk --strip-components=1; }
[ -d $B/sdk/platforms/android-35 ] || { curl -sSL -o p.zip https://dl.google.com/android/repository/platform-35_r02.zip; rm -rf px; unzip -q p.zip -d px; mv px/* $B/sdk/platforms/android-35; }
[ -d $B/sdk/build-tools/35.0.0 ] || { curl -sSL -o bt.zip https://dl.google.com/android/repository/build-tools_r35_linux.zip; rm -rf btx; unzip -q bt.zip -d btx; mv btx/* $B/sdk/build-tools/35.0.0; }
[ -f $B/aapt2 ] || { curl -sSL -o arm.zip https://github.com/lzhiyong/android-sdk-tools/releases/download/35.0.2/android-sdk-tools-static-aarch64.zip; rm -rf armx; unzip -q arm.zip -d armx; cp $(find armx -name aapt2 -type f | head -1) $B/aapt2; chmod +x $B/aapt2; }
# replace x86 native build-tools with aarch64 ones where available
for t in aapt aapt2 zipalign aidl dexdump split-select; do f=$(find armx -name $t -type f 2>/dev/null | head -1); [ -n "$f" ] && cp "$f" $B/sdk/build-tools/35.0.0/$t && chmod +x $B/sdk/build-tools/35.0.0/$t || true; done
$B/aapt2 version
mkdir -p $B/sdk/licenses; printf "\n24333f8a63b6825ea9c5514f83c2829b004d1fee\n8933bad161af4178b1185d1a37fbf41ea5269c55\nd56f5187479451eabf01fb78af6dfcb131a6481e" > $B/sdk/licenses/android-sdk-license
export JAVA_HOME=$B/jdk PATH=$B/jdk/bin:$PATH ANDROID_HOME=$B/sdk ANDROID_SDK_ROOT=$B/sdk
rm -rf $B/src; cp -r /workspace/work/jarvis $B/src; cd $B/src/android
echo "sdk.dir=$B/sdk" > local.properties
echo "android.aapt2FromMavenOverride=$B/aapt2" >> gradle.properties
chmod +x gradlew
./gradlew --no-daemon --console=plain :core:test :app:testDebugUnitTest :app:assembleDebug 2>&1 | grep -E "^e: |error:|FAIL|BUILD|warning:.*deprecat" | head -80
ls -la app/build/outputs/apk/debug/
cp app/build/outputs/apk/debug/*.apk /workspace/work/Jarvis-v2.1-debug.apk
