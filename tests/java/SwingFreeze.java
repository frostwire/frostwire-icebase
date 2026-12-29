import com.frostwire.icebase.Icebase;
import javax.swing.*;

public class SwingFreeze {
    public static void main(String[] args) throws Exception {
        Icebase.start();
        JFrame[] window = new JFrame[1];
        SwingUtilities.invokeAndWait(() -> {
            window[0] = new JFrame();
            window[0].pack();
        });
        Thread.sleep(2500);
        SwingUtilities.invokeAndWait(() -> {
            try { Thread.sleep(3200); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            finally { window[0].dispose(); }
        });
    }
}
