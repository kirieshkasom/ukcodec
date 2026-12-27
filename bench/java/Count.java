import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.lang.Math.*;
public class Count {
    static final int N = Alphabet.N, BOS = Alphabet.BOS, DEPTH = Integer.getInteger("depth", 9);
    byte[] text;
    int[] pos;
    int used, entries, nodes;
    DataOutputStream out;
    int[][] freq = new int[DEPTH + 1][N], bins = new int[DEPTH + 1][N + 1], next = new int[DEPTH + 1][N + 1],
            end = new int[DEPTH + 1][N + 1];
    int minCount;
    final boolean eos = Boolean.getBoolean("eos");
    void visit(int lo, int hi, int d, int edge) throws IOException {
        int[] f = freq[d], b = bins[d], p = next[d], e = end[d];
        Arrays.fill(f, 0);
        Arrays.fill(b, 0);
        boolean split = d < DEPTH && (d == 0 || edge != BOS);
        for (int i = lo; i < hi; i++) {
            int at = pos[i];
            f[text[at]]++;
            if (split)
                b[text[at - d - 1]]++;
        }
        nodes++;
        out.writeByte(d);
        out.writeByte(edge);
        for (int x = 0; x < N; x++)
            if (f[x] > 0) {
                out.writeByte(x);
                out.writeInt(f[x]);
                entries++;
            }
        out.writeByte(255);
        if (!split)
            return;
        int start = lo;
        for (int x = 0; x <= N; x++) {
            p[x] = start;
            e[x] = start += b[x];
        }
        for (int x = 0; x <= N; x++) {
            while (p[x] < e[x]) {
                int at = pos[p[x]], y = text[at - d - 1];
                if (y == x) {
                    p[x]++;
                    continue;
                }
                pos[p[x]] = pos[p[y]];
                pos[p[y]++] = at;
            }
            if (b[x] >= minCount)
                visit(e[x] - b[x], e[x], d + 1, x);
        }
    }
    void run(String name, int minimum) throws IOException {
        minCount = minimum;
        Path path = Path.of("work/" + name + ".txt");
        text = new byte[(int) (Files.size(path) * 1.1) + 1];
        int[] cases = new int[8 * N * 2], digits = new int[11 * 10], esc = new int[0x110000];
        try (BufferedReader r = Files.newBufferedReader(path)) {
            for (String s; (s = r.readLine()) != null;) {
                text[used++] = (byte) BOS;
                int prev = BOS, before = BOS, number = 10;
                boolean upper = false;
                for (int i = 0; i < s.length();) {
                    int c = s.codePointAt(i), x = Alphabet.id(c);
                    i += Character.charCount(c);
                    if (eos && x == Alphabet.END)
                        x = Alphabet.ESC;
                    text[used++] = (byte) x;
                    int state = Alphabet.state(prev, before, upper);
                    upper = Alphabet.letter(x) && c != Alphabet.CHARS.charAt(x);
                    if (Alphabet.letter(x))
                        cases[(state * N + x) * 2 + (upper ? 1 : 0)]++;
                    if (x == Alphabet.DIGIT)
                        digits[number * 10 + c - '0']++;
                    number = x == Alphabet.DIGIT ? c - '0' : 10;
                    if (x == Alphabet.ESC)
                        esc[c]++;
                    before = prev;
                    prev = x;
                }
                if (eos)
                    text[used++] = (byte) Alphabet.END;
            }
        }
        pos = new int[used];
        int n = 0;
        for (int i = 0; i < used; i++)
            if (text[i] != BOS)
                pos[n++] = i;
        try (var stream = new DataOutputStream(new BufferedOutputStream(
                new FileOutputStream(
                        "work/" + name + (eos ? "End" : "") + (DEPTH > 9 ? "Deep" : "") + ".counts"),
                1 << 20))) {
            out = stream;
            for (int[] a : new int[][] { cases, digits, esc })
                for (int v : a)
                    out.writeInt(v);
            visit(0, n, 0, 0);
        }
        System.out.println(name + " chars=" + n + " nodes=" + nodes + " entries=" + entries);
    }
    public static void main(String[] args) throws IOException {
        new Count().run(args[0], Integer.parseInt(args[1]));
    }
}
