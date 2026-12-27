// the wire alphabet groups digits and folds case. side channels restore each exact scalar
final class Alphabet {
    static final String UK = "абвгґдеєжзиіїйклмнопрстуфхцчшщьюя";
    static final String CHARS = " " + UK + "0abcdefghijklmnopqrstuvwxyz"
            + ".,:;/!?-—–'’\"«»()#@%+*=|_…[]&⚡❗️";
    static final int DIGIT = 34, LATIN = 35, ESC = CHARS.length(), N = ESC + 1, BOS = N;
    static final int END = CHARS.indexOf('[');
    static final byte[] MAP = new byte[0x492 - 0x380];
    static {
        java.util.Arrays.fill(MAP, (byte) ESC);
        for (int i = 0; i < ESC; i++) {
            char c = CHARS.charAt(i);
            if (c < 128 || (c >= 0x400 && c < 0x492)) {
                int index = c < 128 ? c : c - 0x380;
                int upper = Character.toUpperCase(c);
                MAP[index] = MAP[upper < 128 ? upper : upper - 0x380] = (byte) i;
            }
        }
        for (int i = '0'; i <= '9'; i++)
            MAP[i] = DIGIT;
    }

    static int id(int c) {
        // direct indexing only for ASCII and the Ukrainian Cyrillic block
        if (c < 128) return MAP[c];
        if (c >= 0x400 && c < 0x492) return MAP[c - 0x380];
        int i = CHARS.indexOf(c);
        return i < 0 ? ESC : i;
    }

    static boolean letter(int x) {
        return x > 0 && x < LATIN + 26 && x != DIGIT;
    }

    // separate word-initial case from acronyms, sentence starts, and word interiors
    static int state(int prev, int before, boolean upper) {
        if (prev == BOS)
            return 0;
        if (prev == 0) {
            if (before == BOS || ".!?".indexOf(CHARS.charAt(Math.min(before, ESC - 1))) >= 0)
                return 1;
            return 2;
        }
        if (letter(prev))
            return upper ? (letter(before) ? 3 : 4) : 5;
        return prev == DIGIT ? 6 : 7;
    }
}
