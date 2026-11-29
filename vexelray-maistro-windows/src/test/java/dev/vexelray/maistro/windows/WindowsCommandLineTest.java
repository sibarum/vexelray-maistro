package dev.vexelray.maistro.windows;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.List;
import org.junit.jupiter.api.Test;

/** The quoting the C runtime undoes: each case is what {@code CommandLineToArgvW} reads back as the arguments given. */
class WindowsCommandLineTest {

    private static String one(String arg) {
        StringBuilder sb = new StringBuilder();
        WindowsCommandLine.quote(sb, arg);
        return sb.toString();
    }

    @Test
    void plainArgumentsAreLeftAlone() {
        assertEquals("C:\\a\\b.exe --x=1 -Dk=v", WindowsCommandLine.join(List.of("C:\\a\\b.exe", "--x=1", "-Dk=v")));
    }

    @Test
    void spacesAndEmptinessAreQuoted() {
        assertEquals("\"C:\\Program Files\\x\"", one("C:\\Program Files\\x"));
        assertEquals("\"\"", one(""));
        assertEquals("\"a\tb\"", one("a\tb"));
    }

    @Test
    void aQuoteInsideIsEscaped() {
        assertEquals("\"say \\\"hi\\\"\"", one("say \"hi\""));
    }

    @Test
    void backslashesBeforeAQuoteAreDoubled() {
        // a\" : the backslash is doubled and the quote escaped, so the C runtime reads back a\"
        assertEquals("\"a\\\\\\\"\"", one("a\\\""));
    }

    @Test
    void trailingBackslashesBeforeTheClosingQuoteAreDoubled() {
        // A folder with a space ending in \ must not escape the closing quote.
        assertEquals("\"C:\\a b\\\\\"", one("C:\\a b\\"));
    }

    @Test
    void backslashesElsewhereAreThemselves() {
        assertEquals("\"C:\\a b\\c\"", one("C:\\a b\\c"));
    }
}
