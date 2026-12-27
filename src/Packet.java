import java.util.Arrays;

// byte-normalized arithmetic coder for short packets
// range is [2^24,2^32] before each symbol
// encoder low may carry into already emitted bytes
// decoder offset is relative to low so no carry handling is needed there
final class Packet extends Coder {
    private static final long UNIT = 1L << 24;
    private long value, width = 1L << 32;
    private int index;
    private final boolean writing;
    private byte[] data;

    Packet(byte[] in) {
        writing = in == null;
        data = writing ? new byte[80] : in;
        if (!writing)
            for (int i = 0; i < 4; i++)
                value = (value << 8) | read();
    }

    boolean writing() {
        return writing;
    }

    private int read() {
        return index < data.length ? data[index++] & 255 : 0;
    }

    private void put(long digit) {
        if (digit >= 256) {
            int i = index;
            while (++data[--i] == 0) {
                // and he sacrifices the readability lmao

                // propagate through each preceding FF byte
            }
        }
        if (index == data.length)
            data = Arrays.copyOf(data, 2 * index);
        data[index++] = (byte) digit;
    }

    private void interval(long start, long finish) {
        width = finish - start;
        if (writing) {
            value += start;
            while (width < UNIT) {
                put(value >>> 24);
                value = (value & (UNIT - 1)) << 8;
                width <<= 8;
            }
        } else {
            value -= start;
            while (width < UNIT) {
                value = (value << 8) | read();
                width <<= 8;
            }
        }
    }

    int symbol(int x, char[] cdf, int start, int count) {
        int shift = cdf[start + count] == 0 ? 16 : 15;
        if (!writing) {
            int target = (int) ((((value + 1) << shift) - 1) / width);
            int l = 0, h = count;
            while (l + 1 < h) {
                int mid = (l + h) >>> 1;
                if (cdf[start + mid] <= target)
                    l = mid;
                else
                    h = mid;
            }
            x = l;
        }
        int end = cdf[start + x + 1];
        interval(width * cdf[start + x] >>> shift, end == 0 ? width : width * end >>> shift);
        return x;
    }

    // the most common letters occur near the start of the alphabet
    // stop at the requested interval
    int folded(int x, Model.Scratch s) {
        double sum = 0;
        int a, b;
        if (writing) {
            for (int i = 0; i < x; i++) sum += s.p[i];
            a = s.cut(x, sum);
            b = x == Alphabet.N - 1 ? 65536 : s.cut(x + 1, sum + s.p[x]);
        } else {
            int target = (int) ((((value + 1) << 16) - 1) / width);
            a = 0;
            for (x = 0; ; x++) {
                sum += s.p[x];
                b = x == Alphabet.N - 1 ? 65536 : s.cut(x + 1, sum);
                if (target < b) break;
                a = b;
            }
        }
        interval(width * a >>> 16, width * b >>> 16);
        return x;
    }

    int binary(int x, int split) {
        long boundary = width * split >>> 15;
        if (!writing)
            x = value < boundary ? 0 : 1;
        if (x == 0)
            interval(0, boundary);
        else
            interval(boundary, width);
        return x;
    }

    int uniform(int x, int total) {
        if (!writing)
            x = (int) (((value + 1) * total - 1) / width);
        interval(width * x / total, width * (x + 1) / total);
        return x;
    }

    byte[] packet() {
        return packet(true);
    }

    // the development harness also measures the simpler rounding-only rule
    byte[] packet(boolean preferCarry) {
        // at least one multiple of UNIT is in the interval
        // round low up to that multiple and rely on the decoder's zero extension for its tail
        long carry = 1L << 32;
        if (preferCarry && value <= carry && value + width > carry)
            put(256);
        else
            put((value + UNIT - 1) >>> 24);
        while (index > 1 && data[index - 1] == 0)
            index--;
        return Arrays.copyOf(data, index);
    }
}

abstract class Coder {
    abstract boolean writing();

    abstract int symbol(int x, char[] cdf, int start, int n);

    abstract int binary(int x, int split);

    abstract int uniform(int x, int total);

    abstract byte[] packet();
}
