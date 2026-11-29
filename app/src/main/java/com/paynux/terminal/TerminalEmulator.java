package com.paynux.terminal;

import java.nio.ByteBuffer;
import java.text.Normalizer;
import java.nio.CharBuffer;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;

/**
 * Terminal emulator engine: parses ANSI/VT escape sequences into a
 * cell grid (screen) plus scrollback lines. Pure Java (no Android
 * imports) so the parsing logic can be unit-tested on a desktop JVM.
 *
 * Supported: SGR (16/256/truecolor, bold, dim, italic, underline,
 * reverse), cursor movement, CUU/CUD/CUF/CUB/CUP/CHA/VPA, EL, ED,
 * IL/DL/DCH/ICH/ECH, SU/SD, DECSTBM scroll regions, DECSC/DECRC,
 * alt screen (?1049), cursor visibility (?25), autowrap (?7),
 * bracketed paste (?2004), OSC title, DCS/APC/PM strings, tab stops,
 * UTF-8 (wide chars approximated), bell.
 */
public final class TerminalEmulator {

    public static final int ATTR_BOLD = 1;
    public static final int ATTR_DIM = 2;
    public static final int ATTR_ITALIC = 4;
    public static final int ATTR_UNDERLINE = 8;
    public static final int ATTR_REVERSE = 16;

    /** fg/bg sentinel: use the terminal default color. */
    public static final int DEFAULT_COLOR = -1;

    public static final int MAX_SCROLLBACK = 4000;

    /** One row of styled cells. text.length == fg.length == bg.length == attrs.length. */
    public static final class Line {
        public final char[] text;
        public final int[] fg;
        public final int[] bg;
        public final int[] attrs;

        public Line(int cols) {
            text = new char[cols];
            fg = new int[cols];
            bg = new int[cols];
            attrs = new int[cols];
            for (int i = 0; i < cols; i++) {
                text[i] = ' ';
                fg[i] = DEFAULT_COLOR;
                bg[i] = DEFAULT_COLOR;
            }
        }

        Line(int cols, char[] t, int[] f, int[] b, int[] a) {
            text = t; fg = f; bg = b; attrs = a;
        }

        /** Sel i adalah lanjutan karakter lebar: 0, U+FE0F, atau separuh surrogate kedua. */
        boolean isContinuation(int i) {
            char c = text[i];
            if (c == 0 || c == 0xFE0F) return true;
            return i > 0 && Character.isLowSurrogate(c) && Character.isHighSurrogate(text[i - 1]);
        }

        /** Sebelum menimpa sel col: jangan tinggalkan separuh karakter lebar. */
        private void resetCell(int i) {
            if (i < 0 || i >= text.length) return;
            text[i] = ' ';
            fg[i] = DEFAULT_COLOR;
            bg[i] = DEFAULT_COLOR;
            attrs[i] = 0;
        }

        void breakWide(int col) {
            if (col < 0 || col >= text.length) return;
            if (isContinuation(col)) {
                resetCell(col);
                if (col > 0) resetCell(col - 1);
            } else if (col + 1 < text.length && isContinuation(col + 1)) {
                resetCell(col + 1);
            }
        }

        void clear(int from, int to) {
            if (from < 0) from = 0;
            if (to >= text.length) to = text.length - 1;
            if (from > to) return;
            if (from > 0 && isContinuation(from)) resetCell(from - 1);
            if (to + 1 < text.length && isContinuation(to + 1)) resetCell(to + 1);
            for (int i = from; i <= to; i++) resetCell(i);
        }

        void copyFrom(Line o) {
            System.arraycopy(o.text, 0, text, 0, Math.min(text.length, o.text.length));
            System.arraycopy(o.fg, 0, fg, 0, Math.min(fg.length, o.fg.length));
            System.arraycopy(o.bg, 0, bg, 0, Math.min(bg.length, o.bg.length));
            System.arraycopy(o.attrs, 0, attrs, 0, Math.min(attrs.length, o.attrs.length));
        }
    }

    public interface Listener {
        void onScreenChanged();
        void onScrollbackChanged();
        void onBell();
        /** Data the emulator wants sent back to the terminal (DSR/DA answers). */
        void onResponse(String data);
    }

    /** Optional: called when the shell reports that a long command finished (OSC 777 paynux-done). */
    public interface CommandListener {
        void onCommandDone(int exit, long seconds, String cmd);
        /** Shell mulai (true) / selesai (false) menjalankan perintah; dasar wakelock otomatis. */
        void onBusy(boolean busy);
        /** Program menyalin teks ke clipboard lewat OSC 52 (permintaan baca "?" tidak didukung). */
        void onClipboard(String text);
    }

    private volatile CommandListener commandListener;

    public void setCommandListener(CommandListener l) { commandListener = l; }

