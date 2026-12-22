package org.opengacha.designer.yaml;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class YamlTextTest {

    private static final String FILE = """
            # ★ odds 🎲
            table:
              id: a          # the name
              tiers:
                - rarity: 5  # top
                  base: 6_000
                  resets: [x, y]
                # the filler
                - { rarity: 3, base: remainder }

            ---
            # second
            shop: { id: "s", "offers": [] }
            """;

    private final YamlText file = YamlText.of(FILE);

    @Test
    void setChangesOnlyTheValue() {
        assertThat(file.set(YamlPath.of(0, "table", "tiers", 0, "base"), "7_000").text())
                .isEqualTo(FILE.replace("6_000", "7_000"));
        assertThat(file.set(YamlPath.of(1, "shop", "id"), "t: u").text()).isEqualTo(FILE.replace("\"s\"", "\"t: u\""));
        assertThat(file.set(YamlPath.of(0, "table", "id"), "b").text()).isEqualTo(FILE.replace("id: a ", "id: b "));
        assertThat(file.set(YamlPath.of(0, "table", "tiers", 1, "base"), 5).text())
                .isEqualTo(FILE.replace("base: remainder", "base: 5"));
    }

    @Test
    void aMissingKeyIsAddedInTheStyleAroundIt() {
        assertThat(file.set(YamlPath.of(0, "table", "tiers", 0, "pity"), Map.of("hard", 90)).text())
                .isEqualTo(FILE.replace("resets: [x, y]\n", "resets: [x, y]\n      pity: { hard: 90 }\n"));
        assertThat(file.set(YamlPath.of(0, "table", "tiers", 1, "note"), "x").text())
                .isEqualTo(FILE.replace("remainder }", "remainder, note: x }"));
    }

    @Test
    void listsGrowAndShrink() {
        YamlPath tiers = YamlPath.of(0, "table", "tiers");
        assertThat(file.append(tiers.then(0, "resets"), "z").text()).isEqualTo(FILE.replace("[x, y]", "[x, y, z]"));
        assertThat(file.append(tiers, new LinkedHashMap<>(Map.of("rarity", 2))).text())
                .isEqualTo(FILE.replace("remainder }\n", "remainder }\n    - rarity: 2\n"));
        assertThat(file.append(YamlPath.of(1, "shop", "offers"), "o").text()).isEqualTo(FILE.replace("[]", "[o]"));
        assertThat(file.insert(tiers, 1, Map.of("rarity", 4)).text())
                .isEqualTo(FILE.replace("    - { rarity: 3", "    - rarity: 4\n    - { rarity: 3"));
        assertThat(file.insert(tiers.then(0, "resets"), 0, "w").text()).isEqualTo(FILE.replace("[x, y]", "[w, x, y]"));
        assertThat(file.remove(tiers.then(0, "resets", 0)).text()).isEqualTo(FILE.replace("[x, y]", "[y]"));
        assertThat(file.remove(tiers.then(0, "resets", 1)).text()).isEqualTo(FILE.replace("[x, y]", "[x]"));
        assertThat(file.remove(tiers.then(1)).text()).isEqualTo(FILE.replace("    - { rarity: 3, base: remainder }\n", ""));
        assertThat(file.remove(tiers.then(0)).text()).contains("# the filler").doesNotContain("top");
        assertThat(file.remove(tiers.then(0)).remove(tiers.then(0)).get(tiers)).contains(List.of());
    }

    @Test
    void removingTheFirstKeyOfAListItemKeepsTheItem() {
        assertThat(file.remove(YamlPath.of(0, "table", "tiers", 0, "rarity")).text()).contains("    - base: 6_000\n");
    }

    @Test
    void documentsAreAddedCopiedAndRemoved() {
        assertThat(file.addDocument(Map.of("banner", Map.of("id", "x"))).text()).isEqualTo(FILE + "\n---\nbanner: { id: x }\n");
        assertThat(file.copySection(YamlPath.of(0, "table")).text()).startsWith(FILE).endsWith("- { rarity: 3, base: remainder }\n")
                .contains("# top").matches(text -> text.split("# the name", -1).length == 3);
        assertThat(file.removeDocument(1).text()).isEqualTo(FILE.substring(0, FILE.indexOf("---")));
        assertThat(file.removeDocument(0).text()).isEqualTo("# ★ odds 🎲\n" + FILE.substring(FILE.indexOf("# second")));
        assertThat(YamlText.of("# only a comment").addDocument(Map.of("a", 1)).text()).isEqualTo("# only a comment\na: 1\n");
    }

    @Test
    void windowsLineEndingsStay() {
        YamlText windows = YamlText.of("a:\r\n  b: 1\r\nc: 2");
        assertThat(windows.set(YamlPath.of(0, "a", "d"), 3).text()).isEqualTo("a:\r\n  b: 1\r\n  d: 3\r\nc: 2");
        assertThat(windows.set(YamlPath.of(0, "e"), 3).text()).isEqualTo("a:\r\n  b: 1\r\nc: 2\r\ne: 3\r\n");
    }

    @Test
    void emptyValuesAndTextBlocks() {
        assertThat(YamlText.of("a:\nb: 1\n").set(YamlPath.of(0, "a"), 2).text()).isEqualTo("a: 2\nb: 1\n");
        YamlText block = YamlText.of("a: |\n  one\n  two\nb: 1\n");
        assertThat(block.set(YamlPath.of(0, "a"), "x\ny").text()).isEqualTo("a: \"x\\ny\"\nb: 1\n");
        assertThat(YamlText.of("a:\n  - 1\n  - 2\nb: 1\n").set(YamlPath.of(0, "a"), List.of()).text()).isEqualTo("a: []\nb: 1\n");
    }

    @Test
    void whatCantBeEditedSafelyIsRefused() {
        assertThatThrownBy(() -> YamlText.of("a: &x { b: 1 }\nc: *x\n").set(YamlPath.of(0, "a", "b"), 2))
                .isInstanceOf(CannotEditException.class);
        assertThatThrownBy(() -> YamlText.of("a: &x { b: 1 }\nc: *x\n").set(YamlPath.of(0, "c", "b"), 2))
                .isInstanceOf(CannotEditException.class);
        assertThatThrownBy(() -> YamlText.of("a: 1\na: 2\n").set(YamlPath.of(0, "a"), 2)).isInstanceOf(CannotEditException.class);
        assertThatThrownBy(() -> YamlText.of("a: &x [*x]\n")).isInstanceOf(CannotEditException.class);
        assertThatThrownBy(() -> YamlText.of("a: [")).isInstanceOf(CannotEditException.class);
    }

    @ParameterizedTest
    @ValueSource(strings = {"", " x", "null", "~", "a # b", "a, b", "a: b", "- a", "'", "\"q\"", "{", "[x]", "*a", "&a", "!t", "%", "@", "`",
            "line\nbreak", "tab\t", "\u0007", "🎲★", "true", "1_000", "---", "\\n", "item:*", "a#b", "?", "|", ">"})
    void anyTextSurvives(String value) {
        for (YamlPath path : List.of(YamlPath.of(0, "table", "id"), YamlPath.of(0, "table", "tiers", 0, "resets", 0), YamlPath.of(1, "shop", "id"))) {
            assertThat(file.set(path, value).get(path)).contains(value);
        }
        assertThat(file.set(YamlPath.of(0, "table", "tiers", 0, value), "v").get(YamlPath.of(0, "table", "tiers", 0, value))).contains("v");
    }

    /** Every value in the shipped examples can be changed, and every entry removed, with nothing else affected. */
    @ParameterizedTest
    @ValueSource(strings = {"acquisition", "banners", "campaigns", "catalog", "currencies", "jurisdiction_policies", "limited_char",
            "limited_duo", "limited_spark", "limited_weapon", "price_catalog", "rewards", "shop", "standard", "store_products"})
    void theExampleFilesCanBeEditedEverywhere(String name) throws IOException {
        String text;
        try (var in = YamlTextTest.class.getResourceAsStream("/opengacha/examples/" + name + ".yaml")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        YamlText example = YamlText.of(text);
        List<YamlPath> paths = new ArrayList<>();
        for (int i = 0; i < example.documents().size(); i++) {
            collect(example.documents().get(i), YamlPath.of(i), paths);
        }
        assertThat(paths).isNotEmpty();
        long comments = text.lines().filter(line -> line.contains("#")).count();
        for (YamlPath path : paths) {
            Object value = example.get(path).orElseThrow();
            if (value instanceof String) {
                YamlText changed = example.set(path, "changed");
                assertThat(changed.text().lines().count()).isEqualTo(text.lines().count());
                assertThat(changed.text().lines().filter(line -> line.contains("#")).count()).isEqualTo(comments);
                assertThat(changed.set(path, value).documents()).isEqualTo(example.documents());
            } else if (value instanceof List) {
                example.append(path, Map.of("new", List.of(1, 2)));
            } else {
                example.set(path.then("new_key"), Map.of("a", 1));
            }
            example.remove(path);
        }
    }

    private static void collect(Object value, YamlPath path, List<YamlPath> out) {
        if (!path.steps().isEmpty()) {
            out.add(path);
        }
        if (value instanceof Map<?, ?> map) {
            map.forEach((key, item) -> collect(item, path.then(key), out));
        } else if (value instanceof List<?> list) {
            for (int i = 0; i < list.size(); i++) {
                collect(list.get(i), path.then(i), out);
            }
        }
    }
}
