import java.io.*;
import java.nio.file.*;
import java.lang.management.ManagementFactory;
import java.util.*;
import java.util.function.*;
import static java.nio.charset.StandardCharsets.UTF_8;
public final class Bench {
    record Codec(String name, int tier, long file, Object instance, Function<String, byte[]> encode,
            Function<byte[], String> decode) implements AutoCloseable {
        public void close() {
            if (instance instanceof Zstd z)
                z.close();
        }
        long nativeBytes() {
            if (instance instanceof Unishox2 u) return u.nativeBytes();
            return instance instanceof Zstd z ? z.nativeBytes() : 0;
        }
        boolean supported(String s) {
            return !name.equals("CP1251") || ((Cp1251) instance).supports(s);
        }
    }
    private record Level(int number, long bytes) {}
    private static Map<Integer, Level> zstdLevels() throws IOException {
        Map<Integer, Level> best = new HashMap<>();
        var lines = Files.readAllLines(Path.of("results/zstd-dev.csv"));
        for (String line : lines.subList(1, lines.size())) {
            String[] fields = line.split(",");
            int tier = Integer.parseInt(fields[0]);
            Level candidate = new Level(Integer.parseInt(fields[2]), Long.parseLong(fields[3]));
            best.merge(tier, candidate, (a, b) -> a.bytes <= b.bytes ? a : b);
        }
        return best;
    }
    static List<CodecFactory> choices() throws IOException {
        var levels = zstdLevels();
        List<CodecFactory> list = new ArrayList<>();
        list.add(() -> new Codec("UTF-8", 0, 0, null, s -> s.getBytes(UTF_8), b -> new String(b, UTF_8)));
        for (String name : List.of("CP1251", "CP1251-escape"))
            list.add(() -> {
                var c = new Cp1251();
                return new Codec(name, 0, 0, c, c::encode, c::decode);
            });
        list.add(() -> {
            Path path = Path.of("models/huffman.bin");
            var c = new Huffman(path);
            return new Codec("Huffman", 0, Files.size(path), c, c::encode, c::decode);
        });
        list.add(() -> {
            var u = new Unishox2();
            return new Codec("Unishox2", 0, 0, u, u::encode, u::decode);
        });
        for (int tier : new int[] { 8, 16, 32, 64, 128 }) {
            list.add(() -> {
                Path path = Path.of("models/uk-" + tier + ".uk");
                var c = new UkrainianCodec(path);
                return new Codec("Range", tier, Files.size(path), c, c::encode, c::decode);
            });
            Level best = levels.get(tier);
            if (best == null)
                throw new IllegalStateException("Missing zstd scores for " + tier + " KiB");
            int[] picks = best.number == 3 ? new int[]{3} : new int[]{3, best.number};
            for (int level : picks) {
                for (boolean minimal : new boolean[] {false, true})
                    list.add(() -> {
                        Path path = Path.of("models/zstd-" + tier + ".dict");
                        var c = new Zstd(path, level, minimal);
                        return new Codec((minimal ? "zstd-min-" : "zstd-") + level, tier,
                                Files.size(path), c, c::encode, c::decode);
                    });
            }
        }
        return list;
    }
    interface CodecFactory {
        Codec get() throws Exception;
    }
    static final com.sun.management.ThreadMXBean bean = (com.sun.management.ThreadMXBean) ManagementFactory
            .getThreadMXBean();
    static long allocated() {
        return bean.getCurrentThreadAllocatedBytes();
    }
    static record Batch(byte[][] packets, double enc, double dec, double allocEnc, double allocDec) {
    }
    static Batch measure(Codec codec, String[] input) {
        int n = input.length;
        byte[][] packets = new byte[n][];
        String[] decoded = new String[n];
        long a = allocated(), t = System.nanoTime();
        for (int i = 0; i < n; i++)
            packets[i] = codec.encode.apply(input[i]);
        long te = System.nanoTime() - t, b = allocated();
        t = System.nanoTime();
        for (int i = 0; i < n; i++)
            decoded[i] = codec.decode.apply(packets[i]);
        long td = System.nanoTime() - t, c = allocated();
        for (int i = 0; i < n; i++)
            if (!input[i].equals(decoded[i]))
                throw new AssertionError(codec.name + " failed round trip at " + i);
        return new Batch(packets, (double) te / n, (double) td / n, (double) (b - a) / n,
                (double) (c - b) / n);
    }
    static class Totals {
        long chars, bytes, fit, fitChars, bins, packedChars, packed;
        int left;
        final int[] sizes = new int[4096];
        int count;
        void add(int length, int size) {
            count++;
            chars += length;
            bytes += size;
            sizes[size]++;
            if (size <= 200) {
                fit++;
                fitChars += length;
            }
            if (size < 200) {
                if (size + 1 > left) {
                    bins++;
                    left = 200;
                }
                left -= size + 1;
                packedChars += length;
                packed++;
            }
        }
        int percentile(double p) {
            int cumulative = 0;
            for (int i = 0; i < sizes.length; i++) {
                cumulative += sizes[i];
                if (cumulative >= count * p)
                    return i;
            }
            throw new AssertionError();
        }
        void print(PrintWriter out, String split, String slice, Codec c, int eligible) {
            if (count == 0)
                return;
            out.printf("%s,%s,%s,%d,%d,%d,%d,%d,%d,%.7f,%.4f,%d,%d,%d,%d,%.5f,%d,%.4f,%d,%d,%.4f%n", split,
                    slice, c.name, c.tier, c.file, eligible, count, chars, bytes, 8. * bytes / chars,
                    (double) bytes / count, percentile(.5), percentile(.95), percentile(1), fit,
                    100. * fit / eligible, fitChars, 200. * chars / bytes, packed, bins,
                    bins == 0 ? 0 : (double) packedChars / bins);
        }
    }
    static int bucket(int n) {
        return n < 50 ? 1 : n < 100 ? 2 : n < 150 ? 3 : 4;
    }
    static int length(String s) {
        return s.codePointCount(0, s.length());
    }
    static int link(String s) {
        return s.contains("http:
    }
    static void report(PrintWriter out, String split, Codec c, String[] full, String[] selected,
            Batch result) {
        String[] slices = { "all", "20-49", "50-99", "100-149", "150-200", "URL", "no_URL" };
        int[] eligible = new int[slices.length];
        Totals[] totals = new Totals[slices.length];
        Arrays.setAll(totals, i -> new Totals());
        for (String s : full) {
            eligible[0]++;
            eligible[bucket(length(s))]++;
            eligible[link(s)]++;
        }
        for (int i = 0; i < selected.length; i++) {
            int n = length(selected[i]), size = result.packets[i].length;
            totals[0].add(n, size);
            totals[bucket(n)].add(n, size);
            totals[link(selected[i])].add(n, size);
        }
        for (int i = 0; i < slices.length; i++)
            totals[i].print(out, split, slices[i], c, eligible[i]);
        out.flush();
    }
    static String[] select(Codec c, String[] source) {
        return Arrays.stream(source).filter(c::supported).toArray(String[]::new);
    }
    static double median(double[] data) {
        Arrays.sort(data);
        return data[data.length / 2];
    }
    static PrintWriter csv(String name, String header) throws IOException {
        var out = new PrintWriter(Files.newBufferedWriter(Path.of("results/" + name + ".csv")));
        out.println(header);
        return out;
    }
    static String[] messages(String split) throws IOException {
        var lines = Files.readAllLines(Path.of("work/" + split + ".txt"));
        Collections.shuffle(lines, new Random(300));
        return lines.toArray(String[]::new);
    }
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        String split = args[0];
        if (!Set.of("dev", "test", "dialogue").contains(split))
            throw new IllegalArgumentException("dev|test|dialogue");
        var choices = choices();
        String[] dev = messages("dev");
        String[] target = split.equals("dev") ? dev : messages(split);
        int runs = split.equals("dev") ? 7 : 1;
        try (var sizes = csv(split,
                "split,slice,codec,tier_kib,file_bytes,eligible,encoded,chars,bytes,bits_per_char,mean_bytes,"
                        + "p50_bytes,p95_bytes,max_bytes,fit,fit_pct_all,fit_chars,equivalent_chars_per_200B,packable,containers,packed_chars_per_200B");
                var resources = csv(split + "-resources",
                        "split,codec,tier_kib,file_bytes,java_retained_B,native_retained_B,total_retained_B,"
                        + "alloc_encode_B,alloc_decode_B,encode_ns,decode_ns,warmup_messages,measured_messages,rounds");
                var times = csv(split + "-times", "split,codec,tier_kib,round,encode_ns,decode_ns")) {
            for (var factory : choices) {
                try (Codec codec = factory.get()) {
                    benchmark(codec, dev, target, runs, split, sizes, resources, times);
                }
            }
        }
    }
    private static void benchmark(Codec c, String[] dev, String[] target, int runs, String split,
                                  PrintWriter sizes, PrintWriter resources, PrintWriter times) throws Exception {
        String[] warm = select(c, dev);
        String[] input = target == dev ? warm : select(c, target);
        int reps = Math.max(2, (40000 + warm.length - 1) / warm.length);
        for (int i = 0; i < reps; i++)
            measure(c, warm);
        double[] enc = new double[runs], dec = new double[runs], ae = new double[runs],
                ad = new double[runs];
        Batch result = null;
        for (int i = 0; i < runs; i++) {
            result = measure(c, input);
            enc[i] = result.enc;
            dec[i] = result.dec;
            ae[i] = result.allocEnc;
            ad[i] = result.allocDec;
            times.printf("%s,%s,%d,%d,%.2f,%.2f%n", split, c.name, c.tier, i + 1, enc[i], dec[i]);
        }
        long java = Memory.retained(c.instance), nativeSize = c.nativeBytes();
        report(sizes, split, c, target, input, result);
        resources.printf("%s,%s,%d,%d,%d,%d,%d,%.2f,%.2f,%.2f,%.2f,%d,%d,%d%n", split, c.name,
                c.tier, c.file, java, nativeSize, java + nativeSize, median(ae), median(ad),
                median(enc), median(dec), warm.length * reps, input.length, runs);
        times.flush();
        resources.flush();
        System.out.println(split + " " + c.name + " " + c.tier + " complete");
    }
}
