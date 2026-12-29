import com.frostwire.icebase.Icebase;
import javafx.application.Platform;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

// Run in a fresh VM. Only this program may start the toolkit.
public class FxFreeze {
    public static void main(String[] args) throws Exception {
        Icebase.start();
        Thread.sleep(2300);
        CountDownLatch ready = new CountDownLatch(1);
        Platform.startup(ready::countDown);
        if (!ready.await(5, TimeUnit.SECONDS)) throw new AssertionError();
        Thread.sleep(2500);
        CountDownLatch finished = new CountDownLatch(1);
        Platform.runLater(() -> {
            freeze();
            finished.countDown();
            Platform.exit();
        });
        if (!finished.await(6, TimeUnit.SECONDS)) throw new AssertionError();
        Thread.sleep(2300); // A discarded probe after shutdown must not count as a freeze.
    }

    static void freeze() {
        try { Thread.sleep(3200); }
        catch (InterruptedException e) { throw new AssertionError(e); }
    }
}
