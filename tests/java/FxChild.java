import java.net.*;
import java.nio.file.*;

// The client lives in the parent. The application supplies JavaFX.
public class FxChild {
    public static void main(String[] args) throws Exception {
        URL[] urls = new URL[args.length];
        for (int i = 0; i < args.length; i++) urls[i] = Path.of(args[i]).toUri().toURL();
        try (URLClassLoader loader = new URLClassLoader(urls)) {
            Thread.currentThread().setContextClassLoader(loader);
            loader.loadClass("FxFreeze").getMethod("main",String[].class).invoke(null,(Object)new String[0]);
        }
    }
}
