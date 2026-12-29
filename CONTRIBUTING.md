# Panduan Kontribusi PayNux

Terima kasih sudah membantu PayNux. Dokumen ini menjelaskan cara menyiapkan
lingkungan build, menjalankan test, dan mengajukan perubahan tanpa merusak
bagian terminal/setup yang sensitif.

## Sebelum mulai

- Baca [README.md](README.md) dan [docs/architecture.md](docs/architecture.md).
- Untuk perubahan besar, buka issue atau draft pull request lebih dulu agar
  arahnya jelas.
- Jangan menaruh token, keystore, password, API key, atau data pribadi di
  commit, issue, log, dan screenshot.

## Lingkungan build

Kebutuhan:

- JDK 17
- Android SDK platform 36
- Android build-tools 36.0.0
- Perangkat atau emulator ARM64 untuk uji runtime. Emulator x86_64 tidak
  mewakili native library PayNux saat ini.

Build debug:

```bash
./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"
```

`gradle.properties` saat ini masih berisi path `aapt2` absolut dari lingkungan
lama. Gunakan override di command line seperti contoh di atas; jangan commit
path absolut dari mesinmu.

## Test

Test JVM yang tidak membutuhkan Android SDK berada di `tools/`:

```bash
bash tools/android-paths-tests/run-android-paths-tests.sh
bash tools/notify-tests/run-notify-tests.sh
bash tools/setup-tests/run-tests.sh
bash tools/shm-tests/run-shm-tests.sh
bash tools/terminal-tests/run-terminal-tests.sh
bash tools/ui-tests/run-ui-tests.sh
```

CI menjalankan test tersebut dan build APK debug. Bila perubahan menyentuh UI,
terminal, setup, bridge, atau lifecycle sesi, sertakan juga hasil uji manual di
perangkat ARM64 pada deskripsi pull request. Tulis dengan jujur bagian yang
belum diuji.

## Aturan perubahan

### Terminal dan sesi

Perubahan pada seleksi teks, copy/paste, input keyboard, scroll, PTY, dan
lifecycle sesi mudah menimbulkan regresi yang sulit terlihat dari build saja.
Untuk area ini:

- buat perubahan sekecil mungkin;
- jelaskan perilaku sebelum dan sesudah;
- uji sesi baru, pindah sesi, tutup sesi, rotasi, keyboard tampil/sembunyi,
  aplikasi ke latar belakang, dan kembali dari recents;
- jangan mengubah state sesi dari level proses menjadi level Activity tanpa
  alasan dan pengujian khusus.

### Native library dan rootfs

- Jangan mengganti atau membangun ulang binary native yang dibundel tanpa
  menyertakan sumber, cara build, checksum, dan alasan perubahan.
- Jangan mengubah versi, nama file, URL, atau SHA-256 rootfs secara terpisah.
  Keempatnya harus konsisten dan diverifikasi dengan
  `tools/verify-rootfs.sh`.
- Jangan menambahkan binary baru tanpa provenance dan lisensi yang jelas.

### Keamanan dan izin

- Perlakukan kode guest sebagai kode yang dapat membaca token bridge dan,
  bila izin diberikan, `/sdcard`.
- Perubahan bridge, izin Android, installer APK, storage, dan keep-alive
  harus menjelaskan dampak keamanannya di pull request.
- Jangan memperluas akses guest hanya demi kenyamanan tanpa kontrol pengguna
  yang jelas.

### UI dan teks

- UI aplikasi saat ini berbahasa Inggris; dokumentasi repository berbahasa
  Indonesia.
- String UI baru sebaiknya masuk `res/values/strings.xml`, bukan ditulis
  langsung di Java.
- Target sentuh utama minimal sekitar 44dp.
- Warna UI memakai `Palette.java`; oranye adalah aksen utama, merah hanya
  untuk error/destruktif.
- Monospace dipakai untuk terminal dan log. Menu, dialog, drawer, dan setup
  memakai font sans.

## Commit dan pull request

Gunakan pesan commit yang menjelaskan maksud perubahan, misalnya:

```text
ui: make session tabs readable
docs: add architecture and development guides
fix: preserve terminal scroll position on resize
```

Deskripsi pull request sebaiknya berisi:

1. ringkasan perubahan;
2. alasan perubahan;
3. file/area yang disentuh;
4. test otomatis yang dijalankan;
5. uji manual di perangkat, termasuk yang belum diuji;
6. screenshot atau rekaman untuk perubahan UI;
7. dampak keamanan/izin bila ada.

Jangan mencampur refactor besar, perubahan perilaku, dan perubahan dokumen
yang tidak berkaitan dalam satu pull request bila dapat dipisah dengan wajar.

## Melaporkan bug

Sertakan:

- versi PayNux;
- model perangkat dan versi Android;
- langkah reproduksi;
- hasil yang diharapkan dan hasil sebenarnya;
- log yang relevan setelah menghapus token/data pribadi;
- apakah bug terjadi setelah setup online, setup offline, atau update aplikasi.

Jangan melampirkan isi `~/.paynux/bridge`, keystore, atau file konfigurasi
yang berisi rahasia.
