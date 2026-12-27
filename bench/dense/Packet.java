import java.util.Arrays;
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
    byte[] packet(boolean preferCarry) {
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
