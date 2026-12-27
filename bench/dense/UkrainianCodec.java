import java.io.*;
import java.nio.file.*;
public final class UkrainianCodec {
    private final Model m;
    public UkrainianCodec(Path model) throws IOException {
        m = new Model(model);
    }
    UkrainianCodec(Path model, boolean fullPrecision) throws IOException {
        m = new Model(model, fullPrecision);
    }
    public byte[] encode(String text) {
        Packet r = new Packet(null);
        process(r, text);
        return r.packet();
    }
    public String decode(byte[] packet) {
        if (packet.length == 0)
            throw new IllegalArgumentException("Empty packet");
        return process(new Packet(packet), null);
    }
    public java.util.List<byte[]> encodePackets(String text) {
        if (text.codePointCount(0, text.length()) > 200)
            throw new IllegalArgumentException("Packet helper accepts at most 200 scalars");
        var packets = new java.util.ArrayList<byte[]>();
        int start = 0;
        do {
            int end = text.length();
            byte[] b = encode(text.substring(start, end));
            while (b.length > 200) {
                end = text.offsetByCodePoints(end, -1);
                b = encode(text.substring(start, end));
            }
            packets.add(b);
            start = end;
        } while (start < text.length());
        return packets;
    }
    String process(Coder r, String s) {
        boolean enc = r.writing();
        int len = enc ? s.codePointCount(0, s.length()) : 0;
        if (len > 65535)
            throw new IllegalArgumentException("At most 65535 scalars");
        int n = m.eos ? 65536 : r.uniform(Math.min(255, len), 256);
        if (n == 255)
            n = 255 + r.uniform(len - 255, 65536 - 255);
        byte[] history = new byte[m.eos ? 202 : n + 1];
        history[0] = (byte) Alphabet.BOS;
        for (int i = 1, offset = 0; i <= n; i++) {
            boolean end = enc && i > len;
            int c = enc && !end ? s.codePointAt(offset) : 0;
            offset += Character.charCount(c);
            int x = Alphabet.id(c);
            if (m.eos && x == Alphabet.END)
                x = Alphabet.ESC;
            x = r.symbol(end ? Alphabet.END : x, m.cdf, m.context(history, i), Alphabet.N);
            if (m.eos && x == Alphabet.END) {
                n = i - 1;
                break;
            }
            if (i == history.length)
                history = java.util.Arrays.copyOf(history, i * 2);
            history[i] = (byte) x;
        }
        if (n > 65535)
            throw new IllegalArgumentException("No end marker");
        StringBuilder out = enc ? null : new StringBuilder(n);
        int prev = Alphabet.BOS, before = prev, number = 10, runStart = 0, base = 0;
        boolean upper = false;
        for (int i = 1, offset = 0; i <= n; i++) {
            int c = enc ? s.codePointAt(offset) : 0;
            offset += Character.charCount(c);
            int x = history[i];
            int state = Alphabet.state(prev, before, upper);
            upper = false;
            if (Alphabet.letter(x)) {
                char lower = Alphabet.CHARS.charAt(x);
                int split = m.caseSplit[state * Alphabet.N + x];
                if (state == 2 && x <= 33 && m.prefixes != null)
                    split = m.prefixes.lookup(history, i, split);
                upper = r.binary(c == lower ? 0 : 1, split) == 1;
                c = upper ? Character.toUpperCase(lower) : lower;
            } else if (x == Alphabet.DIGIT) {
                if (m.positions) {
                    if (prev != Alphabet.DIGIT) {
                        runStart = i;
                        int k = 1;
                        while (k < 8 && i + k <= n && history[i + k] == Alphabet.DIGIT)
                            k++;
                        base = k * (k - 1) / 2;
                    }
                    number = base + Math.min(7, i - runStart);
                }
                c = '0' + r.symbol(c - '0', m.digit, number * 11, 10);
            } else if (x == Alphabet.ESC) {
                int j = 0;
                if (enc)
                    while (j < m.extra.length && m.extra[j] != c)
                        j++;
                j = r.symbol(j, m.rare, 0, m.extra.length + 1);
                c = j == m.extra.length ? r.uniform(c, 0x110000) : m.extra[j];
                if (c >= 0xd800 && c <= 0xdfff)
                    throw new IllegalArgumentException("Unpaired surrogate");
            } else
                c = Alphabet.CHARS.charAt(x);
            number = x == Alphabet.DIGIT ? c - '0' : 10;
            if (!enc)
                out.appendCodePoint(c);
            before = prev;
            prev = x;
        }
        return enc ? null : out.toString();
    }
    public static void main(String[] args) throws IOException {
        if (args.length != 2)
            throw new IllegalArgumentException("encode|decode model.uk < input > output");
        var codec = new UkrainianCodec(Path.of(args[1]));
        byte[] data = System.in.readAllBytes();
        switch (args[0]) {
        case "encode" -> System.out.write(codec.encode(java.nio.charset.StandardCharsets.UTF_8.newDecoder()
                .decode(java.nio.ByteBuffer.wrap(data)).toString()));
        case "decode" ->
            System.out.write(codec.decode(data).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        default -> throw new IllegalArgumentException(args[0]);
        }
        System.out.flush();
    }
}
