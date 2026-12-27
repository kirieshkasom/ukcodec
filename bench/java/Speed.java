import java.nio.file.*;
import java.util.*;
final class Speed {
    static final Path MODEL = Path.of("models/uk-64.uk");
    static final int ROUNDS = 7;
    static UkrainianCodec load(int cache) throws Exception {
        return cache < 0 ? new UkrainianCodec(MODEL) : new UkrainianCodec(MODEL, cache);
    }
    static void probe(UkrainianCodec codec, String text, long[] peak) {
        long a = Bench.allocated();
        byte[] encoded = codec.encode(text);
        long b = Bench.allocated();
        String decoded = codec.decode(encoded);
        long c = Bench.allocated();
        if (!text.equals(decoded)) throw new AssertionError("probe round trip");
        peak[0] = Math.max(peak[0], b - a);
        peak[1] = Math.max(peak[1], c - b);
    }
    public static void main(String[] args) throws Exception {
        Locale.setDefault(Locale.ROOT);
        int cache = Integer.parseInt(args[0]);
        String impl = cache < 0 ? "dense" : cache == 0 ? "compact" : "cache-" + cache;
        boolean dense = UkrainianCodec.class.getProtectionDomain().getCodeSource()
                .getLocation().getPath().endsWith("/dense.jar");
        if (dense != (cache < 0)) throw new AssertionError("unexpected runtime on classpath");
        String[] dev = Bench.messages("dev");
        for (int i = 0; i < 3; i++) load(cache);
        double[] loadNS = new double[ROUNDS], loadB = new double[ROUNDS];
        UkrainianCodec instance = null;
        for (int r = 0; r < ROUNDS; r++) {
            long a = Bench.allocated(), t = System.nanoTime();
            instance = load(cache);
            loadNS[r] = System.nanoTime() - t;
            loadB[r] = Bench.allocated() - a;
        }
        var codec = new Bench.Codec("Range", 64, Files.size(MODEL), instance,
                instance::encode, instance::decode);
        Bench.measure(codec, dev);
        Bench.measure(codec, dev);
        long retained = Memory.retained(instance);
        long scratch = cache < 0 ? 0 : Memory.retained(new Model.Scratch());
        long[] high = new long[2];
        String[] probes = {"🔥".repeat(200), "𐐷".repeat(200), "і".repeat(200),
                "Ї".repeat(200), "字".repeat(200), "🌲a字4".repeat(50)};
        for (String s : probes) probe(instance, s, high);
        Arrays.fill(high, 0);
        for (String s : dev) probe(instance, s, high);
        for (String s : probes) probe(instance, s, high);
        System.out.println("variant,cache_kib,round,dev_messages,dev_bytes,retained_B,scratch_B,"
                + "max_encode_alloc_B,max_decode_alloc_B,load_alloc_B,load_ns,alloc_encode_B,"
                + "alloc_decode_B,encode_ns,decode_ns");
        for (int i = 0; i < ROUNDS; i++) {
            var b = Bench.measure(codec, dev);
            long total = 0;
            for (byte[] packet : b.packets()) total += packet.length;
            System.out.printf("%s,%d,%d,%d,%d,%d,%d,%d,%d,%.0f,%.0f,%.2f,%.2f,%.2f,%.2f%n",
                    impl, Math.max(0, cache), i + 1, dev.length, total, retained, scratch,
                    high[0], high[1], loadB[i], loadNS[i], b.allocEnc(), b.allocDec(), b.enc(), b.dec());
        }
    }
}
