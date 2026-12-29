package demo;

import com.frostwire.icebase.Icebase;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.stage.Stage;

public class FxLauncher extends Application {
    public static void main(String[] args) {
        Icebase.start();
        Platform.exit();
    }

    @Override public void start(Stage stage) { throw new AssertionError(); }
}
