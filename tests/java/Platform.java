// A controlled JavaFX stand-in for the isolated VM in FxWatchTest.
package javafx.application;

import com.frostwire.icebase.Icebase;
import java.util.concurrent.*;

public class Platform {
    private static final CountDownLatch blocked = new CountDownLatch(1);
    private static int calls;

    public static void runLater(Runnable callback) throws Exception {
        if (++calls == 1 && !Boolean.getBoolean("first")) {
            if (Boolean.getBoolean("idle")) {
                Thread ui = new Thread(() -> {
                    callback.run();
                    try { new CountDownLatch(1).await(); }
                    catch (InterruptedException ignored) {}
                }) {
                    @Override public StackTraceElement[] getStackTrace() { return new StackTraceElement[0]; }
                };
                ui.setDaemon(true);
                ui.start();
            } else callback.run();
            return;
        }
        blocked.countDown();
        if (Boolean.getBoolean("idle")) return;
        new CountDownLatch(1).await();
    }

    public static void main(String[] args) throws Exception {
        Icebase.start();
        if (!blocked.await(4, TimeUnit.SECONDS)) throw new AssertionError("no probe");
        Icebase.report(new IllegalArgumentException());
        Thread.sleep(2400);
        if (calls != (Boolean.getBoolean("first") ? 1 : 2)) throw new AssertionError(calls);
    }
}
