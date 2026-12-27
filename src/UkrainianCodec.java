import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static java.nio.charset.StandardCharsets.UTF_8;

// thread safe for independent packets
public final class UkrainianCodec {
    private static final int PACKET_BYTES = 200;
    private final Model model;

    public UkrainianCodec(Path path) throws IOException {
        this(path, 0);
    }

    // reserve up to 1024 KiB for cached probability rows, zero for none
    public UkrainianCodec(Path path, int cacheKiB) throws IOException {
        model = new Model(path, true, cacheKiB);
    }

    UkrainianCodec(Path path, boolean fullPrecision) throws IOException {
        model = new Model(path, fullPrecision);
    }

    public byte[] encode(String text) {
        Packet writer = new Packet(null);
        process(writer, text);
        return writer.packet();
    }

    // supply one packet
    public String decode(byte[] packet) {
        if (packet.length == 0)
            throw new IllegalArgumentException("Empty packet");
        return process(new Packet(packet), null);
    }

    // split up to 200 Unicode code points into packets of at most 200 bytes each
    public List<byte[]> encodePackets(String text) {
        if (text.codePointCount(0, text.length()) > 200)
            throw new IllegalArgumentException("Packet helper accepts at most 200 scalars");
        var packets = new ArrayList<byte[]>();
        int start = 0;
        do {
            int end = text.length();
            byte[] packet = encode(text.substring(start, end));
            // the end marker can make a longer prefix cheaper to encode
            while (packet.length > PACKET_BYTES) {
                end = text.offsetByCodePoints(end, -1);
                packet = encode(text.substring(start, end));
            }
            packets.add(packet);
            start = end;
        } while (start < text.length());
        return packets;
    }

    String process(Coder coder, String text) {
        boolean encoding = coder.writing();
        int length = encoding ? text.codePointCount(0, text.length()) : 0;
        if (length > 65535)
            throw new IllegalArgumentException("At most 65535 scalars");
        int count = model.eos ? 65536 : coder.uniform(Math.min(255, length), 256);
        if (count == 255)
            count = 255 + coder.uniform(length - 255, 65536 - 255);
        byte[] history = new byte[model.eos ? 202 : count + 1];
        history[0] = (byte) Alphabet.BOS;
        Model.Scratch scratch = new Model.Scratch();
        // the case and digit models look ahead in the folded stream
        for (int i = 1, offset = 0; i <= count; i++) {
            boolean end = encoding && i > length;
            int c = encoding && !end ? text.codePointAt(offset) : 0;
            offset += Character.charCount(c);
            int x = Alphabet.id(c);
            if (model.eos && x == Alphabet.END)
                x = Alphabet.ESC;
            x = model.symbol(coder, end ? Alphabet.END : x, history, i, scratch);
            if (model.eos && x == Alphabet.END) {
                count = i - 1;
                break;
            }
            if (i == history.length)
                history = Arrays.copyOf(history, i * 2);
            history[i] = (byte) x;
        }
        if (count > 65535)
            throw new IllegalArgumentException("No end marker");
        return sideChannels(coder, text, history, count);
    }

    private String sideChannels(Coder coder, String text, byte[] history, int count) {
        boolean encoding = coder.writing();
        StringBuilder out = encoding ? null : new StringBuilder(count);
        int previous = Alphabet.BOS, penultimate = previous, digitContext = 10, runStart = 0, base = 0;
        boolean upper = false;
        for (int i = 1, offset = 0; i <= count; i++) {
            int c = encoding ? text.codePointAt(offset) : 0;
            offset += Character.charCount(c);
            int x = history[i];
            int state = Alphabet.state(previous, penultimate, upper);
            upper = false;
            if (Alphabet.letter(x)) {
                char lower = Alphabet.CHARS.charAt(x);
                int split = model.caseSplit(state, x);
                if (state == 2 && x <= 33 && model.prefixes != null)
                    split = model.prefixes.lookup(history, i, split);
                upper = coder.binary(c == lower ? 0 : 1, split) == 1;
                c = upper ? Character.toUpperCase(lower) : lower;
            } else if (x == Alphabet.DIGIT) {
                if (model.positions) {
                    if (previous != Alphabet.DIGIT) {
                        runStart = i;
                        int k = 1;
                        while (k < 8 && i + k <= count && history[i + k] == Alphabet.DIGIT)
                            k++;
                        base = k * (k - 1) / 2;
                    }
                    digitContext = base + Math.min(7, i - runStart);
                }
                c = '0' + coder.symbol(c - '0', model.digit, digitContext * 11, 10);
            } else if (x == Alphabet.ESC) {
                c = escape(coder, c);
            } else
                c = Alphabet.CHARS.charAt(x);
            digitContext = x == Alphabet.DIGIT ? c - '0' : 10;
            if (!encoding)
                out.appendCodePoint(c);
            penultimate = previous;
            previous = x;
        }
        return encoding ? null : out.toString();
    }

    private int escape(Coder coder, int codePoint) {
        int index = 0;
        if (coder.writing()) {
            while (index < model.extra.length && model.extra[index] != codePoint)
                index++;
        }
        index = coder.symbol(index, model.rare, 0, model.extra.length + 1);
        int value = index == model.extra.length ? coder.uniform(codePoint, 0x110000) : model.extra[index];
        if (value >= 0xd800 && value <= 0xdfff)
            throw new IllegalArgumentException("Unpaired surrogate");
        return value;
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 2)
            throw new IllegalArgumentException("encode|decode model.uk < input > output");
        var codec = new UkrainianCodec(Path.of(args[1]));
        byte[] data = System.in.readAllBytes();
        switch (args[0]) {
        case "encode" -> System.out.write(codec.encode(UTF_8.newDecoder()
                .decode(ByteBuffer.wrap(data)).toString()));
        case "decode" ->
            System.out.write(codec.decode(data).getBytes(UTF_8));
        default -> throw new IllegalArgumentException(args[0]);
        }
        System.out.flush();
    }
}
