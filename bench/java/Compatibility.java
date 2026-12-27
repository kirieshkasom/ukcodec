import java.io.*;
import java.lang.reflect.*;
import java.net.*;
import java.nio.file.*;
import java.util.*;
final class Compatibility {
    static Object field(Object o, String name) throws ReflectiveOperationException {
        var f = o.getClass().getDeclaredField(name);
        f.setAccessible(true);
        return f.get(o);
    }
    static void check(boolean ok, String what) {
        if (!ok) throw new AssertionError(what);
    }
    final Model m;
    final int[] base, row;
    final long[] masks;
    final char[] cdf;
    final byte[] path = new byte[17];
    final Model.Scratch scratch = new Model.Scratch();
    int contexts, prefixes;
    Compatibility(Object old, UkrainianCodec codec) throws Exception {
        Object ref = field(old, "m");
        m = (Model) field(codec, "model");
        base = (int[]) field(ref, "base");
        row = (int[]) field(ref, "row");
        masks = (long[]) field(ref, "masks");
        cdf = (char[]) field(ref, "cdf");
        check(base.length == m.nodes, "context count");
        for (String key : List.of("positions", "eos", "extra", "digit", "rare"))
            check(Objects.deepEquals(field(ref, key), field(m, key)), key);
        var caseSplit = (char[]) field(ref, "caseSplit");
        for (int i = 0; i < caseSplit.length; i++)
            if (Alphabet.letter(i % Model.N))
                check(caseSplit[i] == m.caseSplit(i / Model.N, i % Model.N), "case channel");
        Arrays.fill(path, (byte) -1);
        walk(0, 0, 0);
        check(contexts == base.length, "missed a context");
        Object before = field(ref, "prefixes");
        check((before == null) == (m.prefixes == null), "case model presence");
        if (before != null) {
            int[] first = (int[]) field(before, "base");
            inspectCase(0, 0, first, (long[]) field(before, "mask"), (char[]) field(before, "split"),
                    (Offsets) field(m.prefixes, "children"), (byte[]) field(m.prefixes, "labels"),
                    (byte[]) field(m.prefixes, "quant"), (char[]) field(m.prefixes, "split"));
            check(prefixes == first.length, "case prefix count");
        }
    }
    void walk(int before, int node, int depth) {
        contexts++;
        m.sparse(path, path.length, scratch);
        check(scratch.node == node, "context lookup");
        if (m.requiresExact(node)) m.exact(path, path.length, scratch);
        else scratch.expand(65536);
        check(Arrays.equals(cdf, row[before], row[before] + Model.S,
                            scratch.cuts, 0, Model.S), "cumulative probabilities");
        long bounds = m.children.bounds(node);
        int i = (int) bounds, end = (int) (bounds >>> 32), next = base[before];
        int at = path.length - depth - 1;
        for (int x = 0; x <= Alphabet.N; x++) {
            if ((masks[2 * before + (x >>> 6)] & (1L << x)) == 0) continue;
            check(i < end && m.label(i) == x, "child label");
            path[at] = (byte) x;
            walk(next++, ++i, depth + 1);
        }
        check(i == end, "child count");
        path[at] = -1;
    }
    void inspectCase(int before, int node, int[] first, long[] mask, char[] oldSplit,
            Offsets children, byte[] labels, byte[] quant, char[] split) {
        prefixes++;
        check(oldSplit[before] == (quant[node] == 0 ? 0 : split[quant[node]-1]), "case boundary");
        long bounds = children.bounds(node);
        int i = (int) bounds, end = (int) (bounds >>> 32), next = first[before];
        for (int x = 0; x <= 33; x++) {
            if ((mask[before] & (1L << x)) == 0) continue;
            check(i < end && labels[i] == x, "case edge");
            inspectCase(next++, ++i, first, mask, oldSplit, children, labels, quant, split);
        }
        check(i == end, "case child count");
    }
    public static void main(String[] args) throws Exception {
        URL jar = Path.of("build/dense.jar").toUri().toURL();
        var dev = Files.readAllLines(Path.of("work/dev.txt"));
        try (var loader = new URLClassLoader(new URL[]{jar}, ClassLoader.getPlatformClassLoader())) {
            var original = loader.loadClass("UkrainianCodec");
            Method id = loader.loadClass("Alphabet").getDeclaredMethod("id", int.class);
            id.setAccessible(true);
            for (int cp = 0; cp <= 0x10ffff; cp++) {
                if (cp >= 0xd800 && cp <= 0xdfff) continue;
                check(Alphabet.id(cp) == (int) id.invoke(null, cp), "alphabet mapping");
            }
            Method encode = original.getMethod("encode", String.class);
            Method decode = original.getMethod("decode", byte[].class);
            System.out.println("tier_kib,cache_kib,contexts,intervals,prefix_nodes,exact_fallbacks,dev_messages,identical_packets,dev_bytes");
            for (int k : new int[]{8, 16, 32, 64, 128}) {
                Path path = Path.of("models/uk-" + k + ".uk");
                Object dense = original.getConstructor(Path.class).newInstance(path);
                for (int cache : k == 64 ? new int[]{0, 240, 400} : new int[]{0}) {
                    var c = new UkrainianCodec(path, cache);
                    var audit = new Compatibility(dense, c);
                    int same = 0, total = 0;
                    for (String s : dev) {
                        byte[] a = (byte[]) encode.invoke(dense, s), b = c.encode(s);
                        check(Arrays.equals(a, b), "packet bytes");
                        check(s.equals(c.decode(a)) && s.equals(decode.invoke(dense, b)), "cross-decoding");
                        same++;
                        total += b.length;
                    }
                    System.out.printf("%d,%d,%d,%d,%d,%d,%d,%d,%d%n", k, cache, audit.contexts,
                            audit.contexts * Model.N, audit.prefixes, audit.m.fallback.length,
                            dev.size(), same, total);
                }
            }
        }
    }
}
