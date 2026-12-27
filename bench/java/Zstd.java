import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
final class Zstd implements AutoCloseable {
    static {
        System.loadLibrary("ukzstd");
    }
    private long handle;
    private static native long open(byte[] dictionary, int level, boolean minimal);
    private static native void destroy(long handle);
    private static native long size(long handle);
    private static native byte[] transform(long handle, byte[] data, boolean encode, boolean extended);
    private static native byte[] train(byte[] data, int[] sizes, int budget);
    Zstd(Path file, int level) throws Exception {
        this(file, level, false);
    }
    Zstd(Path file, int level, boolean minimal) throws Exception {
        handle = open(Files.readAllBytes(file), level, minimal);
    }
    long nativeBytes() {
        return size(handle);
    }
    byte[] encode(String s) {
        return transform(handle, s.getBytes(StandardCharsets.UTF_8), true, false);
    }
    String decode(byte[] b) {
        return new String(transform(handle, b, false, false), StandardCharsets.UTF_8);
    }
    String decodeLong(byte[] b) {
        return new String(transform(handle, b, false, true), StandardCharsets.UTF_8);
    }
    public void close() {
        if (handle != 0)
            destroy(handle);
        handle = 0;
    }
    public static void main(String[] args) throws Exception {
        var samples = Files.readAllLines(Path.of("work/short.txt"));
        Collections.shuffle(samples, new Random(469));
        var data = new java.io.ByteArrayOutputStream();
        int[] sizes = new int[samples.size()];
        for (int i = 0; i < sizes.length; i++) {
            byte[] b = samples.get(i).getBytes(StandardCharsets.UTF_8);
            data.write(b);
            sizes[i] = b.length;
        }
        var dev = Files.readAllLines(Path.of("work/dev.txt"));
        byte[] corpus = data.toByteArray();
        System.out.println("tier_kib,dict_bytes,level,dev_bytes");
        for (String k : args) {
            int budget = (int) Files.size(Path.of("models/uk-" + k + ".uk"));
            Path file = Path.of("models/zstd-" + k + ".dict");
            byte[] dict = train(corpus, sizes, budget);
            if (dict.length != budget)
                throw new AssertionError("dictionary size " + dict.length + " vs " + budget);
            Files.write(file, dict);
            for (int level : new int[] { 1, 3, 6, 9, 15, 19, 22 }) {
                try (var z = new Zstd(file, level)) {
                    long total = 0;
                    for (String s : dev) {
                        byte[] bytes = z.encode(s);
                        if (!s.equals(z.decode(bytes)))
                            throw new AssertionError();
                        total += bytes.length;
                    }
                    System.out.println(k + "," + budget + "," + level + "," + total);
                }
            }
        }
    }
}
