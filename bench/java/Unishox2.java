import static java.nio.charset.StandardCharsets.UTF_8;
final class Unishox2 {
    static {
        System.loadLibrary("ukusx");
    }
    private static native byte[] transform(byte[] bytes, boolean encode, int limit);
    private static native int tableBytes();
    long nativeBytes() {
        return tableBytes();
    }
    byte[] encode(String s) {
        return transform(s.getBytes(UTF_8), true, 0);
    }
    byte[] limited(String s) {
        return transform(s.getBytes(UTF_8), true, 200);
    }
    String decode(byte[] b) {
        return new String(transform(b, false, 0), UTF_8);
    }
}
