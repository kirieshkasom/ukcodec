import java.io.*;
import java.nio.file.*;
import java.util.Arrays;
final class Model {
    static final int N = Alphabet.N, CASES = 8 * N, S = N + 1;
    final int nodes;
    final boolean eos, positions;
    final CaseTable prefixes;
    final long[] masks;
    final int[] base, extra, row;
    final char[] cdf, caseSplit, digit, rare;
    final double step, curve;
    static int[] counts(int n) {
        int[] a = new int[n + 1];
        Arrays.fill(a, 1);
        a[n] = n;
        return a;
    }
    static final class Pack {
        final Range r;
        final int mode;
        final int[] cases = counts(65);
        static int[][] tables(int n, int size) {
            int[][] t = new int[n][];
            for (int i = 0; i < n; i++)
                t[i] = counts(size);
            return t;
        }
        final int[][] degree = tables(7, N + 2), length = tables(7, N + 1), edge = tables(40, N + 1),
                sym = tables(40, N), odds = tables(24, 127);
        final byte[][] order = new byte[17][N];
        int rank;
        void begin(int depth) {
            if (mode >= 3)
                System.arraycopy(order[depth - 1], 0, order[depth], 0, N);
        }
        Pack(byte[] file) {
            for (int x = 0; x < N; x++)
                order[0][x] = (byte) x;
            r = new Range(file);
            mode = r.uniform(Integer.getInteger("pack", 0), 16);
        }
        static int group(int x) {
            if (x == 0)
                return 0;
            if (x > 33)
                return 3;
            return "аеиіоуяєєюї".indexOf(Alphabet.CHARS.charAt(x)) >= 0 ? 1 : 2;
        }
        int children(int n, int d) {
            return r.table(n, degree[mode == 0 ? 0 : Math.min(d, 6)]);
        }
        int exceptions(int n, int d) {
            return r.table(n, length[mode == 0 ? 0 : Math.min(d, 6)]);
        }
        int label(int x, int i, int adjacent) {
            int t = i == 0 ? 0 : 1;
            if (mode > 0)
                t = i == 0 ? group(adjacent) : 4;
            return r.table(x, edge[t]);
        }
        int symbol(int x, int i, int last, int depth) {
            if (mode >= 3) {
                byte[] a = order[depth];
                rank = i;
                if (r.writing())
                    while (a[rank] != x)
                        rank++;
                int t = (i == 0 ? 0 : 1) + 2 * Math.min(depth, 5);
                rank = i + r.table(rank - i, sym[t]);
                x = a[rank];
                System.arraycopy(a, i, a, i + 1, rank - i);
                a[i] = (byte) x;
                return x;
            }
            int t = i == 0 ? 0 : 1;
            if (mode > 0)
                t = mode == 2 ? Math.min(34, last) : group(last);
            return r.table(x, sym[t]);
        }
        int q(int x, int i, int n, int d) {
            int t = i == 0 ? 0 : 1;
            if (mode > 0)
                t = (i == 0 ? 0 : 1) + 2 * Math.min(3, n - 1) + (d < 3 ? 8 : 0);
            if (mode >= 4)
                t = (rank - i < 3 ? 0 : 1) + 2 * Math.min(3, n - 1) + (d < 3 ? 8 : 0);
            return r.table(x + 63, odds[t]) - 63;
        }
    }
    static double logistic(double v) {
        return 1 / (1 + StrictMath.exp(-v));
    }
    private final int scale;
    private void cumulative(double[] p, char[] dst, int off) {
        double sum = 0, now = 0;
        for (double v : p)
            sum += v;
        for (int i = 0; i < p.length; i++) {
            dst[off + i] = (char) (i + Math.round(now * (scale - p.length) / sum));
            now += p[i];
        }
        dst[off + p.length] = (char) scale;
    }
    static double[] weights(Range r, int size) {
        double[] p = new double[size];
        for (int i = 0; i < size; i++)
            p[i] = StrictMath.exp(-r.uniform(0, 128) * .16);
        return p;
    }
    Model(Path path) throws IOException {
        this(path, true);
    }
    Model(Path path, boolean fullPrecision) throws IOException {
        scale = fullPrecision ? 65536 : 32768;
        Pack in = new Pack(Files.readAllBytes(path));
        Range r = in.r;
        int magic = r.uniform(0, 65536);
        positions = magic == 0x554d;
        eos = positions || magic == 0x554c;
        if (!eos && magic != 0x554b)
            throw new IOException("Unknown model format");
        nodes = r.uniform(0, 1 << 20);
        step = r.uniform(0, 256) * .01;
        if (nodes < 1 || nodes > 200000 || step == 0)
            throw new IOException("Invalid model header");
        base = new int[nodes];
        masks = new long[nodes * 2];
        row = new int[nodes];
        curve = in.mode >= 5 ? r.uniform(0, 256) * .01 : 0;
        prefixes = CaseTable.load(r);
        caseSplit = new char[CASES];
        for (int i = 0; i < CASES; i++)
            if (Alphabet.letter(i % N))
                caseSplit[i] = (char) Math
                        .clamp(Math.round(32768 * logistic((r.table(0, in.cases) - 32) * .4)), 1, 32767);
        digit = new char[11 * (positions ? 36 : 11)];
        for (int i = 0; i < digit.length / 11; i++)
            cumulative(weights(r, 10), digit, i * 11);
        extra = new int[r.uniform(0, 512)];
        for (int i = 0; i < extra.length; i++)
            extra[i] = r.uniform(0, 0x110000);
        rare = new char[extra.length + 2];
        cumulative(weights(r, extra.length + 1), rare, 0);
        double[] root = weights(r, N);
        double sum = Arrays.stream(root).sum();
        for (int i = 0; i < N; i++)
            root[i] /= sum;
        char[] dense = new char[S * nodes];
        read(in, 0, root, 0, 0, 0, dense);
        var unique = new java.util.HashMap<String, Integer>();
        for (int i = 0; i < nodes; i++) {
            String key = new String(dense, i * S, S);
            int off = unique.size() * S;
            Integer old = unique.putIfAbsent(key, off);
            row[i] = old == null ? off : old;
            if (old == null)
                System.arraycopy(dense, i * S, dense, off, S);
        }
        cdf = Arrays.copyOf(dense, S * unique.size());
        if (used != nodes)
            throw new IOException("Tree size mismatch");
    }
    private int used = 1;
    private void read(Pack in, int node, double[] parent, int depth, int lastLetter, int adjacent,
            char[] dense) throws IOException {
        if (depth > 16)
            throw new IOException("Excessive depth");
        double[] prob = parent;
        if (node != 0) {
            in.begin(depth);
            int n = in.exceptions(0, depth);
            prob = parent.clone();
            double left = 1, residual = 1;
            for (int j = 0; j < n; j++) {
                int x = in.symbol(0, j, lastLetter, depth);
                double v = in.q(0, j, n, depth) * step;
                if (curve != 0)
                    v = Math.copySign(StrictMath.expm1(curve * Math.abs(v)) / curve, v);
                double mass = left * logistic(v);
                prob[x] = -mass;
                left -= mass;
                residual -= parent[x];
            }
            for (int x = 0; x < N; x++)
                prob[x] = prob[x] < 0 ? -prob[x] : prob[x] * left / residual;
        }
        cumulative(prob, dense, node * S);
        int count = in.children(0, depth);
        base[node] = used;
        used += count;
        if (used > nodes)
            throw new IOException("Invalid tree");
        int last = 0;
        for (int i = 0; i < count; i++) {
            int x = last + in.label(0, i, adjacent);
            if (x > N)
                throw new IOException("Invalid branch");
            masks[node * 2 + (x >>> 6)] |= 1L << x;
            last = x + 1;
            read(in, base[node] + i, prob, depth + 1, depth == 0 ? x : lastLetter, x, dense);
        }
    }
    int context(byte[] history, int end) {
        int node = 0;
        while (end > 0) {
            int x = history[--end], part = x >>> 6;
            long bit = 1L << x, mask = masks[2 * node + part];
            if ((mask & bit) == 0)
                break;
            node = base[node] + Long.bitCount(mask & (bit - 1))
                    + (part == 0 ? 0 : Long.bitCount(masks[2 * node]));
        }
        return row[node];
    }
}
