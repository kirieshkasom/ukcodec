import java.nio.file.*;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
final class Capacity {
    static final int BUDGET = 200;
    static final String[] SETS = {"social-long", "dialogue-long"};
    static byte[] candidate(Bench.Codec c, String text) {
        if (!c.supported(text)) return null;
        if (c.instance() instanceof Unishox2 u) return u.limited(text);
        byte[] b = c.encode().apply(text);
        return b.length <= BUDGET ? b : null;
    }
    record Hit(int chars, int bytes) {}
    static Hit longest(Bench.Codec c, String s) {
        int end = s.length(), chars = Bench.length(s);
        if (c.name().equals("UTF-8") || c.name().startsWith("CP1251")) {
            chars = Math.min(BUDGET, chars);
            end = s.offsetByCodePoints(0, chars);
        }
        while (chars > 0) {
            String prefix = s.substring(0, end);
            byte[] bytes = candidate(c, prefix);
            if (bytes != null) {
                String decoded = c.instance() instanceof Zstd z ? z.decodeLong(bytes)
                        : c.decode().apply(bytes);
                if (!prefix.equals(decoded)) throw new AssertionError("capacity round trip " + c.name());
                if (c.instance() instanceof Unishox2 && !Arrays.equals(bytes, c.encode().apply(prefix)))
                    throw new AssertionError("Unishox2 bound changed payload");
                return new Hit(chars, bytes.length);
            }
            end = s.offsetByCodePoints(end, -1);
            chars--;
        }
        return new Hit(0, 0);
    }
    static String run(Bench.CodecFactory factory, List<List<String>> texts) throws Exception {
        try (Bench.Codec c = factory.get()) {
            StringBuilder result = new StringBuilder();
            for (int i = 0; i < SETS.length; i++) {
                int j = 0;
                for (String s : texts.get(i)) {
                    Hit h = longest(c, s);
                    result.append(SETS[i]).append(',').append(c.name()).append(',').append(c.tier())
                            .append(',').append(j++).append(',').append(Bench.length(s))
                            .append(',').append(h.chars()).append(',').append(h.bytes()).append('\n');
                }
                System.out.println("Capacity " + c.name() + " " + c.tier() + " " + SETS[i]);
            }
            return result.toString();
        }
    }
    static void checkCompact(List<List<String>> texts) throws Exception {
        Map<String,UkrainianCodec> codecs = new HashMap<>();
        int checked = 0;
        for (String line : Files.readAllLines(Path.of("results/capacity-posts.csv"))) {
            String[] r = line.split(",");
            if (!r[1].equals("Range")) continue;
            if (!codecs.containsKey(r[2]))
                codecs.put(r[2], new UkrainianCodec(Path.of("models/uk-" + r[2] + ".uk")));
            var c = codecs.get(r[2]);
            String s = texts.get(Arrays.asList(SETS).indexOf(r[0])).get(Integer.parseInt(r[3]));
            int n = Integer.parseInt(r[5]);
            String p = s.substring(0, s.offsetByCodePoints(0,n));
            byte[] b = c.encode(p);
            if (b.length != Integer.parseInt(r[6]) || !p.equals(c.decode(b)))
                throw new AssertionError(line);
            checked++;
        }
        if (checked != 5 * (texts.get(0).size() + texts.get(1).size())) throw new AssertionError();
        System.out.println("Compact capacity checks passed: " + checked);
    }
    public static void main(String[] args) throws Exception {
        List<List<String>> texts = new ArrayList<>();
        for (String split : SETS)
            texts.add(Files.readAllLines(Path.of("work/" + split + ".txt")));
        if (args.length > 0 && args[0].equals("check")) {
            checkCompact(texts);
            return;
        }
        try (var pool = Executors.newFixedThreadPool(Integer.getInteger("jobs", 8));
             var out = Files.newBufferedWriter(Path.of("results/capacity-posts.csv"))) {
            List<Future<String>> jobs = new ArrayList<>();
            for (var f : Bench.choices()) jobs.add(pool.submit(() -> run(f, texts)));
            out.write("corpus,codec,tier_kib,sample_id,available_chars,single_chars,packet_bytes\n");
            for (var job : jobs) {
                out.write(job.get());
                out.flush();
            }
        }
    }
}
