import java.io.*;
import java.nio.file.*;
import java.util.*;
final class Huffman {
    private static final int ESC = 0x110000;
    private record Item(long freq, int id, Item left, Item right) {
    }
    private static void lengths(Item t, int[] len, int depth) {
        if (t.left == null)
            len[t.id] = depth;
        else {
            lengths(t.left, len, depth + 1);
            lengths(t.right, len, depth + 1);
        }
    }
    public static void main(String[] args) throws Exception {
        int[] count = new int[ESC + 1];
        try (var lines = Files.lines(Path.of("work/short.txt"))) {
            lines.forEach(s -> s.codePoints().forEach(c -> count[c]++));
        }
        var heap = new PriorityQueue<>(Comparator.comparingLong(Item::freq).thenComparingInt(Item::id));
        count[ESC] = 1;
        for (int c = 0; c <= ESC; c++) {
            if (c < ESC && count[c] < 2)
                count[ESC] += count[c];
            else
                heap.add(new Item(count[c], c, null, null));
        }
        while (heap.size() > 1) {
            Item l = heap.remove(), r = heap.remove();
            heap.add(new Item(l.freq + r.freq, Math.min(l.id, r.id), l, r));
        }
        int[] len = new int[count.length];
        lengths(heap.remove(), len, 0);
        try (var out = new DataOutputStream(
                new BufferedOutputStream(Files.newOutputStream(Path.of("models/huffman.bin"))))) {
            int last = 0;
            for (int c = 0; c <= ESC; c++)
                if (len[c] != 0) {
                    int delta = c - last;
                    while (delta > 127) {
                        out.writeByte(delta | 128);
                        delta >>>= 7;
                    }
                    out.writeByte(delta);
                    out.writeByte(len[c]);
                    last = c;
                }
        }
    }
    private final int[] keys, codes, tree;
    private final byte[] lengths;
    private int slot(int c) {
        int i = (c * 0x9e3779b9) >>> Integer.numberOfLeadingZeros(keys.length - 1);
        while (keys[i] != -1 && keys[i] != c)
            i = (i + 1) & (keys.length - 1);
        return i;
    }
    Huffman(Path path) throws IOException {
        var symbols = new ArrayList<Integer>();
        try (var in = new DataInputStream(Files.newInputStream(path))) {
            for (int c = 0; c < ESC;) {
                int b, shift = 0;
                do {
                    b = in.readUnsignedByte();
                    c += (b & 127) << shift;
                    shift += 7;
                } while (b >= 128);
                symbols.add((in.readUnsignedByte() << 21) | c);
            }
        }
        Collections.sort(symbols);
        int capacity = Integer.highestOneBit(symbols.size()) * 4;
        keys = new int[capacity];
        codes = new int[capacity];
        lengths = new byte[capacity];
        Arrays.fill(keys, -1);
        tree = new int[2 * symbols.size()];
        int last = 0, code = 0, next = 1;
        for (int pair : symbols) {
            int len = pair >>> 21, c = pair & 0x1fffff, i = slot(c);
            code <<= len - last;
            keys[i] = c;
            codes[i] = code;
            lengths[i] = (byte) len;
            int node = 0;
            for (int j = len - 1; j >= 0; j--) {
                int at = 2 * node + ((code >>> j) & 1);
                if (j == 0)
                    tree[at] = ~c;
                else {
                    if (tree[at] == 0)
                        tree[at] = next++;
                    node = tree[at];
                }
            }
            last = len;
            code++;
        }
        if (last < 8 || last > 30)
            throw new IOException("Unexpected tree depth");
    }
    byte[] encode(String s) {
        var out = new ByteArrayOutputStream(128);
        long acc = 0;
        int bits = 0;
        for (int j = 0; j < s.length();) {
            int c = s.codePointAt(j), i = slot(c);
            j += Character.charCount(c);
            boolean literal = keys[i] == -1;
            if (literal)
                i = slot(ESC);
            acc = (acc << lengths[i]) | codes[i];
            bits += lengths[i];
            if (literal) {
                acc = (acc << 21) | c;
                bits += 21;
            }
            while (bits >= 8) {
                bits -= 8;
                out.write((int) (acc >>> bits));
            }
        }
        if (bits > 0)
            out.write((int) (acc << (8 - bits)) | ((1 << (8 - bits)) - 1));
        return out.toByteArray();
    }
    String decode(byte[] b) {
        var out = new StringBuilder(b.length * 2);
        int node = 0;
        for (int i = 0; i < b.length * 8; i++) {
            node = tree[node * 2 + ((b[i / 8] >>> (7 - i % 8)) & 1)];
            if (node < 0) {
                int c = ~node;
                node = 0;
                if (c == ESC) {
                    c = 0;
                    for (int j = 0; j < 21; j++) {
                        i++;
                        c = 2 * c + ((b[i / 8] >>> (7 - i % 8)) & 1);
                    }
                }
                out.appendCodePoint(c);
            }
        }
        return out.toString();
    }
}
