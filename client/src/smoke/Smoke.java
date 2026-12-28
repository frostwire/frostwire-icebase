import com.frostwire.icebase.Icebase;

/** Runs the finished jar on the oldest Java it supports. */
public class Smoke {
    public static void main(String[] args) {
        Icebase.configure().url("http://127.0.0.1:9").app("app").preview(true).install();
        throw new IllegalStateException("private", new ArithmeticException());
    }
}
