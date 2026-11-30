package dev.vexelray.maistro.assets;

import dev.vexelray.maistro.author.Author;
import dev.vexelray.maistro.spi.FileNames;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** A session's assets as a value, and what an address is found to be on disk (docs/sessions.md, <i>Assets</i>). */
class AssetsTest {

    @TempDir
    Path work;

    private static Asset folder(String address) {
        return new Asset(Asset.Kind.FOLDER, address, "", Author.PERSON, 1L);
    }

    @Test
    void eachAddressIsListedOnceInTheOrderAdded() {
        Assets a = Assets.NONE.with(folder("C:/lib")).with(new Asset(Asset.Kind.URL, "https://x.dev", "docs",
                Author.AGENT, 2L)).with(folder("C:/lib").withNote("again"));
        assertEquals(List.of("C:/lib", "https://x.dev"), a.entries().stream().map(Asset::address).toList());
        assertEquals("again", a.find("C:/lib").orElseThrow().note(), "the same address takes the new one's place");
        assertEquals(List.of("C:/lib"), a.folders(), "only folders are given as --add-dir");
        assertEquals(List.of("https://x.dev"), a.without("C:/lib").entries().stream().map(Asset::address).toList());
        assertTrue(a.without("C:/nowhere") == a, "taking out what is not there changes nothing");
        assertEquals("the docs", a.noted("https://x.dev", "the docs").find("https://x.dev").orElseThrow().note());
    }

    @Test
    void aNoteIsOneLineAndNotTooLong() {
        assertEquals("the shared library", Asset.note("  the shared\n  library \r\n"));
        assertEquals(Asset.NOTE_MAX, Asset.note("x".repeat(500)).length());
        assertEquals("", Asset.note(null));
    }

    @Test
    void theAgentIsToldEachInALine() {
        Assets a = Assets.NONE.with(folder("C:/lib").withNote("the shared library"))
                .with(new Asset(Asset.Kind.URL, "https://x.dev", "", Author.AGENT, 2L));
        String p = a.prompt();
        assertTrue(p.contains("\n- folder C:/lib: the shared library (added by you)"), p);
        assertTrue(p.contains("\n- url https://x.dev (added by the agent)"), p);
        assertEquals("", Assets.NONE.prompt(), "none, nothing said");
    }

    @Test
    void aKindOrWhoNotKnownReadsAsSomethingListed() {
        assertEquals(Asset.Kind.REPOSITORY, Asset.Kind.named("repository"));
        assertEquals(Asset.Kind.FILE, Asset.Kind.named("hologram"));
        assertEquals(Author.AGENT, Author.named("agent"));
        assertEquals(Author.PERSON, Author.named(""));
        assertTrue(Asset.Kind.REPOSITORY.isFolder());
        assertFalse(Asset.Kind.URL.isFolder());
    }

    private AssetCheck check() {
        return new AssetCheck(FileNames.current(), work);
    }

    @Test
    void aFolderAFileAndARepositoryAreFoundAsWhatTheyAre() throws Exception {
        Path lib = Files.createDirectories(work.resolve("lib"));
        Path repo = Files.createDirectories(work.resolve("repo/.git")).getParent();
        Path notes = Files.writeString(work.resolve("notes.md"), "hi");

        AssetCheck.Found f = check().check(lib.toString());
        assertEquals(Asset.Kind.FOLDER, f.kind());
        assertEquals(lib.toRealPath().toString(), f.address(), "listed by its real path");
        assertEquals(Asset.Kind.REPOSITORY, check().check(repo.toString()).kind());
        assertEquals(Asset.Kind.FILE, check().check(notes.toString()).kind());
        assertEquals(lib.toRealPath().toString(), check().check("lib").address(), "relative to the working folder");
        assertEquals(lib.toRealPath().toString(), check().check("\"" + lib + "\"").address(),
                "a path pasted in quotes");
        assertEquals(f.address(), check().check(lib + "/./").address(), "two spellings, one asset");
    }

    @Test
    void whatIsNotThereOrNotAnAddressIsRefusedSayingWhy() {
        AssetCheck.Found missing = check().check("no-such-folder");
        assertFalse(missing.ok());
        assertTrue(missing.problem().startsWith("There is nothing at "), missing.problem());
        assertFalse(check().check("   ").ok());
        assertFalse(check().check("https://").ok(), "a web address needs a host");
        assertFalse(check().check("http://exa mple.com").ok());
    }

    @Test
    void aWebAddressIsTakenAsGiven() {
        AssetCheck.Found u = check().check(" https://docs.example.com/guide?x=1 ");
        assertEquals(Asset.Kind.URL, u.kind());
        assertEquals("https://docs.example.com/guide?x=1", u.address());
    }
}
