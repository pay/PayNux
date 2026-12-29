# Arsitektur dan Keamanan PayNux

Dokumen ini menjelaskan model runtime PayNux dan batas keamanan yang perlu
dipahami pengguna serta kontributor.

## Ringkasan runtime

```text
Android
└── PayNux (UID aplikasi)
    ├── Terminal UI + emulator ANSI/VT
    ├── PTY native
    ├── KeepAliveService
    ├── BridgeServer di 127.0.0.1
    └── PRoot
        └── Ubuntu 24.04 ARM64 (fake root)
            ├── /root  -> home privat PayNux
            ├── /sdcard -> penyimpanan bersama, bila diizinkan
            └── paynux-setup / paynux-notify / paynux-open / paynux-install
```

PayNux **tidak** memasang kernel Linux lain, tidak membutuhkan root Android,
dan tidak mengubah bootloader. Ubuntu berjalan sebagai proses Android biasa
melalui PRoot. User `root` dan UID 0 di guest adalah fake root: dari sisi
Android, proses tetap berjalan dengan UID aplikasi PayNux dan tetap tunduk
pada kernel, SELinux, serta izin Android.

PRoot berguna untuk kompatibilitas lingkungan Linux, tetapi **bukan sandbox
keamanan penuh**. Jangan menjalankan kode guest yang tidak tepercaya dengan
anggapan bahwa kode itu terisolasi seperti mesin virtual.

## Komponen utama

### Terminal dan sesi

- `MainActivity` membangun UI terminal, header, tab sesi, drawer, extra-keys,
  dialog, dan layar setup.
- State sesi disimpan di level proses, bukan hanya Activity, agar shell tidak
  langsung mati saat Activity dibuat ulang atau aplikasi digeser dari recents
  selama proses dan foreground service masih hidup.
- Maksimal 8 sesi terminal.
- `TerminalEmulator` menangani grid terminal dan urutan ANSI/VT.
- `TerminalSession` dan `PtyNative` menghubungkan emulator ke proses shell
  melalui PTY native.

### Setup Ubuntu

Setup mempunyai beberapa jalur:

1. **Online**: mengunduh Ubuntu Base 24.04.5 ARM64 resmi yang versinya dipin,
   memverifikasi SHA-256, mengekstrak ke staging, lalu memindahkan rootfs ke
   lokasi akhir.
2. **Offline/bundled**: memakai rootfs terkompresi yang dibundel di APK bila
   jalur online tidak tersedia.
3. **Legacy fallback**: installer lama dipertahankan sebagai jalur terakhir.

Downloader online memakai HTTPS, mendukung resume dan retry, dan menolak
hasil yang checksum-nya tidak cocok. Ekstraksi tar menolak path absolut,
`..`, dan penulisan melalui symlink keluar folder tujuan.

Versi, nama file, URL, dan SHA-256 rootfs online berada di
`RootfsSource.java`. Keempatnya harus diubah bersama dan diverifikasi ulang
dengan `tools/verify-rootfs.sh`.

### Profil lingkungan

`ProfileScripts` menulis perintah `paynux-setup` ke guest:

- `base`: alat CLI dasar;
- `agent`: Python dan Node.js LTS di atas `base`;
- `android`: JDK, Android SDK, dan build-tools ARM64 di atas `base`;
- `all`: `agent` + `android`;
- `status`: ringkasan yang sudah terpasang.

Profil dapat mengunduh paket dari repository Ubuntu dan sumber upstream lain.
Periksa skrip dan sumber unduhannya sebelum menjalankannya di lingkungan yang
berisi data penting.

### Bridge guest ke Android

`BridgeServer` mendengarkan TCP hanya di `127.0.0.1` pada port acak. Port dan
token acak ditulis ke `~/.paynux/bridge` di home guest. Perintah yang
didukung:

| Perintah guest | Fungsi |
| --- | --- |
| `paynux-notify` | Mengirim notifikasi Android |
| `paynux-open` | Membuka URL HTTP/HTTPS |
| `xdg-open` | Membuka URL HTTP/HTTPS melalui jalur yang sama |
| `paynux-install` | Memulai instalasi APK melalui installer Android |

Token membatasi akses dari aplikasi lain yang tidak dapat membaca home privat
PayNux. Namun, proses guest yang dapat membaca `~/.paynux/bridge` dapat memakai
bridge tersebut. Saat ini belum ada toggle terpisah per fitur bridge.

Instalasi APK tetap memerlukan izin “install unknown apps” untuk PayNux dan
konfirmasi pengguna di installer Android. Membuka URL dapat langsung membuka
browser bila aplikasi sedang terlihat; bila tidak, PayNux menampilkan
notifikasi untuk membuka tautan.

### Keep-alive

`KeepAliveService` adalah foreground service dengan notifikasi persisten.
Tombol notifikasi dapat:

- mengambil/melepas wakelock CPU dan Wi-Fi;
- keluar dari PayNux dan menutup sesi.

Wakelock dapat menghabiskan baterai. Gunakan hanya saat proses latar memang
perlu tetap aktif.

## Data

Secara konsep, data PayNux terbagi menjadi:

- **Rootfs Ubuntu** di folder privat aplikasi.
- **Home guest** (`/root`) di folder privat aplikasi, terpisah dari rootfs.
- **Konfigurasi guest**, termasuk `~/.paynux-keys` dan token bridge di
  `~/.paynux/bridge`.
- **Penyimpanan bersama** yang di-bind ke `/sdcard` bila izin storage
  diberikan.

Karena home terpisah dari rootfs, mengganti rootfs tidak otomatis sama dengan
menghapus home. Sebaliknya, menghapus data aplikasi dari pengaturan Android
dapat menghapus rootfs, home, dan konfigurasi PayNux. Cadangkan file penting
sebelum menghapus data aplikasi atau memasang ulang dari sumber berbeda.

## Izin Android

Manifest saat ini meminta antara lain:

- internet;
- foreground service;
- wake lock;
- vibrate;
- request install packages;
- read/write external storage legacy.

PayNux masih memakai `targetSdk 28` agar bind `/sdcard` dengan model storage
legacy tetap bekerja. Itu adalah utang kompatibilitas dan keamanan yang
diketahui: izin storage luas, distribusi modern, dan perilaku Android baru
perlu ditangani sebelum target SDK dinaikkan.

Jangan memberikan izin storage bila guest tidak perlu mengakses file bersama.

## Batas yang diketahui

- Hanya ARM64 yang didukung oleh native library saat ini.
- Satu lingkungan Ubuntu; belum ada katalog multi-distro atau multiple
  workspace terisolasi.
- Belum ada file manager, package-manager UI, desktop/VNC bawaan, atau
  backup/restore workspace.
- Bridge belum mempunyai toggle per fitur.
- Provenance dan lisensi beberapa binary native/rootfs yang dibundel belum
  terdokumentasi lengkap di repository.
- Repository belum memiliki file lisensi resmi.

Batas di atas adalah keadaan saat dokumen ini ditulis, bukan janji roadmap.
