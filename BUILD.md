# Build LarasTTS

Proyek Android (Kotlin + Jetpack Compose). Butuh **JDK 17** dan **Android SDK 35**
(platform 35 + build-tools 35.0.0). Gradle wrapper sudah disertakan.

Engine suara sudah dalam bentuk biner di `app/src/main/jniLibs/arm64-v8a/`
(`liblaras.so`, `libonnxruntime.so`), jadi build aplikasi tidak butuh Rust/NDK.

## Android Studio

1. **File → Open** folder ini, tunggu Gradle sync.
2. Pastikan SDK 35 terpasang.
3. **Run ▶**.

## Baris perintah

```bash
export JAVA_HOME=/path/ke/jdk-17
export ANDROID_HOME=/path/ke/android-sdk

./gradlew assembleDebug
# app/build/outputs/apk/debug/app-debug.apk

./gradlew installDebug     # kalau ada adb
```

Build pertama mengunduh dependency (butuh internet). Di HP dengan RAM terbatas,
`gradle.properties` sudah disetel `-Xmx1536m`. Kalau masih kehabisan memori:

```bash
CARGO_BUILD_JOBS=2 ./gradlew assembleRelease --no-daemon
```

## Build rilis

Keystore asli **tidak** disertakan. Buat sendiri:

```bash
keytool -genkeypair -v -keystore release.jks -alias laras \
  -keyalg RSA -keysize 4096 -validity 10000

cp keystore.properties.example keystore.properties
# isi storePassword / keyPassword

./gradlew assembleRelease
# app/build/outputs/apk/release/app-release.apk
```

Kalau `keystore.properties` tidak ada, `assembleRelease` tetap jalan tetapi APK
tidak bertanda tangan (tidak bisa dipasang).

`keystore.properties`, `*.jks`, dan `*.keystore` sudah masuk `.gitignore` —
**jangan pernah** di-commit.

## Catatan Termux (ARM64)

Plugin Android hanya menyediakan `aapt2` x86-64, jadi di Termux butuh
`qemu-user-static` dan wrapper:

```bash
mkdir -p $ANDROID_HOME/tools-arm/aapt2b
JAR=$(find ~/.gradle/caches/modules-2 -name 'aapt2-*-linux.jar' | head -1)
cd /tmp && rm -rf apx && mkdir apx && cd apx && unzip -o "$JAR"
cp aapt2 $ANDROID_HOME/tools-arm/aapt2b/aapt2.real
chmod +x $ANDROID_HOME/tools-arm/aapt2b/aapt2.real

printf '#!/bin/sh\nexec /usr/bin/qemu-x86_64 -cpu max %s/tools-arm/aapt2b/aapt2.real "$@"\n' "$ANDROID_HOME" \
  > $ANDROID_HOME/tools-arm/aapt2b/aapt2
chmod +x $ANDROID_HOME/tools-arm/aapt2b/aapt2

echo "android.aapt2FromMavenOverride=$ANDROID_HOME/tools-arm/aapt2b/aapt2" \
  >> ~/.gradle/gradle.properties
```

Override sengaja ditaruh di `~/.gradle/gradle.properties`, bukan di proyek,
supaya repo tetap bersih dan bisa dibuild normal di PC/Android Studio.
