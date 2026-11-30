package dev.subtlespark.changelines;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import static org.junit.Assert.*;

public class GitLogNumstatTest {
    @Rule public TemporaryFolder temporary = new TemporaryFolder();
    private Path repo;

    private String git(String... args) throws Exception {
        var command = new ArrayList<>(List.of("git", "-c", "user.name=ChangeLines Test",
                "-c", "user.email=test@example.invalid", "-c", "commit.gpgSign=false"));
        command.addAll(List.of(args));
        var process = new ProcessBuilder(command).directory(repo.toFile()).redirectErrorStream(true).start();
        String output = new String(process.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(output, 0, process.waitFor());
        return output.stripTrailing();
    }

    private String commit(String name) throws Exception {
        git("add", "-A");
        git("commit", "-qm", name, "--allow-empty");
        return git("rev-parse", "HEAD");
    }

    @Test public void readsExactCommitsIncludingFirstParentMerge() throws Exception {
        repo = temporary.newFolder().toPath();
        git("init", "-qb", "main");
        Files.writeString(repo.resolve("old"), "one\ntwo\nthree\n");
        String root = commit("root");
        Files.move(repo.resolve("old"), repo.resolve("new\tname"));
        String rename = commit("rename");
        Files.writeString(repo.resolve("new\tname"), "one\nfour\n");
        Files.writeString(repo.resolve("second"), "five\nsix\n");
        String edit = commit("edit");
        git("checkout", "-qb", "side");
        Files.writeString(repo.resolve("side"), "a\nb\nc\n");
        commit("side");
        git("checkout", "-q", "main");
        Files.write(repo.resolve("binary"), new byte[]{0, 2, 3});
        String binary = commit("binary");
        git("merge", "-q", "--no-ff", "-m", "merge", "side");
        String merge = git("rev-parse", "HEAD");
        Files.write(repo.resolve("binary"), new byte[]{0, 5});
        Files.writeString(repo.resolve("third"), "hello\n");
        String mixed = commit("mixed");
        String empty = commit("empty");
        var args = new ArrayList<>(List.of("show"));
        args.addAll(GitLogNumstat.OPTIONS);
        args.addAll(List.of(edit, binary, merge, root, mixed, empty, rename, "--"));
        var totals = GitLogNumstat.parse(git(args.toArray(String[]::new)).lines().toList());
        assertEquals(7, totals.size());
        assertEquals("+3 −0", totals.get(root).display());
        assertEquals("+0 −0", totals.get(rename).display());
        assertEquals("+3 −2", totals.get(edit).display());
        assertEquals("—", totals.get(binary).display());
        assertEquals("+3 −0", totals.get(merge).display());
        assertEquals("+1 −0", totals.get(mixed).display());
        assertEquals("+0 −0", totals.get(empty).display());
    }

    @Test public void malformedOutputCannotProduceZero() {
        assertThrows(IllegalArgumentException.class,
                () -> GitLogNumstat.parse(List.of("@commit", "unexpected output")));
        assertTrue(GitLogNumstat.parse(List.of()).isEmpty());
    }
}
