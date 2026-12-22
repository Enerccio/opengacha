package org.opengacha.designer.workspace;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.opengacha.designer.yaml.CannotEditException;
import org.opengacha.designer.yaml.YamlPath;

class WorkspaceTest {

    @TempDir
    Path directory;

    private final Workspace workspace = new Workspace();

    @BeforeEach
    void open() {
        workspace.createExample(directory);
    }

    @Test
    void theExampleHasNoProblemsAndEverythingIsListed() {
        Snapshot snapshot = workspace.snapshot();
        assertThat(snapshot.problems()).isEmpty();
        assertThat(snapshot.config()).isNotNull();
        assertThat(snapshot.definitions("rate_table")).extracting(Definition::name)
                .contains("limited_char v1", "cosmetic_roll v1", "standard v1");
        assertThat(snapshot.definitions()).extracting(Definition::section).containsAll(Definition.SECTIONS);
        assertThat(snapshot.changedFiles()).isEmpty();
    }

    @Test
    void saveWritesOnlyTheEditedFile() throws IOException {
        Path file = directory.resolve("limited_char.yaml");
        String before = Files.readString(file);
        var untouched = Files.getLastModifiedTime(directory.resolve("shop.yaml"));
        Definition table = workspace.snapshot().definition("rate_table", "limited_char", "1").orElseThrow();

        workspace.edit(workspace.snapshot().revision(), table.file(), yaml -> yaml.set(table.path().then("tiers", 0, "base"), "7_000"));
        assertThat(Files.readString(file)).isEqualTo(before);
        assertThat(workspace.save()).containsExactly("limited_char.yaml");

        assertThat(Files.readString(file)).isEqualTo(before.replace("base: 6_000 ", "base: 7_000 "));
        assertThat(Files.getLastModifiedTime(directory.resolve("shop.yaml"))).isEqualTo(untouched);
        assertThat(workspace.snapshot().changedFiles()).isEmpty();
        try (var files = Files.list(directory)) {
            assertThat(files.count()).isEqualTo(Workspace.EXAMPLE_FILES.size());
        }
    }

    @Test
    void aFileThatChangedOnDiskIsNotOverwritten() throws IOException {
        Path file = directory.resolve("shop.yaml");
        workspace.replace(workspace.snapshot().revision(), "shop.yaml", "# mine\n");
        Files.writeString(file, "# theirs\n");
        assertThat(workspace.changedOnDisk()).isTrue();
        assertThatThrownBy(workspace::save).isInstanceOf(WorkspaceException.class).hasMessageContaining("shop.yaml");
        assertThat(Files.readString(file)).isEqualTo("# theirs\n");
        workspace.reload();
        assertThat(workspace.snapshot().files()).containsEntry("shop.yaml", "# theirs\n");
    }

    @Test
    void anEditBasedOnAnOldRevisionIsRefused() {
        long old = workspace.snapshot().revision();
        workspace.addFile(old, "more.yaml");
        assertThatThrownBy(() -> workspace.replace(old, "more.yaml", "x")).isInstanceOf(WorkspaceException.class);
    }

    @Test
    void undoAndRedo() {
        Snapshot start = workspace.snapshot();
        workspace.replace(start.revision(), "shop.yaml", "");
        workspace.undo();
        assertThat(workspace.snapshot().files()).isEqualTo(start.files());
        workspace.redo();
        assertThat(workspace.snapshot().files()).containsEntry("shop.yaml", "");
        assertThat(workspace.canRedo()).isFalse();
    }

    @Test
    void problemsPointAtTheDefinition() {
        Definition banner = workspace.snapshot().definition("banner", "weapon_2027_01", null).orElseThrow();
        Snapshot broken = workspace.edit(workspace.snapshot().revision(), banner.file(),
                yaml -> yaml.set(banner.path().then("base", "rate_table"), Map.of("id", "nope", "version", 1)));
        assertThat(broken.config()).isNull();
        assertThat(broken.problemsOf(banner)).isNotEmpty();
        assertThat(broken.savedConfig()).isPresent();
    }

    @Test
    void aProblemIsFoundAtItsValue() {
        Definition table = workspace.snapshot().definition("rate_table", "limited_char", "1").orElseThrow();
        YamlPath hard = table.path().then("tiers", 0, "pity", "hard");
        Definition type = workspace.snapshot().definition("banner_types", "standard", null).orElseThrow();
        YamlPath pool = type.path().then("pity_pool");
        workspace.edit(workspace.snapshot().revision(), table.file(), yaml -> yaml.set(hard, "abc"));
        Snapshot broken = workspace.edit(workspace.snapshot().revision(), type.file(), yaml -> yaml.set(pool, "nope"));
        assertThat(broken.problemAt(table.file(), hard)).hasValueSatisfying(message -> assertThat(message).contains("abc"));
        assertThat(broken.problemAt(table.file(), table.path().then("tiers", 1, "pity", "hard"))).isEmpty();
        assertThat(broken.problemAt(type.file(), pool)).isPresent();
    }

    @Test
    void anOversizedPityChainIsAProblemAsOnImport() {
        Definition table = workspace.snapshot().definition("rate_table", "limited_char", "1").orElseThrow();
        Snapshot large = workspace.edit(workspace.snapshot().revision(), table.file(), yaml -> yaml
                .set(table.path().then("tiers", 0, "pity", "hard"), 900).set(table.path().then("tiers", 0, "pity", "curve", "start"), 880).set(table.path().then("tiers", 1, "pity", "hard"), 300));
        assertThat(large.problems()).hasSize(1).first().satisfies(problem -> assertThat(problem.message()).contains("since_5"));
    }

    @Test
    void invalidYamlIsKeptAndReported() {
        Snapshot broken = workspace.replace(workspace.snapshot().revision(), "shop.yaml", "shop: [");
        assertThat(broken.problems()).anySatisfy(problem -> assertThat(problem.location().file()).isEqualTo("shop.yaml"));
        assertThat(broken.definitions("shop")).isEmpty();
        assertThat(workspace.replace(broken.revision(), "shop.yaml", "shop: &a [*a]").problems()).isNotEmpty();
    }

    @Test
    void fileNamesStayInTheDirectory() {
        for (String name : new String[] {"../x.yaml", "a/b.yaml", ".x.yaml", "x.txt", "", "SHOP.yaml"}) {
            assertThatThrownBy(() -> workspace.addFile(workspace.snapshot().revision(), name)).isInstanceOf(CannotEditException.class);
        }
    }

    @Test
    void anExampleNeverOverwritesAnything() {
        assertThatThrownBy(() -> workspace.createExample(directory)).isInstanceOf(WorkspaceException.class);
        assertThat(YamlPath.of(0, "a", 1, "b")).hasToString("a[1].b");
    }
}
