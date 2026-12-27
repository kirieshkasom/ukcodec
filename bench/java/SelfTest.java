import java.util.*;
import java.nio.file.*;
import java.nio.charset.*;
final class SelfTest {
    static final Cp1251 cp = new Cp1251();
    static Huffman h;
    static void check(UkrainianCodec codec, String s) {
        byte[] packet = codec.encode(s);
        if (!s.equals(codec.decode(packet)))
            throw new AssertionError("Range mismatch at length " + s.length());
        if (!s.equals(cp.decode(cp.encode(s))))
            throw new AssertionError("CP1251 mismatch");
        if (!s.equals(h.decode(h.encode(s))))
            throw new AssertionError("Huffman mismatch");
        if (cp.supports(s) && !Arrays.equals(cp.encode(s), s.getBytes(Charset.forName("windows-1251"))))
            throw new AssertionError("CP1251 bytes");
    }
    public static void main(String[] args) throws Exception {
        h = new Huffman(Path.of("models/huffman.bin"));
        for (String file : args) {
            UkrainianCodec c = new UkrainianCodec(Path.of(file));
            for (String s : List.of("", " ", "\0\t\\\r\n", "Слава Україні! 🇺🇦", "їІЄєҐґ\u0301👩🏽‍💻",
                    Alphabet.CHARS, Alphabet.CHARS.toUpperCase(Locale.ROOT), "[]".repeat(100),
                    "ґ".repeat(255), "🔥".repeat(256), " ".repeat(65535)))
                check(c, s);
            for (String bad : List.of("\ud800", "\udfff", "a".repeat(65536))) {
                try {
                    c.encode(bad);
                    throw new AssertionError("Invalid input accepted");
                } catch (IllegalArgumentException expected) {
                }
            }
            for (String text : List.of("", "Доброго ранку! 💛💙", "𐐷".repeat(200), "🌲a字4".repeat(50))) {
                var restored = new StringBuilder();
                for (byte[] b : c.encodePackets(text)) {
                    if (b.length > 200)
                        throw new AssertionError("Packet cap");
                    restored.append(c.decode(b));
                }
                if (!text.contentEquals(restored))
                    throw new AssertionError("Split corrupted data");
            }
            var block = new StringBuilder();
            int size = 0;
            for (int scalar = 0; scalar <= Character.MAX_CODE_POINT; scalar++) {
                if (scalar >= 0xd800 && scalar <= 0xdfff)
                    continue;
                block.appendCodePoint(scalar);
                if (++size == 200 || scalar == Character.MAX_CODE_POINT) {
                    check(c, block.toString());
                    size = 0;
                    block.setLength(0);
                }
            }
            Random rng = new Random(1234);
            for (int i = 0; i < 2500; i++) {
                int length = rng.nextInt(300);
                var s = new StringBuilder();
                for (int j = 0; j < length; j++) {
                    int x = switch (rng.nextInt(5)) {
                    case 0 -> rng.nextInt(0x110000);
                    case 1 -> rng.nextInt(128);
                    case 2 -> 0x400 + rng.nextInt(128);
                    default -> Alphabet.CHARS.charAt(rng.nextInt(Alphabet.ESC));
                    };
                    if (x < 0xd800 || x > 0xdfff)
                        s.appendCodePoint(x);
                }
                check(c, s.toString());
            }
            System.out.println(file + " all scalars, random and boundary tests passed");
        }
    }
}
