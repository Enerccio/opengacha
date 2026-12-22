package org.opengacha.designer.workspace;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;
import org.opengacha.config.BundleChecks;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.InvalidConfigException;
import org.opengacha.config.LoadedConfig;
import org.opengacha.config.LongRunRates;
import org.opengacha.config.Problem;
import org.opengacha.designer.yaml.CannotEditException;
import org.opengacha.designer.yaml.YamlPath;
import org.opengacha.designer.yaml.YamlText;
import org.opengacha.simulator.ExactAnalysis;
import org.opengacha.simulator.StateBound;
import org.opengacha.simulator.StateLimitException;

/**
 * The bundle at one moment, unsaved edits included.
 *
 * @param files the text of every file
 * @param saved the text of every file on disk
 * @param parsed the files that are valid YAML
 * @param config the loaded configuration; null while it has problems the loader refuses
 * @param problems what import would refuse
 */
public record Snapshot(long revision, Path directory, SortedMap<String, String> files, SortedMap<String, String> saved,
        Map<String, YamlText> parsed, List<Definition> definitions, @Nullable LoadedConfig config, List<Problem> problems) {

    /** The loader names a definition in its paths: {@code rate_table(standard v1).tiers[0].base}. */
    private static final Pattern VERSION_IN_PATH = Pattern.compile("\\([^)]*\\)");

    static Snapshot of(long revision, Path directory, SortedMap<String, String> files, SortedMap<String, String> saved) {
        Map<String, YamlText> parsed = new LinkedHashMap<>();
        List<Definition> definitions = new ArrayList<>();
        files.forEach((name, text) -> {
            try {
                YamlText yaml = YamlText.of(text);
                parsed.put(name, yaml);
                define(name, yaml, definitions);
            } catch (CannotEditException e) {
                // the loader reports what is wrong with it
            }
        });
        LoadedConfig config = null;
        List<Problem> problems;
        try {
            config = load(files);
            problems = new ArrayList<>(BundleChecks.check(config));
            for (var table : config.rateTables().values()) {
                StateBound bound = StateBound.of(table.table());
                if (table.longRunRates() == LongRunRates.EXACT && bound.states() > ExactAnalysis.DEFAULT_MAX_STATES) {
                    problems.add(new Problem(table.location(), "rate_table(" + table.ref() + ")",
                            new StateLimitException(bound, ExactAnalysis.DEFAULT_MAX_STATES).getMessage()));
                }
            }
        } catch (InvalidConfigException e) {
            problems = e.problems();
        }
        return new Snapshot(revision, directory, Collections.unmodifiableSortedMap(new TreeMap<>(files)),
                Collections.unmodifiableSortedMap(new TreeMap<>(saved)), Map.copyOf(parsed), List.copyOf(definitions), config,
                List.copyOf(problems));
    }

    private static LoadedConfig load(Map<String, String> files) {
        return ConfigLoader.load(files.entrySet().stream().map(file -> new ConfigSource(file.getKey(), file.getValue())).toList());
    }

    /** The configuration as it is on disk; empty if that has problems. */
    public Optional<LoadedConfig> savedConfig() {
        try {
            return Optional.of(load(saved));
        } catch (InvalidConfigException e) {
            return Optional.empty();
        }
    }

    private static void define(String file, YamlText yaml, List<Definition> out) {
        for (int i = 0; i < yaml.documents().size(); i++) {
            if (!(yaml.documents().get(i) instanceof Map<?, ?> document)) {
                continue;
            }
            for (Map.Entry<?, ?> entry : document.entrySet()) {
                String section = (String) entry.getKey();
                YamlPath path = YamlPath.of(i, section);
                if (!Definition.BY_ID.contains(section)) {
                    out.add(Definition.of(section, file, path, entry.getValue()));
                } else if (entry.getValue() instanceof Map<?, ?> byId) {
                    byId.keySet().forEach(id -> out.add(new Definition(section, (String) id, null, file, path.then(id))));
                }
            }
        }
    }

    public List<Definition> definitions(String section) {
        return definitions.stream().filter(definition -> definition.section().equals(section)).toList();
    }

    public Optional<Definition> definition(String section, String id, @Nullable String version) {
        return definitions(section).stream()
                .filter(found -> found.id().equals(id) && java.util.Objects.equals(found.version(), version)).findFirst();
    }

    public Optional<Object> value(String file, YamlPath path) {
        YamlText yaml = parsed.get(file);
        return yaml == null ? Optional.empty() : yaml.get(path);
    }

    /** The definition a line is in: the last one that starts at or above it. */
    public Optional<Definition> definitionAt(String file, int line) {
        YamlText yaml = parsed.get(file);
        return yaml == null ? Optional.empty() : definitions.stream()
                .filter(definition -> definition.file().equals(file) && yaml.line(definition.path()) <= line)
                .max(Comparator.comparingInt(definition -> yaml.line(definition.path())));
    }

    public List<Problem> problemsOf(Definition definition) {
        return problems.stream()
                .filter(problem -> definitionAt(problem.location().file(), problem.location().line())
                        .filter(found -> found.file().equals(definition.file()) && found.path().equals(definition.path())).isPresent())
                .toList();
    }

    /** What is wrong with exactly this value. */
    public Optional<String> problemAt(String file, YamlPath path) {
        String wanted = path.toString();
        return problems.stream()
                .filter(problem -> problem.location().file().equals(file)
                        && VERSION_IN_PATH.matcher(problem.path()).replaceFirst("").equals(wanted)
                        && definitionAt(file, problem.location().line()).filter(found -> found.path().document() == path.document()).isPresent())
                .map(Problem::message).findFirst();
    }

    public boolean changed(String file) {
        return !java.util.Objects.equals(files.get(file), saved.get(file));
    }

    public List<String> changedFiles() {
        return files.keySet().stream().filter(this::changed).toList();
    }
}
