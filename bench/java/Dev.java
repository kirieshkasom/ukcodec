import java.nio.file.*;
import java.util.*;
final class Dev {
    public static void main(String[] args) throws Exception {
        List<String> dev = Files.readAllLines(Path.of("work/dev.txt"));
        boolean useBytes = Boolean.getBoolean("byteRange");
        boolean legacy = Boolean.getBoolean("legacyFinish");
        boolean roundOnly = Boolean.getBoolean("roundOnly");
        for (String path : args) {
            var codec = new UkrainianCodec(Path.of(path), Boolean.getBoolean("fullPrecision"));
            long bytes = 0, chars = 0, fit = 0;
            for (String s : dev) {
                byte[] b;
                String decoded;
                if (useBytes && roundOnly) {
                    Packet writer = new Packet(null);
                    codec.process(writer, s);
                    b = writer.packet(false);
                    decoded = codec.decode(b);
                } else if (useBytes) {
                    b = codec.encode(s);
                    decoded = codec.decode(b);
                } else {
                    Range writer = new Range(null);
                    codec.process(writer, s);
                    b = legacy ? writer.finish() : writer.packet();
                    decoded = codec.process(new Range(b), null);
                }
                if (!s.equals(decoded))
                    throw new AssertionError(s);
                bytes += b.length;
                chars += s.codePointCount(0, s.length());
                if (b.length <= 200)
                    fit++;
            }
            System.out.printf(Locale.ROOT, "%s,%d,%d,%d,%d,%.7f,%d%n", path, Files.size(Path.of(path)),
                    dev.size(), chars, bytes, 8.0 * bytes / chars, fit);
        }
    }
}
