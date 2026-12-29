package demo;

public class Main {
    public static void main(String[] args) {
        // BEGIN start
        com.frostwire.icebase.Icebase.start();
        // END start
        javax.swing.SwingUtilities.invokeLater(() -> System.out.println(new javax.swing.JLabel("Hello").getText()));
    }
}
