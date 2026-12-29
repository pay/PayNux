# Changelog

Semua perubahan penting PayNux dicatat di file ini.

Formatnya mengikuti prinsip [Keep a Changelog](https://keepachangelog.com/),
dan versi aplikasi mengikuti nomor versi yang dipakai di `app/build.gradle`
serta tag release GitHub.

## [Unreleased]

### Changed

- Toolbar atas dipadatkan menjadi satu baris 48dp berisi menu, tab sesi,
  keyboard, dan overflow; aksi copy, paste, Enter, clear log, tema, dan About
  dipindah ke menu overflow agar terminal mendapat ruang vertikal lebih besar.
- Strip garis sesi diganti tab berlabel dengan titik status, nama sesi, tombol
  tutup, dan tombol sesi baru.
- Palet UI dibuat lebih netral dengan satu aksen oranye; gradasi merah-oranye
  dan bingkai cokelat-merah dihapus.
- UI non-terminal memakai font sans; terminal dan log tetap monospace.
- Extra-keys diperbesar menjadi 44dp per baris.
- Drawer dan panel sesi memakai label bersih tanpa simbol ASCII.
- Terminal dibuat full-bleed tanpa kartu/bingkai.
- Log setup dapat ditampilkan/disembunyikan dan otomatis tampil saat setup
  gagal.

### Added

- README, panduan kontribusi, indeks dokumentasi, dokumen arsitektur, dan
  dokumen pengembangan/CI/release.
- Workflow CI GitHub Actions untuk test JVM dan build APK debug pada pull
  request, push ke `main`, dan pemicuan manual.

### Notes

- Repository belum memiliki file lisensi resmi.
- Build release tetap dilakukan GitHub Actions saat tag `v*` dibuat.

## [0.4.6]

Versi yang tercatat di kode pada saat changelog ini mulai dibuat
(`versionCode 25`). Riwayat perubahan sebelum file ini ada dapat dilihat dari
commit dan GitHub Releases.
