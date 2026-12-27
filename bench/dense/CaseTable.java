import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.lang.Math.*;
final class CaseTable {
    static final int DEPTH = 5;
    static final class Prefix {
        Prefix[] children;
        int total, upper, quant;
        boolean keep;
        Prefix child(int x) {
            if (children == null)
                children = new Prefix[34];
            if (children[x] == null)
                children[x] = new Prefix();
            return children[x];
        }
        double select(double threshold, int depth, double parent) {
            double p = (upper + 1.0) / (total + 2);
            quant = (int) Math.clamp(round(log(p / (1 - p)) / .6), -20, 20);
            double gain = depth < 2 ? 0
                    : total * (p * log(p / parent) + (1 - p) * log((1 - p) / (1 - parent)));
            if (children != null)
                for (Prefix sub : children)
                    if (sub != null)
                        gain += sub.select(threshold, depth + 1, p);
            keep = depth < 2 || gain > threshold;
            return max(0, gain - threshold);
        }
    }
    private final int[] base;
    private final long[] mask;
    private final char[] split;
    private int used = 1;
    private static final class Tables {
        int[] degree = Model.counts(35), gap = Model.counts(34), value = Model.counts(41);
    }
    private CaseTable(Range r, int n) {
        base = new int[n];
        mask = new long[n];
        split = new char[n];
        read(0, 0, r, new Tables());
        if (used != n)
            throw new IllegalArgumentException("Bad prefix table");
    }
    private void read(int node, int d, Range r, Tables t) {
        if (d > 1)
            split[node] = (char) Math.clamp(round(32768 * Model.logistic((20 - r.table(0, t.value)) * .6)), 1,
                    32767);
        int count = r.table(0, t.degree);
        base[node] = used;
        used += count;
        int last = 0;
        for (int i = 0; i < count; i++) {
            int x = last + r.table(0, t.gap);
            mask[node] |= 1L << x;
            last = x + 1;
            read(base[node] + i, d + 1, r, t);
        }
    }
    int lookup(byte[] letters, int start, int fallback) {
        int node = 0;
        for (int i = start; i < start + DEPTH; i++) {
            int x = i >= letters.length || letters[i] > 33 ? 0 : letters[i];
            long bit = 1L << x;
            if ((mask[node] & bit) == 0)
                break;
            node = base[node] + Long.bitCount(mask[node] & (bit - 1));
            if (x == 0)
                break;
        }
        return split[node] == 0 ? fallback : split[node];
    }
    private static int write(Prefix p, int depth, Range r, Tables t) {
        int n = 1, count = 0;
        if (p.children != null)
            for (Prefix sub : p.children)
                if (sub != null && sub.keep)
                    count++;
        if (r != null) {
            if (depth > 1)
                r.table(p.quant + 20, t.value);
            r.table(count, t.degree);
        }
        int last = 0;
        if (count != 0)
            for (int x = 0; x < 34; x++) {
                Prefix sub = p.children[x];
                if (sub == null || !sub.keep)
                    continue;
                if (r != null)
                    r.table(x - last, t.gap);
                last = x + 1;
                n += write(sub, depth + 1, r, t);
            }
        return n;
    }
    static void store(Prefix p, Range r) {
        r.uniform(p == null ? 0 : write(p, 0, null, null), 65536);
        if (p != null)
            write(p, 0, r, new Tables());
    }
    static CaseTable load(Range r) {
        int n = r.uniform(0, 65536);
        return n == 0 ? null : new CaseTable(r, n);
    }
    static Prefix train(int threshold) throws IOException {
        if (threshold == 0)
            return null;
        Prefix root = new Prefix();
        try (BufferedReader reader = Files.newBufferedReader(Path.of("work/short.txt"))) {
            for (String s; (s = reader.readLine()) != null;) {
                for (int i = 1; i < s.length(); i++) {
                    if (s.charAt(i - 1) != ' ' || (i > 1 && ".!?".indexOf(s.charAt(i - 2)) >= 0))
                        continue;
                    int first = Alphabet.id(s.charAt(i));
                    if (first == 0 || first > 33)
                        continue;
                    int up = s.charAt(i) == Alphabet.CHARS.charAt(first) ? 0 : 1;
                    Prefix p = root;
                    for (int j = i; j < i + DEPTH; j++) {
                        int x = j < s.length() ? Alphabet.id(s.charAt(j)) : 0;
                        if (x > 33)
                            x = 0;
                        p = p.child(x);
                        p.total++;
                        p.upper += up;
                        if (x == 0)
                            break;
                    }
                }
            }
        }
        root.select(threshold, 0, .5);
        return root;
    }
}
