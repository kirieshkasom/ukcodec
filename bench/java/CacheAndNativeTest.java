import java.nio.file.*;
import java.util.*;
import java.util.concurrent.*;
final class CacheAndNativeTest {
    static void check(boolean condition, String detail) {
        if (!condition) throw new AssertionError(detail);
    }
    static void checkCache() throws Exception {
        Path path = Path.of("models/uk-64.uk");
        var compact = new UkrainianCodec(path);
        List<String> cases = List.of("", "Ґанок, ґудзик та їжак. 12345", "Я на місці! 🙋🏽‍♀️",
                "ABC12345 80-99 ".repeat(10), "ВІТАЮ! ".repeat(100), "🌲a字4".repeat(50),
                Alphabet.CHARS + "\n".repeat(10), "Україна".repeat(171));
        for (int size : new int[]{-1, 1025}) {
            try {
                new UkrainianCodec(path, size);
                throw new AssertionError("invalid cache size");
            } catch (IllegalArgumentException expected) {
            }
        }
        try (var pool = Executors.newFixedThreadPool(4)) {
            for (int size : new int[]{0, 1, 68, 69, 70, 128, 240, 400, 1024}) {
                var candidate = new UkrainianCodec(path, size);
                List<Callable<Void>> tasks = new ArrayList<>();
                for (String text : cases) {
                    byte[] bytes = compact.encode(text);
                    tasks.add(() -> {
                        for (int i = 0; i < 5; i++) {
                            check(Arrays.equals(bytes, candidate.encode(text)), "cache changes wire format");
                            check(text.equals(candidate.decode(bytes)), "shared instance round trip");
                        }
                        return null;
                    });
                }
                for (var task : pool.invokeAll(tasks)) task.get();
            }
        }
        System.out.println("Cache limits, nine cache sizes, shared instances and long input passed");
    }
    static void checkNative() throws Exception {
        List<String> examples = List.of("— Ти вже тут? — усміхнулася Марія.",
                "На годиннику 18:30. Виходжу за п’ять хвилин. 🇺🇦",
                "https:
                "Вечір. ".repeat(27), "0123456789".repeat(20), "🥳".repeat(200));
        var unishox = new Unishox2();
        for (String s : examples) {
            byte[] b = unishox.encode(s);
            check(s.equals(unishox.decode(b)), "Unishox2 round trip");
            check(Arrays.equals(b.length <= 200 ? b : null, unishox.limited(s)), "Unishox2 size limit");
        }
        for (int k : new int[]{8, 16, 32, 64, 128}) {
            Path file = Path.of("models/zstd-" + k + ".dict");
            for (int level : new int[]{3, k == 8 ? 15 : 19}) {
                try (var normal = new Zstd(file, level); var minimal = new Zstd(file, level, true)) {
                    for (String text : examples) {
                        byte[] a = normal.encode(text);
                        byte[] b = minimal.encode(text);
                        check(a[0] == 0x28 && a[1] == (byte)0xb5 && a[2] == 0x2f && a[3] == (byte)0xfd,
                                "missing zstd magic");
                        check(b.length >= 5 && b[0] == 0 && (b[2] & 1) == 1, "unexpected frame structure");
                        check(text.equals(normal.decode(a)) && text.equals(minimal.decode(b)), "zstd round trip");
                    }
                }
            }
        }
        System.out.println("Independent Unishox2 packets and both zstd frame formats passed");
    }
    public static void main(String[] args) throws Exception {
        checkCache();
        checkNative();
    }
}
