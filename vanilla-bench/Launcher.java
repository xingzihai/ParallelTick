package bench;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;

/**
 * Both Mojang's signed classes and our unsigned 1.20.1 test use the unnamed package.
 * Keep them in separate loaders. All server classes come from the parent loader.
 */
public final class Launcher {
    public static void main(String[] args) throws Exception {
        var parent = Launcher.class.getClassLoader();
        var testClasses = Path.of("test-classes").toUri().toURL();
        var tests = new URLClassLoader(new URL[]{testClasses}, parent);
        Class<?> test = Class.forName("VanillaBench", true, tests);
        test.getMethod("start").invoke(null);
        // The server thread still needs tests after main returns.
        // GameTestServer exits this process on completion.
    }
}
