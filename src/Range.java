import java.io.ByteArrayOutputStream;

// Integer range coder with bit renormalization
// the decoder can read zeroes beyond the packet because the caller supplies the packet's byte boundary
final class Range extends Coder {
    private static final long HALF = 1L << 31, Q = HALF / 2;
    private long lo, hi = 2 * HALF - 1, code;
    private int pending, index, bits, acc;
    private final byte[] in;
    private final ByteArrayOutputStream out;

    Range(byte[] src) {
        in = src;
        out = src == null ? new ByteArrayOutputStream(128) : null;
        if (src != null)
            for (int i = 0; i < 32; i++)
                code = 2 * code + read();
    }

    // rewind the file decoder to the start of the model tree
    // only the small range decoder state is copied
    Range snapshot() {
        Range copy = new Range(in);
        copy.restore(this);
        return copy;
    }

    void restore(Range original) {
        index = original.index;
        lo = original.lo;
        hi = original.hi;
        code = original.code;
    }

    boolean writing() {
        return in == null;
    }

    private int read() {
        int k = index++;
        return k / 8 >= in.length ? 0 : (in[k / 8] >>> (7 - k % 8)) & 1;
    }

    private void bit(int b) {
        acc = 2 * acc + b;
        if (++bits == 8) {
            out.write(acc);
            acc = bits = 0;
        }
    }

    private void emit(int b) {
        bit(b);
        while (pending > 0) {
            bit(1 - b);
            pending--;
        }
    }

    private int target(int total) {
        return (int) (((code - lo + 1) * total - 1) / (hi - lo + 1));
    }

    private void narrow(int a, int b, int total) {
        long width = hi - lo + 1;
        hi = lo + width * b / total - 1;
        lo += width * a / total;
        while (true) {
            long shift;
            if (hi < HALF)
                shift = 0;
            else if (lo >= HALF)
                shift = HALF;
            else if (lo >= Q && hi < 3 * Q)
                shift = Q;
            else
                break;
            if (writing()) {
                if (shift == Q)
                    pending++;
                else
                    emit(shift == 0 ? 0 : 1);
            } else
                code = 2 * (code - shift) + read();
            lo = 2 * (lo - shift);
            hi = 2 * (hi - shift) + 1;
        }
    }

    int uniform(int value, int total) {
        int x = writing() ? value : target(total);
        narrow(x, x + 1, total);
        return x;
    }

    int binary(int value, int split) {
        int x = writing() ? value : (target(32768) < split ? 0 : 1);
        narrow(x == 0 ? 0 : split, x == 0 ? split : 32768, 32768);
        return x;
    }

    int symbol(int value, char[] cdf, int start, int n) {
        int x = value;
        if (!writing()) {
            int target = target(32768), l = 0, h = n;
            while (l + 1 < h) {
                int m = (l + h) >>> 1;
                if (cdf[start + m] <= target)
                    l = m;
                else
                    h = m;
            }
            x = l;
        }
        narrow(cdf[start + x], cdf[start + x + 1], 32768);
        return x;
    }

    int table(int value, int[] counts) {
        int n = counts.length - 1, total = counts[n], a = 0, x = 0;
        if (writing())
            while (x < value)
                a += counts[x++];
        else {
            int t = target(total);
            while (a + counts[x] <= t)
                a += counts[x++];
        }
        narrow(a, a + counts[x], total);
        counts[x]++;
        if (++counts[n] >= 32000) {
            counts[n] = 0;
            for (int i = 0; i < n; i++)
                counts[n] += (counts[i] = (counts[i] + 1) / 2);
        }
        return x;
    }

    byte[] packet() {
        // at rest the interval straddles 1/2
        // its leading 1 resolves all pending E3 bits to 0, which are implicit beyond the byte boundary
        if (lo > 0 || pending > 0)
            bit(1);
        if (bits != 0)
            out.write(acc << (8 - bits));
        if (out.size() == 0)
            out.write(0);
        return out.toByteArray();
    }

    byte[] finish() {
        // select 0, 1/4 or 1/2 inside the remaining interval
        // zero padding supplies all remaining bits, including any deferred underflow bits
        if (lo == 0 && pending == 0 && bits == 0 && out.size() > 0)
            return out.toByteArray();
        if (lo == 0)
            emit(0);
        else if (lo <= Q) {
            emit(0);
            bit(1);
        } else
            emit(1);
        if (bits != 0)
            out.write(acc << (8 - bits));
        if (out.size() == 0)
            out.write(0);
        return out.toByteArray();
    }
}
