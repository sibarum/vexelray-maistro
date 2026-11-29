package dev.vexelray.maistro.host;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What a native image passes on to the processes it starts (a session host, its hop, a window): the properties that
 * move what it keeps and where it logs, which a native image cannot list as a JVM lists its input arguments.
 */
class HostCommandTest {

    @Test
    void anApplicationsHomeAndItsLogSettingsArePassedOnAndTheJvmsOwnAreNot() {
        System.setProperty("maistro-command-test.home", "C:/tmp/home");
        System.setProperty("build.dir", "C:/tmp/target");
        try {
            List<String> passed = HostCommand.forwarded();
            assertTrue(passed.contains("-Dmaistro-command-test.home=C:/tmp/home"), passed.toString());
            assertTrue(passed.contains("-Dbuild.dir=C:/tmp/target"), passed.toString());
            assertFalse(passed.stream().anyMatch(p -> p.startsWith("-Djava.home=") || p.startsWith("-Duser.home=")),
                    "the JVM's and the person's own homes are theirs: " + passed);
        } finally {
            System.clearProperty("maistro-command-test.home");
            System.clearProperty("build.dir");
        }
    }
}
