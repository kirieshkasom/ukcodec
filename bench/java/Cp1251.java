import java.nio.charset.Charset;
import java.util.Arrays;
final class Cp1251 {
    private final char[] decode = new char[256];
    private final byte[] encode = new byte[0x2200];
    Cp1251() {
        var cs = Charset.forName("windows-1251");
        Arrays.fill(encode, (byte) 0x98);
        for (int b = 0; b < 256; b++)
            if (b != 0x98) {
                char c = new String(new byte[] { (byte) b }, cs).charAt(0);
                decode[b] = c;
                encode[c] = (byte) b;
            }
    }
    boolean supports(String s) {
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c >= encode.length || encode[c] == (byte) 0x98)
                return false;
        }
        return true;
    }
    byte[] encode(String s) {
        byte[] out = new byte[s.length()];
        int pos = 0;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            byte b = c >= encode.length ? (byte) 0x98 : encode[c];
            if (b != (byte) 0x98) {
                out[pos++] = b;
                continue;
            }
            if (pos <= i)
                out = Arrays.copyOf(out, 4 * s.length());
            int v = s.codePointAt(i);
            out[pos++] = b;
            if (v >= 65536) {
                out[pos++] = (byte) (240 | (v >>> 18));
                i++;
            }
            if (v >= 2048)
                out[pos++] = (byte) ((v >= 65536 ? 128 : 224) | ((v >>> 12) & 63));
            out[pos++] = (byte) ((v >= 2048 ? 128 : 192) | ((v >>> 6) & 63));
            out[pos++] = (byte) (128 | (v & 63));
        }
        return pos == out.length ? out : Arrays.copyOf(out, pos);
    }
    String decode(byte[] data) {
        var s = new StringBuilder(data.length);
        for (int i = 0; i < data.length; i++) {
            int b = data[i] & 255;
            if (b != 0x98)
                s.append(decode[b]);
            else {
                int lead = data[++i] & 255, more = lead < 224 ? 1 : lead < 240 ? 2 : 3;
                int c = lead & (63 >>> more);
                while (more-- > 0)
                    c = (c << 6) | (data[++i] & 63);
                s.appendCodePoint(c);
            }
        }
        return s.toString();
    }
}
