# Pengembangan, CI, dan Release

## Struktur repository

```text
.
├── app/
│   ├── build.gradle
│   └── src/main/
│       ├── AndroidManifest.xml
│       ├── assets/              # rootfs dan runtime yang dibundel
│       ├── java/com/paynux/     # aplikasi, terminal, setup, bridge
│       └── res/                 # ikon, string, dan style
├── docs/                        # dokumentasi pengguna lanjutan/kontributor
├── tools/                       # test JVM dan skrip pendukung
├── .github/workflows/
│   ├── ci.yml                   # test + APK debug
│   ├── release.yml              # APK release bertag
│   └── signing-audit.yml        # audit keystore manual
├── build.gradle                 # plugin Android saja
├── settings.gradle
├── README.md
├── CONTRIBUTING.md
└── CHANGELOG.md
```

Konfigurasi modul aplikasi berada di `app/build.gradle`. File `build.gradle`
di root hanya mendeklarasikan plugin Android dan tidak boleh diganti dengan
konfigurasi modul.

## Build lokal

Kebutuhan:

- JDK 17
- Android SDK platform 36
- Android build-tools 36.0.0

```bash
export ANDROID_HOME="$HOME/Android/Sdk"

./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"
```

APK debug berada di:

```text
app/build/outputs/apk/debug/
```

`gradle.properties` masih berisi path `aapt2` absolut dari lingkungan build
lama. Override command line di atas membuat build lokal dan CI tidak bergantung
pada path tersebut. Jangan commit path absolut dari mesin sendiri.

## Test

Test JVM di `tools/` tidak membutuhkan emulator:

```bash
bash tools/android-paths-tests/run-android-paths-tests.sh
bash tools/notify-tests/run-notify-tests.sh
bash tools/setup-tests/run-tests.sh
bash tools/shm-tests/run-shm-tests.sh
bash tools/terminal-tests/run-terminal-tests.sh
bash tools/ui-tests/run-ui-tests.sh
```

Test tersebut mencakup antara lain parser konfigurasi toolbar, emulator
terminal, paste formatter, downloader, ekstraksi rootfs, setup manager,
offline installer, fake `/proc`, shared-memory directory, dan helper UI.

Belum ada instrumented/UI test Android yang terintegrasi ke Gradle. Perubahan
UI dan lifecycle tetap perlu diuji manual di perangkat ARM64.

## CI GitHub Actions

Workflow `.github/workflows/ci.yml` berjalan pada:

- pull request;
- push ke `main`;
- pemicuan manual (`workflow_dispatch`).

CI menjalankan:

1. seluruh test JVM di `tools/`;
2. build APK debug;
3. upload APK debug sebagai artifact workflow.

CI tidak menandatangani APK dengan keystore release dan tidak menerbitkan
GitHub Release.

## Release GitHub Actions

Workflow `.github/workflows/release.yml` berjalan saat tag `v*` di-push.
Workflow itu:

1. menyiapkan JDK 17 dan Android SDK 36;
2. menjalankan `:app:assembleRelease`;
3. menandatangani APK dengan keystore dari GitHub Secrets;
4. memverifikasi tanda tangan dengan `apksigner`;
5. menghitung SHA-256 APK;
6. menerbitkan APK ke GitHub Release untuk tag tersebut.

Sebelum membuat tag release:

- naikkan `versionCode` dan `versionName` di `app/build.gradle`;
- perbarui `CHANGELOG.md`;
- pastikan CI hijau;
- uji APK debug/release candidate di perangkat ARM64;
- pastikan perubahan rootfs/native binary sudah terdokumentasi;
- jangan membuat tag dari commit yang belum siap dirilis.

Contoh alur tag:

```bash
git tag v0.4.7
git push origin v0.4.7
```

Ganti nomor versi sesuai rilis yang benar-benar dibuat.

## Signing

Keystore release dan password-nya hanya boleh berada di GitHub Secrets atau
penyimpanan rahasia owner. Jangan commit:

- file `.jks` atau `.keystore`;
- password keystore/key;
- token GitHub;
- file konfigurasi signing lokal.

Workflow `signing-audit.yml` hanya dipicu manual dan dipakai untuk memeriksa
metadata keystore release tanpa menerbitkan APK.

## Catatan build yang diketahui

- `targetSdk` masih 28 karena bind `/sdcard` legacy.
- Release workflow masih melewati `lintVitalRelease` dengan
  `-x lintVitalRelease`.
- Rootfs dan beberapa binary runtime dibundel di APK, sehingga ukuran APK dan
  provenance binary perlu diperhatikan pada setiap perubahan asset.
- Native library saat ini hanya untuk `arm64-v8a`.
