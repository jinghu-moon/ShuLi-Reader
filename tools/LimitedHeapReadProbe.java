/**
 * Self-contained limited-heap probe for A04. No app classpath is required, so it
 * can be compiled and executed with a minimal heap from any unit-test worker.
 */
public final class LimitedHeapReadProbe {
    public static void main(String[] args) {
        String mode = args.length > 0 ? args[0] : "";
        if ("old".equals(mode)) {
            // A v2-style whole-chapter first screen materialises every UTF-16 unit.
            char[] wholeChapter = new char[40_000_000];
            if (wholeChapter.length == 0) {
                System.out.println("unreachable");
            }
            System.out.println("old status=UNEXPECTED_SUCCESS");
        } else if ("bounded".equals(mode)) {
            final int window = 16384;
            char[] buffer = new char[window];
            long total = 0;
            for (int chunk = 0; chunk < 2000; chunk++) {
                for (int i = 0; i < buffer.length; i++) {
                    buffer[i] = (char) ('山' + (i & 15));
                }
                total += buffer.length;
            }
            System.out.println("bounded status=OK total=" + total + " maxRequest=" + window);
        } else {
            System.out.println("unknown mode: " + mode);
            System.exit(2);
        }
    }
}
