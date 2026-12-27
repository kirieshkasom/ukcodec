import java.io.*;
import java.nio.file.*;
import java.util.Arrays;

// sparse context model
// each packet expands one probability row at a time
final class Model {
    static final int N = Alphabet.N, CASES = 8 * N, S = N + 1;
    final int nodes;
    final boolean eos, positions;
    final CaseTable prefixes;
    final int[] extra;
    private final byte[] caseCodes = new byte[8 * (Alphabet.LATIN + 26)];
    private final char[] caseValues = new char[65];
    final char[] digit, rare;
    final byte[] corrections;
    final long[] labels;
    final Offsets children, spans;
    final double[] root, odds;
    // the common pairs take one byte
    // twelve prefixes address 94 letters times 32 frequent log-odds levels, with an escape for all other levels
    static final int SHORT = 243;
    // the first correction has a different distribution from later ones
    final char[] common = new char[2 * SHORT];
    private final byte[] first = new byte[N + 1];
    private final double[] initialUnit;
    private final Cache cache;
    final int[] fallback;
    final double step, curve;

    static int[] counts(int n) {
        int[] a = new int[n + 1];
        Arrays.fill(a, 1);
        a[n] = n;
        return a;
    }

    // separate contexts distinguish first corrections from later ones and singleton branches from fan-out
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

