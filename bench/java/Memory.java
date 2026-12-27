import java.lang.instrument.Instrumentation;
import java.lang.reflect.*;
import java.util.IdentityHashMap;
public final class Memory {
    private static Instrumentation agent;
    public static void premain(String args, Instrumentation instrumentation) {
        agent = instrumentation;
    }
    private final IdentityHashMap<Object, Boolean> seen = new IdentityHashMap<>();
    private long graph(Object root) throws Exception {
        if (root == null || seen.put(root, true) != null)
            return 0;
        long size = agent.getObjectSize(root);
        if (root.getClass().isArray()) {
            if (root instanceof Object[] objects)
                for (Object o : objects)
                    size += graph(o);
        } else {
            for (Field f : root.getClass().getDeclaredFields()) {
                if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive())
                    continue;
                f.setAccessible(true);
                size += graph(f.get(root));
            }
        }
        return size;
    }
    static long retained(Object codec) throws Exception {
        var meter = new Memory();
        long bytes = meter.graph(codec);
        if (codec instanceof UkrainianCodec)
            bytes += meter.graph(Alphabet.MAP) + meter.graph(Alphabet.CHARS) + meter.graph(Alphabet.UK)
                    + meter.graph(".!?");
        return bytes;
    }
}
