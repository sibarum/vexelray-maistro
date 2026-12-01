package dev.vexelray.maistro.host;

import java.lang.management.ManagementFactory;
import java.util.ArrayList;
import java.util.List;

/**
 * The program that starts this application again, without its arguments: the executable of a native image, or the
 * {@code java} launcher with this JVM's options, its class path and its main class. A session host is the same
 * program with {@code --session-host} ({@link HostProcess}), so it is started with this and its own arguments, and so
 * runs under the same options ({@code -Dmaistro.home}, {@code -Dbuild.dir}) as the window that started it.
 *
 * <p>The framework works this out for a restart ({@code Relaunch.current}), but only behind the {@code Shell}, which
 * no part may take; this is that method's rule, copied (framework-notes FN-14).
 */
public final class HostCommand {

    private HostCommand() {
    }

    /**
     * This program.
     *
     * @throws IllegalStateException when this process cannot say how it was started
     */
    public static List<String> current() {
        String program = ProcessHandle.current().info().command()
                .orElseThrow(() -> new IllegalStateException("the operating system does not say which program this "
                        + "process is"));
        if ("runtime".equals(System.getProperty("org.graalvm.nativeimage.imagecode"))) {
            List<String> launcher = new ArrayList<>();
            launcher.add(program);
            launcher.addAll(forwarded());
            return List.copyOf(launcher);
        }
        List<String> launcher = new ArrayList<>();
        launcher.add(program);
        launcher.addAll(ManagementFactory.getRuntimeMXBean().getInputArguments());
        addMain(launcher);
        return List.copyOf(launcher);
    }

    /** The properties a child of a native image is to be started with, if this process has them. */
    private static final List<String> FORWARD = List.of("build.dir", "log.dir", "log.level", "automation",
            "maistro.compact", "maistro.compact.window", "maistro.compact.keep", "maistro.fork", "maistro.fork.rest",
            "maistro.fork.every");

    /**
     * The {@code -D} options this native image was started with that its children must have too, since a native image
     * has no list of its input arguments: the application's home ({@code <app>.home}, which moves everything it
     * keeps), where its build is ({@code build.dir}, which places its logs), the log's own settings, and
     * {@code automation}. On a JVM they are among the input arguments already. Without them a host started from a
     * window run with {@code -Dmaistro.home} would keep its log, and look for windows, in the real home.
     */
    static List<String> forwarded() {
        List<String> out = new ArrayList<>();
        for (String name : System.getProperties().stringPropertyNames().stream().sorted().toList()) {
            boolean appHome = name.endsWith(".home") && !name.startsWith("java.") && !name.startsWith("user.")
                    && !name.startsWith("jdk.") && !name.startsWith("graalvm.") && !name.startsWith("sun.");
            if (appHome || FORWARD.contains(name)) {
                out.add("-D" + name + "=" + System.getProperty(name));
            }
        }
        return out;
    }

    /** The class path or module and the main class, added to {@code launcher}. */
    private static void addMain(List<String> launcher) {
        String module = System.getProperty("jdk.module.main");
        if (module != null && !module.isBlank()) {
            String path = System.getProperty("jdk.module.path", "");
            if (!path.isBlank()) {
                launcher.add("-p");
                launcher.add(path);
            }
            String cls = System.getProperty("jdk.module.main.class", "");
            launcher.add("-m");
            launcher.add(cls.isBlank() ? module : module + "/" + cls);
            return;
        }
        String command = System.getProperty("sun.java.command", "").strip();
        if (command.isEmpty()) {
            throw new IllegalStateException("the JVM does not say which class it was started with");
        }
        // The class (or jar), then main's arguments, joined with spaces: the first word is the class, since a class
        // name has none. A jar's path might, which is why a jar is recognised by what the whole command starts with.
        String classPath = System.getProperty("java.class.path", "");
        if (!classPath.isBlank() && command.startsWith(classPath) && classPath.endsWith(".jar")) {
            launcher.add("-jar");
            launcher.add(classPath);
            return;
        }
        int space = command.indexOf(' ');
        String main = space < 0 ? command : command.substring(0, space);
        if (!classPath.isBlank()) {
            launcher.add("-cp");
            launcher.add(classPath);
        }
        launcher.add(main);
    }
}
