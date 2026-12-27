// compact index of sorted offsets
// marker i lives at bit offset[i]+i, so equal offsets (empty lists) occupy distinct bits
// a sample every 128 lists bounds the search
// Long.expand selects the requested set bit in a word
final class Offsets {
    private final long[] marks;
    private final int[] samples;
    // most lookups start at a high fan-out node in the first level
    // the first 128 lists always fit into 16-bit offsets in these alphabets
    private final char[] head;
    Offsets(int size, int bytes) {
        marks = new long[(bytes + size + 64) >>> 6];
        samples = new int[(size >>> 7) + 1];
        head = new char[Math.min(128, size) + 1];
        set(0, 0);
    }

    void set(int i, int offset) {
        if (i < head.length) head[i] = (char) offset;
        int p = i + offset;
        marks[p >>> 6] |= 1L << p;
        if ((i & 127) == 0)
            samples[i >>> 7] = p;
    }

    long bounds(int i) {
        if (i + 1 < head.length) return ((long) head[i+1] << 32) | head[i];
        int p = samples[i >>> 7], k = i & 127, w = p >>> 6;
        long bits = marks[w] & (-1L << p);
        while (k >= Long.bitCount(bits)) {
            k -= Long.bitCount(bits);
            bits = marks[++w];
        }
        long bit = Long.expand(1L << k, bits);
        int start = (w << 6) + Long.numberOfTrailingZeros(bit) - i;
        bits &= -bit - bit;
        while (bits == 0)
            bits = marks[++w];
        int end = (w << 6) + Long.numberOfTrailingZeros(bits) - i - 1;
        return ((long) end << 32) | start;
    }

    // the kth label in breadth-first edge order leads to node k+1
    static int child(byte[] labels, long bounds, int x) {
        int lo = (int) bounds, hi = (int) (bounds >>> 32);
        while (hi - lo > 6) {
            int mid = (hi + lo) >>> 1, y = labels[mid];
            if (x == y) return mid + 1;
            if (x < y) hi = mid;
            else lo = mid + 1;
        }
        while (lo < hi) {
            int y = labels[lo++];
            if (x == y) return lo;
            if (x < y) break;
        }
        return -1;
    }
}