    private final Listener listener;
    private final CharsetDecoder decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPLACE)
            .onUnmappableCharacter(CodingErrorAction.REPLACE);
    private byte[] pending = new byte[4];
    private int pendingBytes = 0;

    private Line[] screen;
    private final ArrayDeque<Line> scrollback = new ArrayDeque<>();
    private long scrollTotal = 0;   // jumlah baris yang pernah masuk scrollback
    private Line[] altScreen;
    private boolean altActive = false;
    private int savedCurRow = -1;   // posisi kursor sebelum masuk alt screen (?1049)
    private int savedCurCol = 0;

    private int rows, cols;
    private int curRow = 0, curCol = 0;
    private int savedRow = 0, savedCol = 0, savedAttrs = 0;
    private int savedFg = DEFAULT_COLOR, savedBg = DEFAULT_COLOR;
    private int curFg = DEFAULT_COLOR, curBg = DEFAULT_COLOR, curAttrs = 0;
    private int scrollTop = 0, scrollBottom = 0; // inclusive
    private boolean wrapPending = false;
    private boolean cursorVisible = true;
    private boolean autowrap = true;
    private boolean dirty = false;
    private boolean scrollDirty = false;

    // parser state
    private static final int ST_GROUND = 0, ST_ESC = 1, ST_CSI = 2,
            ST_OSC = 3, ST_STR = 4, ST_CHARSET = 5;
    private int state = ST_GROUND;
    private final int[] params = new int[32];
    private final boolean[] paramColon = new boolean[32];
    private int nParams;
    private boolean privateMode;
    private int csiInter;   // last CSI intermediate byte (0x20-0x2F), 0 if none
    private boolean bracketedPaste;   // ?2004: the app wants pastes wrapped in ESC[200~ ... ESC[201~
    private boolean mouseTrack = false;      // ?1000 tombol
    private boolean mouseDrag = false;       // ?1002 tombol+drag
    private boolean mouseAny = false;        // ?1003 semua gerakan
    private boolean mouseSgr = false;        // ?1006 format SGR
    private int strKind; // for OSC/STR termination distinction
    private StringBuilder osc = new StringBuilder();

    private int[] tabStops;

    public TerminalEmulator(int rows, int cols, Listener listener) {
        this.listener = listener;
        this.rows = Math.max(rows, 2);
        this.cols = Math.max(cols, 4);
        screen = new Line[this.rows];
        for (int i = 0; i < this.rows; i++) screen[i] = new Line(this.cols);
        scrollBottom = this.rows - 1;
        tabStops = new int[this.cols];
        resetTabs();
    }

    private void resetTabs() {
        for (int i = 8; i < tabStops.length; i += 8) tabStops[i] = 1;
    }

    public int getRows() { return rows; }
    public int getCols() { return cols; }
    public boolean isAltScreen() { return altActive; }

    /** Aplikasi meminta laporan mouse? (1000/1002/1003) */
    public synchronized boolean isMouseTracking() {
        return mouseTrack || mouseDrag || mouseAny;
    }

    /** Format laporan mouse SGR (1006) atau X10 biasa? */
    public synchronized boolean isMouseSgr() { return mouseSgr; }

    /** True while the running app has enabled bracketed paste (CSI ? 2004 h). */
    public synchronized boolean isBracketedPaste() { return bracketedPaste; }

    /**
     * Laporan mouse ke aplikasi.
     * @param button 0=kiri 1=tengah 2=kanan, +32 = gerakan (drag)
     * @param press true = ditekan, false = dilepas
     */
    public static String mouseReport(boolean sgr, int button, int col, int row,
                                     boolean press) {
        if (sgr) {
            return "\u001b[<" + button + ";" + (col + 1) + ";" + (row + 1)
                    + (press ? "M" : "m");
        }
        int cb = press ? button : 3;            // X10: 3 = release
        return "\u001b[M" + (char) (32 + cb) + (char) (32 + col) + (char) (32 + row);
    }
    public synchronized int getScrollbackSize() { return scrollback.size(); }

    /** Nomor global baris terakhir + 1 (monotonik, tidak pernah mundur). */
    public synchronized long getScrollbackTotal() { return scrollTotal; }

    /**
     * Salin seluruh scrollback dalam SATU lock. Dipakai UI thread: thread PTY
     * menambah baris terus-menerus, jadi iterasi langsung atas deque bisa
     * melempar ConcurrentModificationException (crash di syncScrollback).
     * @return nomor global baris pertama yang masih tersedia
     */
    public synchronized long snapshotScrollback(java.util.List<Line> out) {
        out.clear();
        out.addAll(scrollback);
        return scrollTotal - scrollback.size();
    }

    public synchronized Line getScrollbackLine(int i) {
        if (i < 0 || i >= scrollback.size()) return null;
        int idx = 0;
        for (Line l : scrollback) { if (idx++ == i) return l; }
        return null;
    }
    public Line getScreenLine(int r) { return (r >= 0 && r < rows) ? screen[r] : null; }

    /**
     * Buang riwayat tertua sampai tersisa `keep` baris. Dipakai saat sistem
     * menekan memori (onTrimMemory/onLowMemory) supaya proses tidak dibunuh
     * LMK. scrollTotal tidak diubah: nomor global tetap monotonik dan UI
     * membangun ulang jendelanya.
     */
    public synchronized void trimScrollback(int keep) {
        if (keep < 0) keep = 0;
        while (scrollback.size() > keep) scrollback.removeFirst();
    }
    public int getCursorRow() { return curRow; }
    public int getCursorCol() { return curCol; }
    public boolean isCursorVisible() { return cursorVisible; }

    public String getScreenPlainText() {
        StringBuilder sb = new StringBuilder(rows * (cols + 1));
        for (int r = 0; r < rows; r++) {
            char[] t = screen[r].text;
            int end = t.length;
            while (end > 0 && (t[end - 1] == ' ' || t[end - 1] == 0)) end--;
            appendPlain(sb, t, end);
            sb.append('\n');
        }
        return sb.toString();
    }

    private static void appendPlain(StringBuilder sb, char[] t, int end) {
        for (int i = 0; i < end; i++) if (t[i] != 0) sb.append(t[i]);
    }

    public String getScrollbackPlainText() {
        StringBuilder sb = new StringBuilder();
        for (Line l : scrollback) {
            int end = l.text.length;
            while (end > 0 && (l.text[end - 1] == ' ' || l.text[end - 1] == 0)) end--;
            appendPlain(sb, l.text, end);
            sb.append('\n');
        }
        return sb.toString();
    }

    /** Feed raw bytes from the terminal session. */
    public synchronized void feed(byte[] buf, int off, int len) {
        if (len <= 0) return;
        char[] chars;
        synchronized (decoder) {
            // JDK CharsetDecoder TIDAK men-buffer byte UTF-8 parsial;
            // sisa byte tetap di ByteBuffer dan harus dibawa ke feed
            // berikutnya (oleh karena itu pendingBytes di sini).
            byte[] data;
            int pend = pendingBytes;
            if (pend > 0) {
                data = new byte[pend + len];
                System.arraycopy(pending, 0, data, 0, pend);
                System.arraycopy(buf, off, data, pend, len);
                pendingBytes = 0;
            } else if (off == 0 && len == buf.length) {
                data = buf;
            } else {
                data = new byte[len];
                System.arraycopy(buf, off, data, 0, len);
            }
            ByteBuffer in = ByteBuffer.wrap(data);
            CharBuffer out = CharBuffer.allocate(data.length + 32);
            try {
                while (true) {
                    java.nio.charset.CoderResult cr = decoder.decode(in, out, false);
                    if (cr.isUnderflow() || cr.isOverflow()) break;
                    cr.throwException();
                }
            } catch (Exception e) {
                decoder.reset();
                chars = new String(data, StandardCharsets.UTF_8).toCharArray();
                feedChars(chars, 0, chars.length);
                return;
            }
            int rem = in.remaining();
            if (rem > 0 && rem <= 4) {
                if (pending.length < rem) pending = new byte[4];
                System.arraycopy(data, in.position(), pending, 0, rem);
                pendingBytes = rem;
            }
            out.flip();
            chars = new char[out.remaining()];
            out.get(chars);
        }
        feedChars(chars, 0, chars.length);
    }

    /** Feed already-decoded characters (used by tests too). */
    public synchronized void feed(String s) {
        feedChars(s.toCharArray(), 0, s.length());
    }

    private void feedChars(char[] cs, int off, int len) {
        for (int i = 0; i < len; i++) {
            char c = cs[off + i];
            switch (state) {
                case ST_GROUND:
                    handleGround(c);
                    break;
                case ST_ESC:
                    handleEsc(c);
                    break;
                case ST_CSI:
                    handleCsi(c);
                    break;
                case ST_OSC:
                    if (c == 0x07) { finishOsc(); state = ST_GROUND; }
                    else if (c == 0x1b) { state = ST_ESC; strKind = 2; } // expect '\\' terminator
                    else if (osc.length() < oscLimit()) osc.append(c);   // cap: an unterminated OSC must not grow forever
                    break;
                case ST_STR:
                    if (c == 0x1b) { state = ST_ESC; strKind = 3; }
                    else if (c == 0x07) { state = ST_GROUND; }
                    break;
                case ST_CHARSET:
                    state = ST_GROUND; // consume G0/G1 designation target
                    break;
                default:
                    state = ST_GROUND;
            }
        }
        flushDirty();
    }

    private char pendingHigh;   // separuh pertama pasangan surrogate yang menunggu pasangannya

    private void handleGround(char c) {
        if (pendingHigh != 0 && !Character.isLowSurrogate(c)) pendingHigh = 0;   // high yatim dibuang
        switch (c) {
            case '\n': case 0x0b: case 0x0c: lineFeed(); break;
            case '\r': curCol = 0; wrapPending = false; break;
            case '\b': if (curCol > 0) curCol--; wrapPending = false; break;
            case '\t': tabForward(); break;
            case 0x07: if (listener != null) listener.onBell(); break;
            case 0x1b: state = ST_ESC; strKind = 0; break;
            case 0x9b: state = ST_CSI; beginCsi(); break;
            default:
                if (c < 0x20 || c == 0x7f) break; // ignore other controls
                if (Character.isHighSurrogate(c)) { pendingHigh = c; break; }
                if (Character.isLowSurrogate(c)) {
                    if (pendingHigh != 0) {
                        int cp = Character.toCodePoint(pendingHigh, c);
                        pendingHigh = 0;
                        putCodePoint(cp);
                    }
                    break;
                }
                putCodePoint(c);
        }
    }

    private void handleEsc(char c) {
        if (strKind == 2) { // OSC ended by ST (ESC \\), or aborted by another ESC sequence
            state = ST_GROUND;
            strKind = 0;
            if (c == '\\') {
                finishOsc();
            } else {
                osc.setLength(0);   // aborted: do not leak into the next OSC
                handleGround(c);
            }
            return;
        }
        if (strKind == 3) { // string sequence terminated by ESC \
            state = ST_GROUND; strKind = 0;
            if (c != '\\') handleGround(c);
            return;
        }
        strKind = 0;
        switch (c) {
            case '[': state = ST_CSI; beginCsi(); break;
            case ']': state = ST_OSC; osc.setLength(0); break;
            case 'P': case '^': case '_': case 'X': state = ST_STR; break;
            case '(': case ')': case '*': case '+': state = ST_CHARSET; break;
            case '7': savedRow = curRow; savedCol = curCol; savedAttrs = curAttrs;
                      savedFg = curFg; savedBg = curBg; state = ST_GROUND; break;
            case '8': curRow = Math.min(savedRow, rows - 1); curCol = Math.min(savedCol, cols - 1); curAttrs = savedAttrs;
                      curFg = savedFg; curBg = savedBg; state = ST_GROUND; break;
            case 'D': lineFeed(); state = ST_GROUND; break;
            case 'E': curCol = 0; lineFeed(); state = ST_GROUND; break;
            case 'M': reverseIndex(); state = ST_GROUND; break;
            case 'c': fullReset(); state = ST_GROUND; break;
            case '=': case '>': state = ST_GROUND; break;
            default: state = ST_GROUND;
        }
        if (state != ST_ESC) markScreen();
    }

    private void finishOsc() {
        String s = osc.toString();
        if (s.startsWith("0;") || s.startsWith("2;")) {
            if (listener != null) { /* title: ignore for now */ }
        } else if (s.startsWith("777;paynux-done;")) {
            CommandListener cl = commandListener;
            com.paynux.compat.CommandDone.Event ev = com.paynux.compat.CommandDone.parse(s);
            if (cl != null && ev != null) cl.onCommandDone(ev.exit, ev.seconds, ev.cmd);
        } else if (s.startsWith("777;paynux-busy;")) {
            CommandListener cl = commandListener;
            if (cl != null) cl.onBusy(s.endsWith(";1"));
        } else if (s.startsWith("52;")) {
            handleOsc52(s);
        }
        osc.setLength(0);
    }

    /** OSC 52 membawa data base64 yang bisa besar; OSC lain tetap dibatasi 4096. */
    private int oscLimit() {
        return (osc.length() >= 3 && osc.charAt(0) == '5' && osc.charAt(1) == '2' && osc.charAt(2) == ';')
                ? 140000 : 4096;
    }

    /** ESC ] 52 ; Pc ; base64 : salin ke clipboard. Hanya menulis, tidak pernah membaca. */
    private void handleOsc52(String s) {
        int p = s.indexOf(';', 3);
        if (p < 0) return;
        String data = s.substring(p + 1);
        if (data.isEmpty() || data.equals("?")) return;
        byte[] raw = b64decode(data);
        if (raw == null || raw.length == 0 || raw.length > 65536) return;
        CommandListener cl = commandListener;
        if (cl != null) cl.onClipboard(new String(raw, StandardCharsets.UTF_8));
    }

    private static final int[] B64 = new int[256];
    static {
        java.util.Arrays.fill(B64, -1);
        String a = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
        for (int i = 0; i < a.length(); i++) B64[a.charAt(i)] = i;
        B64['-'] = 62;   // varian URL-safe
        B64['_'] = 63;
    }

    /** Dekoder base64 longgar: lewati spasi, abaikan padding, null bila ada karakter asing. */
    static byte[] b64decode(String s) {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream(s.length() * 3 / 4 + 3);
        int acc = 0, bits = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '=' || c == '\n' || c == '\r' || c == ' ' || c == '\t') continue;
            if (c >= 256 || B64[c] < 0) return null;
            acc = (acc << 6) | B64[c];
            bits += 6;
            if (bits >= 8) {
                bits -= 8;
                out.write((acc >> bits) & 0xff);
            }
        }
        return out.toByteArray();
    }

    private void beginCsi() {
        nParams = 0;
        privateMode = false;
        csiInter = 0;
        params[0] = 0;
        for (int i = 0; i < 32; i++) { params[i] = 0; paramColon[i] = false; }
    }

    private void handleCsi(char c) {
        if (c >= '0' && c <= '9') {
            if (nParams == 0) nParams = 1;
            if (nParams < params.length) {
                params[nParams - 1] = Math.min(params[nParams - 1] * 10 + (c - '0'), 65535);
            }
            return;
        }
        // Intermediate bytes (0x20-0x2F), e.g. the space in "CSI Ps SP q"
        // (DECSCUSR), "CSI ! p" (DECSTR) or "CSI ? Ps $ p" (DECRQM). They are
        // part of the sequence: stay in CSI and act on the final byte.
        if (c >= 0x20 && c <= 0x2f) {
            csiInter = c;
            return;
        }
        switch (c) {
            case ';':
                if (nParams < params.length) { nParams++; params[nParams - 1] = 0; paramColon[nParams - 1] = false; }
                return;
            case ':':
                if (nParams < params.length) { nParams++; params[nParams - 1] = 0; paramColon[nParams - 1] = true; }
                return;
            case '?': privateMode = true; return;
            case '<': case '>': case '=': return;
            default: break;
        }
        state = ST_GROUND;
        if (nParams == 0) params[0] = 0;
        executeCsi(c);
        markScreen();
    }

    private int p(int i, int def) {
        return (i < nParams && params[i] > 0) ? params[i] : def;
    }

    private void executeCsi(char fin) {
        if (csiInter != 0) return; // sequences with intermediates are not implemented: ignore
        if (privateMode) {
            switch (fin) {
                case 'h': setPrivateModes(true); break;
                case 'l': setPrivateModes(false); break;
                default: break;
            }
            return;
        }
        switch (fin) {
            case 'A': moveCursor(curRow - p(0, 1), curCol); break;
            case 'B': case 'e': moveCursor(curRow + p(0, 1), curCol); break;
            case 'C': case 'a': moveCursor(curRow, curCol + p(0, 1)); break;
            case 'D': moveCursor(curRow, curCol - p(0, 1)); break;
            case 'E': moveCursor(curRow + p(0, 1), 0); break;
            case 'F': moveCursor(curRow - p(0, 1), 0); break;
            case 'G': case '`': moveCursor(curRow, p(0, 1) - 1); break;
            case 'd': moveCursor(p(0, 1) - 1, curCol); break;
            case 'H': case 'f': moveCursor(p(0, 1) - 1, p(1, 1) - 1); break;
            case 'J': eraseDisplay(p(0, 0)); break;
            case 'K': eraseLine(p(0, 0)); break;
            case 'L': insertLines(p(0, 1)); break;
            case 'M': deleteLines(p(0, 1)); break;
            case 'P': deleteChars(p(0, 1)); break;
            case '@': insertChars(p(0, 1)); break;
            case 'X': eraseChars(p(0, 1)); break;
            case 'S': scrollUp(p(0, 1)); break;
            case 'T': scrollDown(p(0, 1)); break;
            case 'r':
                if (nParams >= 1) {
                    int t = Math.max(0, p(0, 1) - 1);
                    int b = (nParams >= 2 ? p(1, 1) : rows) - 1;
                    if (t < b && b < rows) { scrollTop = t; scrollBottom = b; curRow = 0; curCol = 0; wrapPending = false; }
                }
                break;
            case 'm': sgr(); break;
            case 'h': setAnsiModes(true); break;
            case 'l': setAnsiModes(false); break;
            case 'n':
                if (p(0, 0) == 6 && listener != null)
                    listener.onResponse("\u001b[" + (curRow + 1) + ";" + (curCol + 1) + "R");
                break;
            case 'c':
                if (listener != null) listener.onResponse("\u001b[?6c");
                break;
            case 's': savedRow = curRow; savedCol = curCol; break;
            case 'u': moveCursor(savedRow, savedCol); break;
            default: break;
        }
    }

    private void setPrivateModes(boolean on) {
        for (int i = 0; i < Math.max(nParams, 1); i++) {
            int m = params[i];
            switch (m) {
                case 25: cursorVisible = on; break;
                case 7: autowrap = on; break;
                case 1049: case 1047: case 47: setAltScreen(on, m != 1047 && m != 47); break;
                case 1000: mouseTrack = on; break;
                case 1002: mouseDrag = on; break;
                case 1003: mouseAny = on; break;
                case 1006: mouseSgr = on; break;
                case 1015: mouseSgr = on; break;   // urxvt (format SGR)
                case 2004: bracketedPaste = on; break;
                default: break; // other private modes: accepted, no-op
            }
        }
    }

    private void setAnsiModes(boolean on) {
        // insert mode (4) etc: accepted as no-op
    }

    private void setAltScreen(boolean on, boolean savePrimary) {
        if (on == altActive) return;
        if (on) {
            // ?1049 menyimpan posisi kursor layar primer; ?1047/?47 tidak.
            if (savePrimary) {
                savedCurRow = curRow;
                savedCurCol = curCol;
            }
            altScreen = screen;
            screen = new Line[rows];
            for (int i = 0; i < rows; i++) screen[i] = new Line(cols);
            if (!savePrimary) {
                // 1047/47: keep contents of primary; on exit we restore it anyway
            }
            altActive = true;
            curRow = 0; curCol = 0;
        } else {
            if (altScreen != null) screen = fitScreen(altScreen);
            altScreen = null;
            altActive = false;
            // Kembalikan kursor ke posisi sebelum nano/vim. Tanpa ini shell
            // mencetak prompt baru di baris terbawah layar (jarak kosong besar).
            if (savedCurRow >= 0) {
                curRow = savedCurRow;
                curCol = savedCurCol;
                savedCurRow = -1;
            }
            clampCursor();
        }
        scrollBottom = rows - 1;
        markScreen();
    }

    /**
     * Buffer primer yang disimpan saat masuk alt screen TIDAK ikut
     * di-resize (mis. keyboard muncul / rotasi saat vim, nano, htop
     * terbuka). Saat keluar, sesuaikan lebar & jumlah barisnya dengan
     * ukuran terminal sekarang; kelebihan baris teratas masuk scrollback.
     */
    private Line[] fitScreen(Line[] src) {
        Line[] out = new Line[rows];
        int drop = Math.max(0, src.length - rows);
        for (int r = 0; r < drop; r++) {
            scrollback.addLast(src[r]);
            scrollTotal++;
            if (scrollback.size() > MAX_SCROLLBACK) scrollback.removeFirst();
        }
        if (drop > 0) scrollDirty = true;
        for (int i = 0; i < rows; i++) {
            int si = i + drop;
            out[i] = si < src.length ? resizeLine(src[si], cols) : new Line(cols);
        }
        curRow = Math.max(0, curRow - drop);
        savedRow = Math.max(0, savedRow - drop);
        return out;
    }

    private void clampCursor() {
        curRow = Math.max(0, Math.min(curRow, rows - 1));
        curCol = Math.max(0, Math.min(curCol, cols - 1));
        savedRow = Math.max(0, Math.min(savedRow, rows - 1));
        savedCol = Math.max(0, Math.min(savedCol, cols - 1));
        scrollTop = 0;
        scrollBottom = rows - 1;
        wrapPending = false;
    }

    private void sgr() {
        int n = Math.max(nParams, 1);
        for (int i = 0; i < n; i++) {
            int v = params[i];
            switch (v) {
                case 0: curFg = DEFAULT_COLOR; curBg = DEFAULT_COLOR; curAttrs = 0; break;
                case 1: curAttrs |= ATTR_BOLD; break;
                case 2: curAttrs |= ATTR_DIM; break;
                case 3: curAttrs |= ATTR_ITALIC; break;
                case 4: curAttrs |= ATTR_UNDERLINE; break;
                case 7: curAttrs |= ATTR_REVERSE; break;
                case 22: curAttrs &= ~(ATTR_BOLD | ATTR_DIM); break;
                case 23: curAttrs &= ~ATTR_ITALIC; break;
                case 24: curAttrs &= ~ATTR_UNDERLINE; break;
                case 27: curAttrs &= ~ATTR_REVERSE; break;
                case 39: curFg = DEFAULT_COLOR; break;
                case 49: curBg = DEFAULT_COLOR; break;
                default:
                    if (v >= 30 && v <= 37) curFg = ansiColor(v - 30);
                    else if (v >= 40 && v <= 47) curBg = ansiColor(v - 40);
                    else if (v >= 90 && v <= 97) curFg = ansiColor(v - 90 + 8);
                    else if (v >= 100 && v <= 107) curBg = ansiColor(v - 100 + 8);
                    else if (v == 38 || v == 48) {
                        if (i + 1 < n && params[i + 1] == 5 && i + 2 < n) {
                            int c = xterm256(params[i + 2]);
                            if (v == 38) curFg = c; else curBg = c;
                            i += 2;
                        } else if (i + 1 < n && params[i + 1] == 2) {
                            // ';' style: 38;2;r;g;b   ':' style: 38:2::r:g:b
                            boolean colonStyle = paramColon[i + 1];
                            int base = i + 1;
                            int ro = colonStyle ? 2 : 1; // offset of r from params[base]
                            // '38:2:r:g:b' (tanpa field colorspace) juga lazim dipakai;
                            // kalau bentuk 3-field tidak cukup, coba geser satu.
                            if (colonStyle && base + ro + 2 >= nParams && base + 1 + 2 < nParams) ro = 1;
                            if (base + ro + 2 < nParams || (base + ro + 2 == nParams - 1)) {
                                if (base + ro + 2 < params.length) {
                                    int r = params[base + ro], g = params[base + ro + 1], b = params[base + ro + 2];
                                    int c = ((r & 0xff) << 16) | ((g & 0xff) << 8) | (b & 0xff);
                                    if (v == 38) curFg = c; else curBg = c;
                                    i = base + ro + 2;
                                }
                            }
                        }
                    }
                    break;
            }
        }
    }

    public static int ansiColor(int idx) {
        switch (idx) {
            case 0: return 0x000000; case 1: return 0xcd0000; case 2: return 0x00cd00;
            case 3: return 0xcdcd00; case 4: return 0x0000ee; case 5: return 0xcd00cd;
            case 6: return 0x00cdcd; case 7: return 0xe5e5e5;
            case 8: return 0x7f7f7f; case 9: return 0xff0000; case 10: return 0x00ff00;
            case 11: return 0xffff00; case 12: return 0x5c5cff; case 13: return 0xff00ff;
            case 14: return 0x00ffff; default: return 0xffffff;
        }
    }

    public static int xterm256(int n) {
        if (n < 0) return 0xffffff;
        if (n < 16) return ansiColor(n);
        if (n < 232) {
            int v = n - 16;
            int r = v / 36, g = (v / 6) % 6, b = v % 6;
            int[] ramp = {0, 95, 135, 175, 215, 255};
            return (ramp[r] << 16) | (ramp[g] << 8) | ramp[b];
        }
        if (n < 256) {
            int g = 8 + (n - 232) * 10;
            return (g << 16) | (g << 8) | g;
        }
        return 0xffffff;
    }

    private void putCodePoint(int cp) {
        int w = cpWidth(cp);
        if (w == 0) { zeroWidth(cp); return; }
        if (cp >= 0x10000) putCell(Character.highSurrogate(cp), 2, Character.lowSurrogate(cp));
        else putCell((char) cp, w, (char) 0);
    }

    /**
     * Tulis satu karakter ke sel kursor. Karakter lebar (w == 2) memakai dua sel:
     * sel kedua berisi 0 (BMP), separuh surrogate kedua (emoji dll.), atau U+FE0F.
     * Renderer melewati 0 dan menempelkan sisanya, jadi tiap sel = paling banyak 1 char.
     */
    private void putCell(char c, int w, char second) {
        if (w == 2 && cols < 2) { w = 1; if (Character.isHighSurrogate(c)) c = '?'; }
        if (wrapPending && autowrap) {
            wrapPending = false;
            curCol = 0;
            lineFeed();
        }
        if (curCol + w > cols) {
            if (autowrap) { curCol = 0; lineFeed(); }
            else curCol = Math.max(0, cols - w);
        }
        if (curRow < 0) curRow = 0;
        if (curRow >= screen.length) curRow = screen.length - 1;
        Line l = screen[curRow];
        if (l.text.length != cols) {            // baris lama beda lebar: samakan
            l = resizeLine(l, cols);
            screen[curRow] = l;
        }
        if (curCol < 0) curCol = 0;
        if (curCol >= cols) curCol = cols - 1;
        l.breakWide(curCol);
        if (w == 2 && curCol + 1 < cols) l.breakWide(curCol + 1);
        l.text[curCol] = c;
        l.fg[curCol] = curFg;
        l.bg[curCol] = curBg;
        l.attrs[curCol] = curAttrs;
        if (w == 2 && curCol + 1 < cols) {
            l.text[curCol + 1] = second;
            l.fg[curCol + 1] = curFg;
            l.bg[curCol + 1] = curBg;
            l.attrs[curCol + 1] = curAttrs;
        }
        curCol += w;
        if (curCol >= cols) { curCol = cols - 1; wrapPending = true; }
        markScreen();
    }

    /** Sel terakhir yang berisi karakter sebelum kursor, atau -1. */
    private int prevCell() {
        int p = wrapPending ? curCol : curCol - 1;
        return (p < 0 || p >= cols) ? -1 : p;
    }

    /** Karakter lebar nol: tanda gabung dicoba digabung ke huruf sebelumnya, sisanya diabaikan. */
    private void zeroWidth(int cp) {
        if (cp >= 0xFE00 && cp <= 0xFE0F) {            // variation selector
            if (cp == 0xFE0F) widenPrev();
            return;
        }
        int t = Character.getType(cp);
        if ((t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK) && cp < 0x10000) {
            composePrev((char) cp);
        }
        // ZWJ, ZWSP, penentu warna kulit, dsb.: diabaikan
    }

    /** Gabung huruf + tanda (e + U+0301 -> e-aksen) bila ada bentuk NFC; kalau tidak, pakai selnya sendiri. */
    private void composePrev(char mark) {
        int p = prevCell();
        if (p >= 0 && curRow >= 0 && curRow < screen.length) {
            Line l = screen[curRow];
            if (l.text.length == cols) {
                char base = l.text[p];
                if (base != 0 && base != 0xFE0F && !Character.isSurrogate(base)) {
                    String n = Normalizer.normalize(new String(new char[]{base, mark}), Normalizer.Form.NFC);
                    if (n.length() == 1) {
                        l.text[p] = n.charAt(0);
                        markScreen();
                        return;
                    }
                }
            }
        }
        putCell(mark, 1, (char) 0);
    }

    /** U+FE0F setelah simbol sempit (mis. hati, peringatan): jadikan lebar 2 seperti emoji. */
    private void widenPrev() {
        if (wrapPending || curCol < 1 || curCol >= cols || curRow < 0 || curRow >= screen.length) return;
        Line l = screen[curRow];
        if (l.text.length != cols) return;
        int p = curCol - 1;
        char base = l.text[p];
        if (base < 0x203C || base > 0x3299 || Character.isSurrogate(base) || cpWidth(base) != 1) return;
        l.breakWide(curCol);
        l.text[curCol] = (char) 0xFE0F;
        l.fg[curCol] = l.fg[p];
        l.bg[curCol] = l.bg[p];
        l.attrs[curCol] = l.attrs[p];
        curCol++;
        if (curCol >= cols) { curCol = cols - 1; wrapPending = true; }
        markScreen();
    }

    /** Lebar kolom: 0 (gabung/format), 1, atau 2 (CJK, emoji). */
    static int cpWidth(int cp) {
        if (cp < 0x300) return 1;                                 // jalur cepat: Latin
        if (cp >= 0x1F3FB && cp <= 0x1F3FF) return 0;             // penentu warna kulit
        int t = Character.getType(cp);
        if (t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK
                || t == Character.FORMAT) return 0;
        if (cp >= 0x10000) return 2;                              // emoji, CJK tambahan, dst.
        return isWide(cp) ? 2 : 1;
    }

    /** BMP dengan Emoji_Presentation: pasangan [awal, akhir]. */
    private static final int[] EMOJI_WIDE = {
        0x231A, 0x231B, 0x23E9, 0x23EC, 0x23F0, 0x23F0, 0x23F3, 0x23F3, 0x25FD, 0x25FE,
        0x2614, 0x2615, 0x2648, 0x2653, 0x267F, 0x267F, 0x2693, 0x2693, 0x26A1, 0x26A1,
        0x26AA, 0x26AB, 0x26BD, 0x26BE, 0x26C4, 0x26C5, 0x26CE, 0x26CE, 0x26D4, 0x26D4,
        0x26EA, 0x26EA, 0x26F2, 0x26F3, 0x26F5, 0x26F5, 0x26FA, 0x26FA, 0x26FD, 0x26FD,
        0x2705, 0x2705, 0x270A, 0x270B, 0x2728, 0x2728, 0x274C, 0x274C, 0x274E, 0x274E,
        0x2753, 0x2755, 0x2757, 0x2757, 0x2795, 0x2797, 0x27B0, 0x27B0, 0x27BF, 0x27BF,
        0x2B1B, 0x2B1C, 0x2B50, 0x2B50, 0x2B55, 0x2B55
    };

    private static boolean isWide(int c) {
        if (c >= 0x1100 && (c <= 0x115f
                || (c >= 0x2e80 && c <= 0xa4cf && c != 0x303f)
                || (c >= 0xac00 && c <= 0xd7a3)
                || (c >= 0xf900 && c <= 0xfaff)
                || (c >= 0xfe30 && c <= 0xfe6f)
                || (c >= 0xff00 && c <= 0xff60)
                || (c >= 0xffe0 && c <= 0xffe6))) return true;
        if (c >= 0x231A && c <= 0x2B55) {
            for (int i = 0; i < EMOJI_WIDE.length; i += 2) {
                if (c >= EMOJI_WIDE[i] && c <= EMOJI_WIDE[i + 1]) return true;
            }
        }
        return false;
    }

    /** Dipertahankan untuk kode lama. */
    static int charWidth(char c) {
        return cpWidth(c) == 2 ? 2 : 1;
    }

    private void tabForward() {
        int c = curCol;
        while (c < cols - 1) { c++; if (tabStops[c] == 1) break; }
        curCol = c;
        wrapPending = false;
    }

    private void lineFeed() {
        wrapPending = false;
        if (curRow == scrollBottom) scrollUp(1);
        else if (curRow < rows - 1) curRow++;
    }

    private void reverseIndex() {
        wrapPending = false;
        if (curRow == scrollTop) scrollDown(1);
        else if (curRow > 0) curRow--;
    }

    private void moveCursor(int r, int c) {
        curRow = Math.max(0, Math.min(r, rows - 1));
        curCol = Math.max(0, Math.min(c, cols - 1));
        wrapPending = false;
    }

    private void scrollUp(int n) {
        for (int k = 0; k < n; k++) {
            boolean full = (scrollTop == 0 && scrollBottom == rows - 1);
            if (full && !altActive) {
                scrollback.addLast(screen[0]);
                scrollTotal++;
                if (scrollback.size() > MAX_SCROLLBACK) scrollback.removeFirst();
                scrollDirty = true;
            }
            for (int r = scrollTop; r < scrollBottom; r++) screen[r] = screen[r + 1];
            screen[scrollBottom] = new Line(cols);
        }
    }

    private void scrollDown(int n) {
        for (int k = 0; k < n; k++) {
            for (int r = scrollBottom; r > scrollTop; r--) screen[r] = screen[r - 1];
            screen[scrollTop] = new Line(cols);
        }
    }

    private void eraseDisplay(int mode) {
        switch (mode) {
            case 0:
                screen[curRow].clear(curCol, cols - 1);
                for (int r = curRow + 1; r < rows; r++) screen[r].clear(0, cols - 1);
                break;
            case 1:
                for (int r = 0; r < curRow; r++) screen[r].clear(0, cols - 1);
                screen[curRow].clear(0, curCol);
                break;
            default:
                for (int r = 0; r < rows; r++) screen[r].clear(0, cols - 1);
                if (mode == 3) scrollback.clear();
                break;
        }
        wrapPending = false;
    }

    private void eraseLine(int mode) {
        switch (mode) {
            case 0: screen[curRow].clear(curCol, cols - 1); break;
            case 1: screen[curRow].clear(0, curCol); break;
            default: screen[curRow].clear(0, cols - 1); break;
        }
        wrapPending = false;
    }

    private void insertLines(int n) {
        if (curRow < scrollTop || curRow > scrollBottom) return;
        for (int k = 0; k < n; k++) {
            for (int r = scrollBottom; r > curRow; r--) screen[r] = screen[r - 1];
            screen[curRow] = new Line(cols);
        }
    }

    private void deleteLines(int n) {
        if (curRow < scrollTop || curRow > scrollBottom) return;
        for (int k = 0; k < n; k++) {
            for (int r = curRow; r < scrollBottom; r++) screen[r] = screen[r + 1];
            screen[scrollBottom] = new Line(cols);
        }
    }

    private void deleteChars(int n) {
        Line l = screen[curRow];
        int nn = Math.min(n, cols - curCol);
        for (int i = curCol; i < cols - nn; i++) {
            l.text[i] = l.text[i + nn]; l.fg[i] = l.fg[i + nn];
            l.bg[i] = l.bg[i + nn]; l.attrs[i] = l.attrs[i + nn];
        }
        l.clear(cols - nn, cols - 1);
    }

    private void insertChars(int n) {
        Line l = screen[curRow];
        int nn = Math.min(n, cols - curCol);
        for (int i = cols - 1; i >= curCol + nn; i--) {
            l.text[i] = l.text[i - nn]; l.fg[i] = l.fg[i - nn];
            l.bg[i] = l.bg[i - nn]; l.attrs[i] = l.attrs[i - nn];
        }
        l.clear(curCol, curCol + nn - 1);
    }

    private void eraseChars(int n) {
        screen[curRow].clear(curCol, Math.min(cols - 1, curCol + n - 1));
    }

    private void fullReset() {
        curFg = DEFAULT_COLOR; curBg = DEFAULT_COLOR; curAttrs = 0;
        curRow = 0; curCol = 0; wrapPending = false;
        cursorVisible = true; autowrap = true; bracketedPaste = false;
        scrollTop = 0; scrollBottom = rows - 1;
        for (int r = 0; r < rows; r++) screen[r].clear(0, cols - 1);
        if (altActive) setAltScreen(false, false);
        resetTabs();
    }

    /** Kosongkan seluruh state (untuk sesi baru). */
    public synchronized void reset() {
        for (int i = 0; i < rows; i++) screen[i] = new Line(cols);
        scrollback.clear();
        curRow = 0; curCol = 0;
        curFg = DEFAULT_COLOR; curBg = DEFAULT_COLOR; curAttrs = 0;
        savedRow = 0; savedCol = 0; savedAttrs = 0;
        savedFg = DEFAULT_COLOR; savedBg = DEFAULT_COLOR;
        altActive = false; cursorVisible = true; wrapPending = false;
        bracketedPaste = false;
        pendingBytes = 0;
        scrollTop = 0; scrollBottom = rows - 1;
        resetTabs();
        scrollDirty = true;
        markScreen();
        flushDirty();
    }

    /** Resize the terminal (e.g. rotation or font change). */
    public synchronized void resize(int newRows, int newCols) {
        newRows = Math.max(newRows, 2);
        newCols = Math.max(newCols, 4);
        if (newRows == rows && newCols == cols) return;

        // Kolom berubah (zoom font / rotasi): bungkus ulang isi agar tidak
        // terpotong. Di alt-screen biarkan aplikasi menggambar ulang sendiri.
        if (newCols != cols && !altActive) rewrapAll(newCols);

        Line[] ns = new Line[newRows];
        if (newRows <= rows) {
            // Mengecil (keyboard muncul): buang dulu baris KOSONG di
            // bawah kursor; baru bila masih kurang, geser baris teratas
            // ke scrollback. Dengan begitu prompt tidak ikut terbuang
            // dan tidak terjadi baris kosong/prompt ganda.
            int excess = rows - newRows;
            int bottomBlank = 0;
            for (int r = rows - 1; r > curRow && bottomBlank < excess; r--) {
                if (isBlankLine(screen[r])) bottomBlank++; else break;
            }
            int drop = excess - bottomBlank;
            for (int r = 0; r < drop; r++) {
                if (!altActive) {
                    scrollback.addLast(screen[r]);
                    scrollTotal++;
                    if (scrollback.size() > MAX_SCROLLBACK) scrollback.removeFirst();
                }
            }
            curRow = Math.max(0, curRow - drop);
            for (int i = 0; i < newRows; i++) ns[i] = resizeLine(screen[i + drop], newCols);
            if (drop > 0) scrollDirty = true;
        } else {
            // Membesar (keyboard tutup): tarik baris dari EKOR
            // scrollback HANYA bila layar sudah penuh (kursor/isi di
            // baris terbawah). Kalau masih ada ruang kosong di bawah,
            // cukup tambah baris kosong — isi tidak bergeser.
            int grow = newRows - rows;
            boolean full = curRow >= rows - 1 || !isBlankLine(screen[rows - 1]);
            int take = (altActive || !full) ? 0 : Math.min(grow, scrollback.size());
            for (int i = take - 1; i >= 0; i--)
                ns[i] = resizeLine(scrollback.pollLast(), newCols);
            if (take > 0) scrollDirty = true;
            for (int i = 0; i < rows; i++)
                ns[take + i] = resizeLine(screen[i], newCols);
            for (int i = take + rows; i < newRows; i++)
                ns[i] = new Line(newCols);
            curRow = Math.min(curRow + take, newRows - 1);
        }
        screen = ns;
        rows = newRows;
        cols = newCols;
        curRow = Math.min(curRow, rows - 1);
        curCol = Math.min(curCol, cols - 1);
        wrapPending = false;
        scrollTop = 0;
        scrollBottom = rows - 1;
        tabStops = new int[cols];
        resetTabs();
        markScreen();
    }

    private static boolean isBlankLine(Line l) {
        if (l == null) return true;
        for (int c = 0; c < l.text.length; c++) {
            if (l.text[c] != ' ' && l.text[c] != 0) return false;
        }
        return true;
    }

    /** Panjang teks efektif: tanpa spasi/nol di kanan. */
    private static int effectiveLen(Line l) {
        int n = l.text.length;
        while (n > 0 && (l.text[n - 1] == ' ' || l.text[n - 1] == 0)) n--;
        return n;
    }

    private static Line sliceTo(Line acc, int len, int newCols) {
        if (len >= newCols) return acc;
        Line n = new Line(newCols);
        System.arraycopy(acc.text, 0, n.text, 0, len);
        System.arraycopy(acc.fg, 0, n.fg, 0, len);
        System.arraycopy(acc.bg, 0, n.bg, 0, len);
        System.arraycopy(acc.attrs, 0, n.attrs, 0, len);
        return n;
    }

    /**
     * Ulang-bungkus SELURUH isi (scrollback + layar) ke jumlah kolom baru.
     * Dipakai saat font di-zoom: tanpa ini baris lama hanya dipotong/di-padding
     * sehingga log tidak lagi pas dengan lebar layar.
     * Baris yang terisi sampai kolom terakhir dianggap menyambung ke baris
     * berikutnya (heuristik yang sama dipakai terminal saat menyalin teks).
     */
    private void rewrapAll(int newCols) {
        ArrayList<Line> src = new ArrayList<>(scrollback.size() + rows);
        src.addAll(scrollback);
        for (int r = 0; r < rows; r++) src.add(screen[r]);

        // Kursor dilacak per baris-logis (bukan indeks sel datar): baris
        // pendek tidak memakai lebar penuh, jadi posisi kursor harus ikut
        // baris sumbernya, bukan dihitung ulang dari jumlah karakter.
        final int cursorSrc = scrollback.size() + curRow;
        int cursorOutBase = -1;   // baris output tempat baris sumber kursor mulai
        int cursorColBase = 0;    // kolom dalam baris output itu

        ArrayList<Line> out = new ArrayList<>(src.size() + 8);
        Line acc = new Line(newCols);
        int len = 0;
        boolean pending = false;
        int accIndex = 0;         // indeks di 'out' tempat acc ini akan diletakkan

        for (int i = 0; i < src.size(); i++) {
            Line l = src.get(i);
            if (l == null) l = new Line(cols);
            if (i == cursorSrc) { cursorOutBase = accIndex; cursorColBase = len; }
            int end = effectiveLen(l);
            boolean joined = end >= l.text.length;   // penuh -> menyambung
            if (joined) end = l.text.length;
            for (int c = 0; c < end; c++) {
                if (len == newCols) {
                    out.add(acc);
                    accIndex = out.size();
                    acc = new Line(newCols);
                    len = 0;
                }
                acc.text[len] = l.text[c];
                acc.fg[len] = l.fg[c];
                acc.bg[len] = l.bg[c];
                acc.attrs[len] = l.attrs[c];
                len++;
            }
            if (!joined) {
                if (len > 0 || pending) {
                    out.add(sliceTo(acc, len, newCols));
                } else {
                    out.add(new Line(newCols));
                }
                accIndex = out.size();
                acc = new Line(newCols);
                len = 0;
                pending = false;
            } else {
                pending = true;
            }
        }
        if (len > 0 || pending) {
            out.add(sliceTo(acc, len, newCols));
            accIndex = out.size();
        }

        int screenStart = Math.max(0, out.size() - rows);
        int oldSize = scrollback.size();
        scrollback.clear();
        for (int i = 0; i < screenStart; i++) scrollback.addLast(out.get(i));
        while (scrollback.size() > MAX_SCROLLBACK) scrollback.removeFirst();
        screen = new Line[rows];
        for (int r = 0; r < rows; r++) {
            int i = screenStart + r;
            screen[r] = (i < out.size()) ? out.get(i) : new Line(newCols);
        }
        if (scrollback.size() > oldSize) scrollTotal += scrollback.size() - oldSize;

        cols = newCols;
        if (cursorOutBase >= 0) {
            int cells = cursorColBase + Math.max(0, curCol);
            curRow = Math.max(0, Math.min(rows - 1, cursorOutBase + cells / newCols));
            curCol = Math.max(0, Math.min(cols - 1, cells % newCols));
        } else {
            curRow = 0;
            curCol = 0;
        }
        wrapPending = false;
        scrollTop = 0;
        scrollBottom = rows - 1;
        tabStops = new int[cols];
        resetTabs();
        scrollDirty = true;
        markScreen();
    }

    private static Line resizeLine(Line l, int newCols) {
        if (l == null) return new Line(newCols);
        if (l.text.length == newCols) return l;
        Line n = new Line(newCols);
        int m = Math.min(newCols, l.text.length);
        System.arraycopy(l.text, 0, n.text, 0, m);
        System.arraycopy(l.fg, 0, n.fg, 0, m);
        System.arraycopy(l.bg, 0, n.bg, 0, m);
        System.arraycopy(l.attrs, 0, n.attrs, 0, m);
        return n;
    }

    private void markScreen() { dirty = true; }

    private void flushDirty() {
        if (scrollDirty) { scrollDirty = false; if (listener != null) listener.onScrollbackChanged(); }
        if (dirty) { dirty = false; if (listener != null) listener.onScreenChanged(); }
    }
}
