import com.sun.jna.NativeLibrary;

/** Offscreen-only entrypoint, loaded before Forge initializes GLFW. */
public final class Launch {
    private static final NativeLibrary GLFW =
            NativeLibrary.getInstance(System.getProperty("org.lwjgl.glfw.libname"));

    public static void main(String[] args) throws ReflectiveOperationException {
        // GLFW 3.4 constants are absent from the game's LWJGL 3.3.1 Java bindings.
        int platformHint = 0x50003;
        int nullPlatform = 0x60005;
        GLFW.getFunction("glfwInitHint").invokeVoid(new Object[]{platformHint, nullPlatform});
        System.out.println("PTCLIENT null-ready");
        Class.forName("cpw.mods.bootstraplauncher.BootstrapLauncher")
                .getMethod("main", String[].class).invoke(null, (Object) args);
    }
}
