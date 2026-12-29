package com.paynux;

/**
 * Palet warna PayNux: satu sumber untuk seluruh UI.
 *
 * Oranye adalah satu-satunya aksen utama. Merah hanya untuk error dan aksi
 * destruktif, amber hanya untuk peringatan/status transisi, dan hijau hanya
 * untuk status berhasil. Permukaan UI memakai netral gelap agar terminal
 * tetap menjadi fokus.
 */
final class Palette {
    private Palette() {}

    // Latar berlapis (netral, tanpa semburat cokelat/biru)
    static final int BG        = 0xFF0B0B0D;
    static final int PANEL     = 0xFF151519;
    static final int ROW       = 0xFF1D1D23;
    static final int LINE      = 0xFF2B2B33;

    // Aksen dan status
    static final int RED       = 0xFFFF4A3D; // error / destruktif
    static final int RED_FILL  = 0xFFDC2626; // isi badge error (teks putih)
    static final int ORANGE    = 0xFFFF8A1F; // aksen utama, kursor, aksi
    static final int AMBER     = 0xFFFFB020; // warning / status transisi
    static final int GREEN     = 0xFF3DDC84; // status ok

    // Teks
    static final int TEXT      = 0xFFECECEE;
    static final int TEXT2     = 0xFFB4B4BC;
    static final int DIM       = 0xFF8A8A94;

    // Turunan
    static final int PRESSED   = 0x33FF8A1F; // oranye 20% saat ditekan
    static final int ROW_ACTIVE = 0xFF332416; // oranye redup di atas ROW
    static final int ACCENT_SOFT = 0xFF332416;

    // Bubble tombol & panel extra-keys
    static final int KEY         = 0xFF202027; // isi bubble
    static final int KEY_PRESSED = 0xFF35261B; // bubble ditekan
    static final int PANEL_IN    = 0xFF101014; // isi panel extra-keys
    static final int EDGE        = 0xFF2B2B33; // bingkai netral
    static final int DOT         = 0xFF6E6E78; // titik halaman tak aktif
    static final int SEG         = 0xFF34343E; // elemen tak aktif
    static final int CHIP_RED    = 0x33FF4A3D; // chip destruktif
    static final int CHIP_ORANGE = 0x33FF8A1F; // chip aksen
}
