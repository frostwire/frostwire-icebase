package demo;

public class Main {
    public static void main(String[] args) {
        // BEGIN start
        com.frostwire.icebase.Icebase.start();
        // END start
        javafx.application.Platform.startup(() -> {
            System.out.println("Hello");
            javafx.application.Platform.runLater(javafx.application.Platform::exit);
        });
    }
}
