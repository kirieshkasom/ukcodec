import java.io.*;
import java.nio.file.*;
import java.util.*;
import static java.lang.Math.*;
public class Train {
    static final int N = Alphabet.N;
    final double[] cases = new double[Model.CASES * 2], digits = new double[110], rare = new double[0x110000];
    final List<Input> inputs = new ArrayList<>();
    final ArrayList<Node> tree = new ArrayList<>();
    int maxDepth, extras, iterations;
    double refinePrior;
    final int reselection = Integer.getInteger("reselect", 0);
    final double curve = Double.parseDouble(System.getProperty("curve", "0"));
    long quantize(double odds) {
        return round((curve == 0 ? odds : copySign(log1p(curve * abs(odds)) / curve, odds)) / step);
    }
    final boolean positions = Boolean.getBoolean("positions");
    final double[] byPosition = new double[360];
    void digitCounts() throws IOException {
        Arrays.fill(byPosition, 1);
        try (var lines = Files.lines(Path.of("work/short.txt"))) {
            lines.forEach(s -> {
                for (int i = 0; i < s.length();) {
                    if (Alphabet.id(s.charAt(i)) != Alphabet.DIGIT) {
                        i++;
                        continue;
                    }
                    int j = i;
                    while (j < s.length() && Alphabet.id(s.charAt(j)) == Alphabet.DIGIT)
                        j++;
                    int n = min(j - i, 8), base = n * (n - 1) / 2;
                    for (int k = 0; k < j - i; k++)
                        byPosition[(base + min(k, 7)) * 10 + s.charAt(i + k) - '0']++;
                    i = j;
                }
            });
        }
    }
    CaseTable.Prefix prefixes;
    final List<Node> active = new ArrayList<>();
    double prior, step, min, branch;
    double[] root;
    int[] extra;
    class Input {
        final double weight;
        final java.nio.ByteBuffer buf;
        int depth, edge;
        Input(String spec) throws IOException {
            String[] parts = spec.split(":");
            weight = Double.parseDouble(parts[1]);
            buf = java.nio.ByteBuffer.wrap(Files.readAllBytes(Path.of("work/" + parts[0] + ".counts")));
            for (double[] a : new double[][] { cases, digits, rare })
                for (int i = 0; i < a.length; i++)
                    a[i] += weight * buf.getInt();
            advance();
        }
        void advance() {
            depth = buf.hasRemaining() ? buf.get() : -1;
            if (depth >= 0)
                edge = buf.get();
        }
        void add(double[] f) {
            for (int x; (x = buf.get() & 255) != 255;)
                f[x] += buf.getInt() * weight;
            advance();
        }
        void skip(int d) {
            while (depth > d) {
                while (buf.get() != (byte) 255)
                    buf.position(buf.position() + 4);
                advance();
            }
        }
    }
    static class Node {
        int edge, end, k;
        boolean keep;
        double score;
        byte[] ids, q;
        float[] gain;
        byte[] symbols, selected;
        float[] histogram;
        double[] fitted, delta;
        Node parent;
        int depth;
    }
    final double[][] freq = new double[16][N], prob = new double[16][N];
    final byte[] ids = new byte[N], quant = new byte[N];
    final float[] gains = new float[N];
    final boolean[] assigned = new boolean[N];
    void fit(Node node, double[] f, double[] back, double total) {
        Arrays.fill(assigned, false);
        double remaining = total, base = 1;
        int k = 0;
        while (k < N - 1 && remaining > min * .02) {
            double best = min * .015;
            int winner = -1;
            for (int x = 0; x < N; x++)
                if (!assigned[x]) {
                    double a = f[x], b = remaining - a, expected = remaining * back[x] / base;
                    if (expected <= 0 || expected >= remaining)
                        continue;
                    double gain = (a == 0 ? 0 : a * log(a / expected))
                            + (b <= 0 ? 0 : b * log(b / (remaining - expected)));
                    if (gain > best) {
                        best = gain;
                        winner = x;
                    }
                }
            if (winner < 0)
                break;
            int x = winner;
            assigned[x] = true;
            ids[k] = (byte) x;
            double a = f[x] + prior * back[x], b = remaining - f[x] + prior * (base - back[x]);
            quant[k] = (byte) Math.clamp(quantize(log(a / b)), -63, 63);
            gains[k++] = (float) best;
            remaining -= f[x];
            base -= back[x];
        }
        node.ids = Arrays.copyOf(ids, k);
        node.q = Arrays.copyOf(quant, k);
        node.gain = Arrays.copyOf(gains, k);
    }
    void grow(int d, int edge) {
        double[] f = freq[d], p = prob[d];
        Arrays.fill(f, 0);
        int mask = 0;
        for (int j = 0; j < inputs.size(); j++) {
            Input input = inputs.get(j);
            if (input.depth == d && input.edge == edge) {
                mask |= 1 << j;
                input.add(f);
            }
        }
        double total = 0;
        for (double v : f)
            total += v;
        if (d == 0)
            min = total / 1350000;
        if (total < min) {
            for (int j = 0; j < inputs.size(); j++)
                if ((mask >> j & 1) != 0)
                    inputs.get(j).skip(d);
            return;
        }
        Node node = new Node();
        node.edge = edge;
        tree.add(node);
        if (d == 0) {
            root = p;
            for (int x = 0; x < N; x++)
                p[x] = (f[x] + 1) / (total + N);
        } else {
            double[] back = prob[d - 1];
            for (int x = 0; x < N; x++)
                p[x] = (f[x] + prior * back[x]) / (total + prior);
            fit(node, f, back, total);
            if (iterations > 0) {
                node.depth = d;
                int n = 0;
                for (double v : f)
                    if (v > 0)
                        n++;
                node.histogram = new float[n];
                node.symbols = new byte[n];
                for (int x = 0; x < N; x++)
                    if (f[x] > 0) {
                        node.histogram[--n] = (float) f[x];
                        node.symbols[n] = (byte) x;
                    }
            }
        }
        if (d == maxDepth) {
            for (int j = 0; j < inputs.size(); j++)
                if ((mask >> j & 1) != 0)
                    inputs.get(j).skip(d);
        } else
            while (true) {
                int next = N + 1;
                for (int j = 0; j < inputs.size(); j++)
                    if ((mask >> j & 1) != 0) {
                        Input input = inputs.get(j);
                        if (input.depth == d + 1)
                            next = min(next, input.edge);
                    }
                if (next > N)
                    break;
                grow(d + 1, next);
            }
        node.end = tree.size();
    }
    int prune(double price) {
        int count = 1;
        for (int i = tree.size() - 1; i > 0; i--) {
            Node n = tree.get(i);
            double sum = 0, best = 0;
            n.k = 0;
            for (int k = 0; k < n.gain.length; k++) {
                sum += n.gain[k] - price;
                if (sum > best) {
                    best = sum;
                    n.k = k + 1;
                }
            }
            for (int j = i + 1; j < n.end; j = tree.get(j).end)
                best += tree.get(j).score;
            n.score = max(0, best - price * branch);
            n.keep = n.score > 0;
        }
        for (int i = 1; i < tree.size();) {
            if (tree.get(i).keep) {
                count++;
                i++;
            } else
                i = tree.get(i).end;
        }
        return count;
    }
    void choose(Node n, double[] h, double[] back, double total) {
        Arrays.fill(assigned, false);
        double base = 1;
        for (int j = 0; j < n.k; j++) {
            double best = -1;
            int winner = -1;
            for (int x = 0; x < N; x++)
                if (!assigned[x]) {
                    double a = max(0, h[x]) + refinePrior * back[x], b = max(0, total - a);
                    double expected = total * back[x] / base;
                    double gain = (a > 0 ? a * log(a / expected) : 0)
                            + (b > 0 ? b * log(b / max(1e-20, total - expected)) : 0);
                    if (gain > best) {
                        best = gain;
                        winner = x;
                    }
                }
            if (winner < 0)
                for (int x = 0; x < N; x++)
                    if (!assigned[x]) {
                        winner = x;
                        break;
                    }
            assigned[winner] = true;
            n.selected[j] = (byte) winner;
            total -= max(0, h[winner]) + refinePrior * back[winner];
            base -= back[winner];
        }
    }
    void refine() {
        active.clear();
        Node[] stack = new Node[16];
        stack[0] = tree.getFirst();
        stack[0].fitted = root;
        for (int i = 1; i < tree.size();) {
            Node n = tree.get(i);
            if (!n.keep) {
                i = n.end;
                continue;
            }
            stack[n.depth] = n;
            n.parent = stack[n.depth - 1];
            if (n.fitted == null) {
                n.fitted = new double[N];
                n.delta = new double[N];
            }
            if (reselection > 0) {
                if (n.selected == null)
                    n.selected = n.ids.clone();
                else
                    System.arraycopy(n.ids, 0, n.selected, 0, n.ids.length);
            } else
                n.selected = n.ids;
            Arrays.fill(n.delta, 0);
            active.add(n);
            i++;
        }
        for (int pass = 0; pass <= iterations; pass++) {
            for (Node n : active) {
                double[] back = n.parent.fitted, p = n.fitted, h = n.delta;
                for (int i = 0; i < n.symbols.length; i++)
                    h[n.symbols[i]] += n.histogram[i];
                double total = refinePrior;
                for (int x = 0; x < N; x++)
                    total += max(0, h[x]);
                if (pass > 0 && pass <= reselection)
                    choose(n, h, back, total);
                double mass = total, base = 1;
                for (int j = 0; j < n.k; j++) {
                    int x = n.selected[j];
                    double a = max(0, h[x]) + refinePrior * back[x];
                    mass -= a;
                    base -= back[x];
                    p[x] = -a / total;
                    if (pass == iterations)
                        n.q[j] = (byte) Math.clamp(quantize(log(a / max(1e-20, mass))), -63, 63);
                }
                for (int x = 0; x < N; x++) {
                    if (p[x] < 0)
                        p[x] = -p[x];
                    else
                        p[x] = back[x] * (mass / total) / base;
                }
                Arrays.fill(h, 0);
            }
            if (pass == iterations)
                break;
            for (int i = active.size() - 1; i >= 0; i--) {
                Node n = active.get(i), parent = n.parent;
                if (parent.depth == 0)
                    continue;
                double[] h = n.delta, back = parent.fitted;
                double total = 0, base = 1;
                for (int x = 0; x < N; x++) {
                    parent.delta[x] += h[x];
                    total += h[x];
                }
                for (int j = 0; j < n.symbols.length; j++) {
                    h[n.symbols[j]] += n.histogram[j];
                    total += n.histogram[j];
                }
                for (int j = 0; j < n.k; j++) {
                    int x = n.selected[j];
                    total -= h[x];
                    base -= back[x];
                }
                for (int j = 0; j < n.k; j++) {
                    int x = n.selected[j];
                    double correction = total * back[x] / base - h[x];
                    parent.delta[x] += correction;
                }
                for (int j = 0; j < n.symbols.length; j++)
                    h[n.symbols[j]] -= n.histogram[j];
            }
        }
    }
    void write(Model.Pack out, int i, int d, int lastLetter) {
        Node node = tree.get(i);
        if (i > 0) {
            out.begin(d);
            out.exceptions(node.k, d);
            for (int j = 0; j < node.k; j++) {
                out.symbol((iterations == 0 ? node.ids : node.selected)[j], j, lastLetter, d);
                out.q(node.q[j], j, node.k, d);
            }
        }
        int children = 0;
        for (int j = i + 1; j < node.end; j = tree.get(j).end)
            if (tree.get(j).keep)
                children++;
        out.children(children, d);
        int last = 0;
        for (int j = i + 1; j < node.end; j = tree.get(j).end) {
            Node child = tree.get(j);
            if (!child.keep)
                continue;
            out.label(child.edge - last, last, node.edge);
            last = child.edge + 1;
            write(out, j, d + 1, d == 0 ? child.edge : lastLetter);
        }
    }
    static void weights(Range r, double[] f) {
        double total = Arrays.stream(f).sum();
        for (double v : f)
            r.uniform((int) Math.clamp(round(-log(v / total) / .16), 0, 127), 128);
    }
    byte[] pack(double price) {
        int nodes = prune(price);
        if (iterations > 0)
            refine();
        Model.Pack out = new Model.Pack(null);
        Range r = out.r;
        r.uniform(positions ? 0x554d : Boolean.getBoolean("eos") ? 0x554c : 0x554b, 65536);
        r.uniform(nodes, 1 << 20);
        r.uniform((int) round(step * 100), 256);
        if (out.mode >= 5)
            r.uniform((int) round(curve * 100), 256);
        CaseTable.store(prefixes, r);
        for (int i = 0; i < Model.CASES; i++)
            if (Alphabet.letter(i % N)) {
                double odds = (cases[2 * i] + 1) / (cases[2 * i + 1] + 1);
                r.table((int) Math.clamp(32 + round(log(odds) / .4), 0, 64), out.cases);
            }
        double[] numbers = positions ? byPosition : digits;
        for (int i = 0; i < numbers.length; i += 10)
            weights(r, Arrays.copyOfRange(numbers, i, i + 10));
        r.uniform(extras, 512);
        double[] f = new double[extras + 1];
        f[extras] = Arrays.stream(rare).sum();
        for (int j = 0; j < extras; j++) {
            r.uniform(extra[j], 0x110000);
            f[j] = rare[extra[j]];
            f[extras] -= f[j];
        }
        weights(r, f);
        weights(r, root);
        write(out, 0, 0, 0);
        return r.finish();
    }
    void run(String[] args) throws IOException {
        maxDepth = Integer.parseInt(args[1]);
        prior = Double.parseDouble(args[2]);
        step = Double.parseDouble(args[3]);
        branch = Double.parseDouble(args[4]);
        extras = Integer.parseInt(args[5]);
        iterations = Integer.parseInt(System.getProperty("passes", "0"));
        refinePrior = Double.parseDouble(System.getProperty("pseudo", "5"));
        for (int i = 6; i < args.length; i++)
            inputs.add(new Input(args[i]));
        extra = java.util.stream.IntStream.range(0, rare.length).filter(i -> rare[i] > 0).boxed()
                .sorted(Comparator.comparingDouble(i -> -rare[i])).limit(extras).mapToInt(i -> i).toArray();
        extras = extra.length;
        if (positions)
            digitCounts();
        prefixes = CaseTable.train(Integer.getInteger("case", 0));
        grow(0, 0);
        for (Input input : inputs)
            if (input.depth != -1)
                throw new AssertionError();
        System.out.println(args[0] + " candidate nodes " + tree.size());
        for (String size : System.getProperty("sizes", "64").split(",")) {
            int budget = Integer.parseInt(size) * 1024;
            double lo = 0, hi = min * 1000;
            byte[] best = null;
            for (int i = 0; i < 24; i++) {
                double price = (lo + hi) / 2;
                byte[] bytes = pack(price);
                if (bytes.length <= budget) {
                    if (best == null || bytes.length > best.length)
                        best = bytes;
                    hi = price;
                    if (bytes.length == budget)
                        break;
                } else
                    lo = price;
            }
            if (best == null)
                throw new IllegalStateException("Budget too small");
            Path path = Path.of(args[0] + "-" + size + ".uk");
            Files.write(path, best);
            System.out.printf("%s %d bytes %d contexts%n", path, best.length, new Model(path).nodes);
        }
    }
    public static void main(String[] args) throws Exception {
        new Train().run(args);
    }
}
