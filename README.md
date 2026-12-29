# PayNux

PayNux adalah aplikasi Android yang menjalankan lingkungan **Ubuntu 24.04
ARM64** di dalam terminal melalui **PRoot**. PayNux tidak membutuhkan root
Android dan tidak menjalankan kernel Linux terpisah: proses Ubuntu tetap
berjalan di atas kernel Android, dengan UID aplikasi PayNux, dan “root” di
dalam guest adalah fake root dari PRoot.

> Status: proyek aktif dikembangkan. Versi di kode saat dokumen ini ditulis
> adalah **0.4.6** (`versionCode 25`).

## Fitur

- Terminal PTY native dengan emulator ANSI/VT bawaan.
- Maksimal **8 sesi** terminal.
- Tab sesi berlabel dengan status, ganti nama, dan tombol tutup.
- Extra-keys yang dapat dikonfigurasi lewat `~/.paynux-keys`.
- Setup Ubuntu online dengan rootfs resmi yang dipin dan diverifikasi
  SHA-256, plus jalur instalasi offline dari rootfs yang dibundel.
- Profil lingkungan siap pakai:
  - `paynux-setup base`
  - `paynux-setup agent`
  - `paynux-setup android`
  - `paynux-setup all`
  - `paynux-setup status`
- Jembatan guest ke Android:
  - `paynux-notify "judul" "pesan"`
  - `paynux-open https://example.com`
  - `paynux-install file.apk`
  - `xdg-open https://example.com`
- Akses penyimpanan bersama Android dari guest di `/sdcard` bila izin storage
  diberikan.
- Foreground service/keep-alive agar sesi dapat tetap hidup di latar belakang.
- Beberapa tema terminal: PayNux, Dracula, Solarized Dark, dan Gruvbox Dark.

## Kebutuhan perangkat

- Perangkat Android **ARM64** (`arm64-v8a`). PayNux saat ini tidak menyediakan
  native library untuk arsitektur lain.
- `minSdk` aplikasi adalah 23, tetapi itu bukan jaminan semua perangkat
  Android 6+ dapat menjalankan seluruh fitur dengan baik.
- Ruang kosong untuk rootfs dan paket yang dipasang di dalam Ubuntu. Setup
  online menolak mulai bila ruang bebas kurang dari 400 MB; profil `android`
  membutuhkan ruang jauh lebih besar.
- Koneksi internet untuk setup online dan pemasangan paket. Jalur rootfs
  offline tersedia sebagai fallback.

## Instalasi

1. Unduh APK dari halaman **Releases** repository ini.
2. Pasang APK di perangkat ARM64.
3. Buka PayNux dan ikuti proses setup Ubuntu.
4. Berikan izin storage hanya bila kamu memang ingin guest mengakses
   `/sdcard`.

Release APK dibangun dan ditandatangani oleh GitHub Actions saat tag versi
`v*` dibuat. Lihat [docs/development.md](docs/development.md) untuk detail
build dan release.

## Mulai memakai Ubuntu

Setelah setup selesai, kamu masuk sebagai user `root` di dalam guest. Ingat,
itu **fake root**, bukan root Android.

Contoh profil:

```bash
paynux-setup base
paynux-setup agent
paynux-setup android
paynux-setup status
```

Ringkasan profil:

| Profil | Isi utama |
| --- | --- |
| `base` | Git, curl, wget, ripgrep, jq, tmux, OpenSSH client, dan alat dasar lain |
| `agent` | `base` + Python, pip, venv, pipx, dan Node.js LTS |
| `android` | `base` + JDK, Android SDK, build-tools ARM64, dan konfigurasi Gradle |
| `all` | `agent` + `android` |

## Extra-keys

Konfigurasi extra-keys berada di `~/.paynux-keys` di dalam guest dan memakai
sintaks yang mirip `extra-keys` Termux:

```text
extra-keys = [['ESC','DRAWER','HOME','UP','END','PGUP'], \
              ['TAB','CTRL','ALT','LEFT','DOWN','RIGHT','PGDN']]
```

`DRAWER` adalah alias untuk tombol sesi/drawer. Setelah mengubah file,
buka ulang aplikasi. Hapus file tersebut untuk kembali ke konfigurasi bawaan.

## Data dan izin

- Home guest (`/root`) disimpan di folder privat aplikasi, terpisah dari
  rootfs Ubuntu.
- Rootfs Ubuntu disimpan di folder privat aplikasi.
- `/sdcard` hanya di-bind bila izin storage diberikan. Program di dalam guest
  yang dapat membaca `/sdcard` berpotensi membaca file bersama yang dapat
  diakses aplikasi.
- Jembatan guest hanya mendengarkan di `127.0.0.1` dan memakai token acak.
  Token ditulis ke `~/.paynux/bridge` di home guest, jadi proses guest yang
  dapat membaca file itu dapat meminta notifikasi, membuka URL HTTP(S), atau
  memulai instalasi APK. Instalasi APK tetap melewati konfirmasi Android.
- Jangan menjalankan skrip guest yang tidak tepercaya hanya karena ia berjalan
  di PRoot. PRoot bukan sandbox keamanan penuh.

Detail arsitektur dan batas keamanannya ada di
[docs/architecture.md](docs/architecture.md).

## Build dari sumber

Kebutuhan:

- JDK 17
- Android SDK platform 36
- Android build-tools 36.0.0

Build debug:

```bash
./gradlew :app:assembleDebug \
  -Pandroid.aapt2FromMavenOverride="$ANDROID_HOME/build-tools/36.0.0/aapt2"
```

Override `aapt2` diperlukan saat ini karena `gradle.properties` masih berisi
path absolut dari lingkungan build lama. Jangan mengubah path itu menjadi
path mesinmu lalu meng-commit-nya.

CI GitHub Actions menjalankan test JVM di `tools/` dan build APK debug untuk
pull request, push ke `main`, dan pemicuan manual. Release tetap dibangun oleh
workflow terpisah saat tag `v*` dibuat.

## Dokumentasi

- [Indeks dokumentasi](docs/README.md)
- [Arsitektur dan keamanan](docs/architecture.md)
- [Pengembangan, CI, dan release](docs/development.md)
- [Panduan kontribusi](CONTRIBUTING.md)
- [Changelog](CHANGELOG.md)

## Lisensi

Repository ini **belum memiliki file lisensi**. Jangan mengasumsikan izin
untuk menyalin, mengubah, atau mendistribusikan ulang kode dan binary di repo
ini sampai owner menambahkan lisensi resmi. Komponen pihak ketiga yang
dibundel tetap tunduk pada lisensi masing-masing.