        final int[][] degree = tables(7, N + 2), length = tables(7, N + 1), edge = tables(5, N + 1),
                sym, odds = tables(16, 127);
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
            sym = tables(mode == 2 ? 35 : 12, N);
        }

        void rewind(Range start) {
            r.restore(start);
            for (int[][] group : new int[][][]{degree, length, edge, sym, odds})
                for (int[] table : group) {
                    Arrays.fill(table, 1);
                    table[table.length - 1] = table.length - 1;
                }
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
                // the exceptions of the suffix are likely candidates here too
                // transmit rank in a move-to-front list shared by writer and reader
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
        // reserve at least one count per symbol, even on unseen inputs
        for (int i = 0; i < p.length; i++) {
            dst[off + i] = (char) (i + Math.round(now * (scale - p.length) / sum));
            now += p[i];
        }
        // the exclusive 65536 end is stored as zero
        // interior cuts are positive and strictly increasing, so this is unambiguous
        dst[off + p.length] = (char) scale;
    }

    static double[] weights(Range r, int size) {
        double[] p = new double[size];
        for (int i = 0; i < size; i++)
            p[i] = StrictMath.exp(-r.uniform(0, 128) * .16);
        return p;
    }

    int caseSplit(int state, int x) {
        return caseValues[caseCodes[state * (Alphabet.LATIN + 26) + x]];
    }

    Model(Path path) throws IOException {
        this(path, true);
    }

    Model(Path path, boolean fullPrecision) throws IOException {
        this(path, fullPrecision, 0);
    }

    // fuck
    Model(Path path, boolean fullPrecision, int cacheKiB) throws IOException {
        if (cacheKiB < 0 || cacheKiB > 1024) throw new IllegalArgumentException("Cache must be 0..1024 KiB");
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
        labels = new long[(nodes + 7) / 9];
        children = new Offsets(nodes, nodes - 1);
        curve = in.mode >= 5 ? r.uniform(0, 256) * .01 : 0;
        prefixes = CaseTable.load(r);
        for (int i = 0; i < caseValues.length; i++)
            caseValues[i] = (char) Math.clamp(Math.round(32768 * logistic((i - 32) * .4)), 1, 32767);
        for (int i = 0; i < caseCodes.length; i++)
            if (Alphabet.letter(i % (Alphabet.LATIN + 26)))
                caseCodes[i] = (byte) r.table(0, in.cases);
        digit = new char[11 * (positions ? 36 : 11)];
        for (int i = 0; i < digit.length / 11; i++)
            cumulative(weights(r, 10), digit, i * 11);
        extra = new int[r.uniform(0, 512)];
        for (int i = 0; i < extra.length; i++)
            extra[i] = r.uniform(0, 0x110000);
        rare = new char[extra.length + 2];
        cumulative(weights(r, extra.length + 1), rare, 0);
        root = weights(r, N);
        double sum = Arrays.stream(root).sum();
        for (int i = 0; i < N; i++)
            root[i] /= sum;
        // read the tree three times, trading some startup time for small temporary storage
        Range start = r.snapshot();
        Builder b = new Builder();
        b.visit(in, 0, 0, 0, 0);
        if (b.prefixSum(b.next) != nodes) throw new IOException("Tree size mismatch");
        odds = new double[b.wide ? 128 : 32];
        for (int q = -63; q <= 63; q++) {
            double v = q * step;
            if (curve != 0)
                v = Math.copySign(StrictMath.expm1(curve * Math.abs(v)) / curve, v);
            int index = (q + 16) & 127;
            if (index < odds.length) odds[index] = logistic(v);
        }
        b.makeCodes();
        in.rewind(start);
        b.visit(in, 0, 0, 0, 1);
        int size = b.prefixSum(b.cursor);
        spans = new Offsets(nodes, size);
        corrections = new byte[size];
        in.rewind(start);
        b.visit(in, 0, 0, 0, 2);
        int one = (int) (children.bounds(0) >>> 32);
        initialUnit = new double[one + 1];
        for (int i = 0; i < one; i++) first[label(i)] = (byte) (i + 1);
        cache = cacheKiB == 0 ? null : new Cache(cacheKiB * 1024, one);
        fallback = new Audit().checkAll();
    }

    // optional read-only acceleration
    // store full rows for the first letter, then just the changes to their descendants in a common unit
    // each descendant costs 13 bytes plus 9 per changed letter
    // allocate only complete lists that fit the requested budget, in breadth-first order
    private final class Cache {
        final double[] singles, data;
        final int[] start;
        final byte[] index;
        final int firstSparse;
        final int[] base;
        final long[] mask;
        final char[] edgeStart;

        Cache(int bytes, int one) {
            int rows = Math.min(bytes / (8 * N), one);
            singles = new double[rows * N];
            firstSparse = one + 1;
            int free = bytes - rows * N * 8 - 4, size = 0, lists = 0;
            // rank on a bitmap avoids searching the most highly branched parts of the context tree
            // use up to a third of the remaining budget for this, capped at the first two levels
            int two = (int) (children.bounds(one) >>> 32);
            int fast = Math.max(0, Math.min(two + 1, free / 60));
            free -= 20 * fast;
            base = new int[fast];
            mask = new long[fast * 2];
            for (int i = 0; i < fast; i++) {
                long edges = children.bounds(i);
                base[i] = (int) edges + 1;
                for (int j = (int) edges; j < (int) (edges >>> 32); j++) {
                    int x = label(j);
                    mask[2 * i + (x >>> 6)] |= 1L << x;
                }
            }
            // a direct edge index removes the select step on later levels
            // only add it if it fits comfortably, leaving most space for rows
            if (nodes <= 65535 && free >= 6 * (nodes + 1)) {
                edgeStart = new char[nodes + 1];
                free -= 2 * edgeStart.length;
                for (int i = 0; i < nodes; i++)
                    edgeStart[i+1] = (char) (children.bounds(i) >>> 32);
            } else edgeStart = null;
            for (int node = firstSparse; node < nodes && rows == one; node++) {
                int len = length(node) + 1;
                free -= 4 + 9 * len;
                if (free < 0) break;
                lists++;
                size += len;
            }
            data = new double[size];
            index = new byte[size];
            start = new int[lists + 1];
            for (int j = 0; j < lists; j++)
                start[j + 1] = start[j] + length(j + firstSparse) + 1;
        }

        int edge(int node, int x) {
            if (x < 0) return -1;
            int at = node << 1;
            long bit = 1L << x, word = mask[at + (x >>> 6)];
            if ((bit & word) == 0) return -1;
            return base[node] + Long.bitCount(word & (bit - 1))
                    + (x < 64 ? 0 : Long.bitCount(mask[at]));
        }

        int length(int node) {
            long bounds = spans.bounds(node);
            int count = 0;
            for (int i = (int) bounds; i < (int) (bounds >>> 32); count++) {
                i += correctionSize(i);
            }
            return count;
        }

        void store(int node, Scratch original) {
            if (node > 0 && node * N <= singles.length) {
                for (int x = 0; x < N; x++)
                    singles[(node - 1) * N + x] = original.p[x] / original.factor;
            }
            int list = node - firstSparse;
            if (list < 0 || list >= start.length - 1) return;
            int k = start[list];
            data[k++] = original.factor;
            long bounds = spans.bounds(node);
            for (int i = (int) bounds; i < (int) (bounds >>> 32);) {
                int pair = correction(i, i == (int) bounds);
                i += correctionSize(i);
                int x = pair >>> 7;
                index[k] = (byte) x;
                data[k++] = original.p[x] / original.factor;
            }
        }
    }

    private final class Builder {
        final int[] next = new int[18], cursor = new int[18];
        static final int PAIRS = N * 32;
        final int[] frequencies = new int[2 * PAIRS];
        boolean wide;

        int prefixSum(int[] a) {
            int sum = 0;
            for (int i = 0; i < a.length; i++) {
                int n = a[i];
                a[i] = sum;
                sum += n;
            }
            return sum;
        }

        void makeCodes() {
            // sort by frequency with a deterministic tie break
            // reuse this temporary array as an inverse mapping after finding the top pairs
            for (int group = 0; group < 2; group++) {
                int offset = group * PAIRS;
                for (int i = 0; i < SHORT; i++) {
                    int best = offset;
                    for (int j = offset + 1; j < offset + PAIRS; j++)
                        if (frequencies[j] > frequencies[best]) best = j;
                    frequencies[best] = -1;
                    int v = best - offset;
                    common[group * SHORT + i] = (char) (((v >>> 5) << 7) | (v & 31));
                }
                Arrays.fill(frequencies, offset, offset + PAIRS, -1);
                for (int i = 0; i < SHORT; i++) {
                    int pair = common[group * SHORT + i];
                    frequencies[offset + ((pair >>> 7) << 5) + (pair & 31)] = i;
                }
            }
        }

        void visit(Pack in, int depth, int lastLetter, int adjacent, int pass) throws IOException {
            if (depth > 16) throw new IOException("Excessive depth");
            int node = pass == 1 ? 0 : next[depth]++;
            if (depth != 0) {
                in.begin(depth);
                int n = in.exceptions(0, depth);
                for (int j = 0; j < n; j++) {
                    int x = in.symbol(0, j, lastLetter, depth);
                    int q = in.q(0, j, n, depth), pair = (x << 7) | ((q + 16) & 127);
                    int candidate = q >= -16 && q < 16 ? (j == 0 ? 0 : PAIRS) + (x << 5) + q + 16 : -1;
                    int code = candidate < 0 ? -1 : frequencies[candidate];
                    if (pass == 0) {
                        if (candidate >= 0) frequencies[candidate]++;
                        else wide = true;
                    } else if (pass == 1) cursor[depth] += code >= 0 ? 1 : q >= -16 && q < 16 ? 2 : 3;
                    else if (code >= 0) corrections[cursor[depth]++] = (byte) code;
                    else if (q >= -16 && q < 16) {
                        corrections[cursor[depth]++] = (byte) (SHORT + (x >>> 3));
                        corrections[cursor[depth]++] = (byte) ((x << 5) | (q + 16));
                    } else {
                        corrections[cursor[depth]++] = -1;
                        corrections[cursor[depth]++] = (byte) (pair >>> 8);
                        corrections[cursor[depth]++] = (byte) pair;
                    }
                }
            }
            int count = in.children(0, depth);
            if (pass == 2) {
                spans.set(node + 1, cursor[depth]);
                children.set(node + 1, next[depth + 1] - 1 + count);
            }
            int last = 0;
            for (int i = 0; i < count; i++) {
                int x = last + in.label(0, i, adjacent);
                if (x > N) throw new IOException("Bad label");
                if (pass == 2) {
                    int pos = next[depth + 1] - 1;
                    labels[pos / 9] |= (long) x << (7 * (pos % 9));
                }
                last = x + 1;
                visit(in, depth + 1, depth == 0 ? x : lastLetter, x, pass);
            }
        }
    }

    // mutable state shared by all symbols in one packet
    static final class Scratch {
        final double[] p = new double[N];
        final char[] cuts = new char[S];
        final byte[] touched = new byte[N];
        double factor;
        int node;
        int cut(int i, double sum) {
            return i + (int) (sum * factor + 0.5);
        }
        void expand(int scale) {
            double sum = 0;
            for (int i = 0; i < N; i++) {
                cuts[i] = (char) cut(i, sum);
                sum += p[i];
            }
            cuts[N] = (char) scale;
        }
    }

    // nine 7-bit labels fit in a machine word
    // in breadth-first order, edge i leads to node i+1
    // within one parent the labels are sorted
    int label(int i) {
        return (int) (labels[i / 9] >>> (7 * (i % 9))) & 127;
    }

    private int child(int node, int x) {
        if (cache != null && node < cache.base.length) return cache.edge(node, x);
        int lo, hi;
        if (cache != null && cache.edgeStart != null) {
            lo = cache.edgeStart[node];
            hi = cache.edgeStart[node + 1];
        } else {
            long edges = children.bounds(node);
            lo = (int) edges;
            hi = (int) (edges >>> 32);
        }
        while (hi - lo > 6) {
            int mid = (hi + lo) >>> 1, y = label(mid);
            if (x == y) return mid + 1;
            if (x < y) hi = mid;
            else lo = mid + 1;
        }
        while (lo < hi) {
            int y = label(lo++);
            if (x == y) return lo;
            if (x < y) break;
        }
        return -1;
    }

    private int correctionSize(int pos) {
        int tag = corrections[pos] & 255;
        return tag < SHORT ? 1 : tag == 255 ? 3 : 2;
    }

    // each pair packs the symbol above a seven-bit log-odds index
    private int correction(int pos, boolean firstInList) {
        int tag = corrections[pos] & 255;
        if (tag < SHORT)
            return common[tag + (firstInList ? 0 : SHORT)];
        if (tag == 255)
            return (corrections[pos + 1] << 8) | (corrections[pos + 2] & 255);
        int value = ((tag - SHORT) << 8) | (corrections[pos + 1] & 255);
        return ((value >>> 5) << 7) | (value & 31);
    }

    void exact(byte[] history, int end, Scratch scratch) {
        double[] p = scratch.p;
        System.arraycopy(root, 0, p, 0, N);
        int node = 0;
        scratch.factor = 1;
        while (end > 0) {
            node = child(node, history[--end]);
            if (node < 0) break;
            long bounds = spans.bounds(node);
            int i = (int) bounds, limit = (int) (bounds >>> 32);
            if (i == limit) continue;
            double left = 1, residual = 1;
            while (i < limit) {
                int pair = correction(i, i == (int) bounds);
                i += correctionSize(i);
                int x = pair >>> 7;
                double mass = left * odds[pair & 127];
                residual -= p[x];
                left -= mass;
                p[x] = -mass;
            }
            scratch.factor *= left / residual;
            for (int x = 0; x < N; x++)
                p[x] = p[x] < 0 ? -p[x] : p[x] * left / residual;
        }
        cumulative(p, scratch.cuts, 0);
    }

    // uniformly rescaling the unspecified letters can be deferred
    // keep p[x] in a common unit and write only the explicitly corrected entries
    void sparse(byte[] history, int end, Scratch s) {
        double[] p = s.p;
        double unit = 1;
        int node = 0;
        int child = end > 0 && history[end - 1] >= 0 ? first[history[--end]] : 0;
        if (cache != null && child > 0 && child * N <= cache.singles.length) {
            System.arraycopy(cache.singles, (child - 1) * N, p, 0, N);
            node = child;
            unit = initialUnit[node];
            child = end > 0 ? child(node, history[--end]) : -1;
            while (child > 0 && child - cache.firstSparse < cache.start.length - 1) {
                int list = child - cache.firstSparse;
                int from = cache.start[list], to = cache.start[list + 1];
                unit = cache.data[from++];
                for (int j = from; j < to; j++) p[cache.index[j]] = cache.data[j];
                node = child;
                child = end > 0 ? child(node, history[--end]) : -1;
            }
        } else {
            System.arraycopy(root, 0, p, 0, N);
        }
        for (; child > 0; child = end > 0 ? child(node, history[--end]) : -1) {
            node = child;
            long bounds = spans.bounds(node);
            int i = (int) bounds, limit = (int) (bounds >>> 32);
            if (i == limit) continue;
            // the first context usually has the longest correction list
            // its scale is already known, so no second pass over touched positions is needed for it
            if (node < initialUnit.length) {
                unit = initialUnit[node];
                double remaining = 1 / unit;
                while (i < limit) {
                    int pair = correction(i, i == (int) bounds);
                    i += correctionSize(i);
                    double mass = remaining * odds[pair & 127];
                    remaining -= mass;
                    p[pair >>> 7] = mass;
                }
                continue;
            }
            double left = 1, residual = 1;
            int k = 0;
            while (i < limit) {
                int pair = correction(i, i == (int) bounds);
                i += correctionSize(i);
                int x = pair >>> 7;
                double mass = left * odds[pair & 127];
                residual -= p[x] * unit;
                left -= mass;
                p[x] = mass;
                s.touched[k++] = (byte) x;
            }
            unit *= left / residual;
            double inverse = 1 / unit;
            while (k > 0) p[s.touched[--k]] *= inverse;
        }
        s.node = node;
        s.factor = unit * (scale - N);
    }

    // the sparse update changes rounding order.
    // remember contexts where this changes a cumulative cut so encoding and decoding use the exact update
    private final class Audit {
        final byte[] path = new byte[17];
        final Scratch original = new Scratch(), quick = new Scratch();
        int[] exceptions = new int[8];
        int count;

        int[] checkAll() {
            Arrays.fill(path, (byte) -1);
            walk(0, 0);
            Arrays.sort(exceptions, 0, count);
            return Arrays.copyOf(exceptions, count);
        }

        void walk(int node, int depth) {
            exact(path, path.length, original);
            if (depth == 1) initialUnit[node] = original.factor;
            if (cache != null) cache.store(node, original);
            sparse(path, path.length, quick);
            if (quick.node != node) throw new IllegalStateException("Context mismatch");
            quick.expand(scale);
            if (!Arrays.equals(original.cuts, quick.cuts)) {
                if (count == exceptions.length) exceptions = Arrays.copyOf(exceptions, count * 2);
                exceptions[count++] = node;
            }
            long edges = children.bounds(node);
            int at = path.length - depth - 1;
            for (int i = (int) edges; i < (int) (edges >>> 32); i++) {
                path[at] = (byte) label(i);
                walk(i + 1, depth + 1);
            }
            path[at] = -1;
        }
    }

    boolean requiresExact(int node) {
        for (int id : fallback) if (id == node) return true;
        return false;
    }

    int symbol(Coder coder, int x, byte[] history, int end, Scratch s) {
        sparse(history, end, s);
        if (requiresExact(s.node)) exact(history, end, s);
        else if (scale == 65536 && coder instanceof Packet packet) return packet.folded(x, s);
        else s.expand(scale);
        return coder.symbol(x, s.cuts, 0, N);
    }
}
