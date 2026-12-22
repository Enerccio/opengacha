package org.opengacha.config;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.opengacha.config.yaml.Location;
import org.opengacha.config.yaml.YamlNode;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.MarkedYAMLException;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * Parses YAML text into {@link YamlNode}s. Only composes the node graph, never constructs Java
 * objects, so arbitrary tags can't run code. Duplicate keys and non-scalar keys are problems.
 */
final class YamlParser {

    private YamlParser() {}

    /** Every document in the source; a syntax error becomes a problem and yields no documents. */
    static List<YamlNode> parse(ConfigSource source, Problems problems) {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(50);
        options.setCodePointLimit(10 * 1024 * 1024);
        Yaml yaml = new Yaml(new SafeConstructor(options));
        List<YamlNode> documents = new ArrayList<>();
        try {
            for (Node node : yaml.composeAll(new StringReader(source.text()))) {
                if (node != null) {
                    documents.add(convert(node, source.name(), problems, Collections.newSetFromMap(new IdentityHashMap<>())));
                }
            }
        } catch (MarkedYAMLException e) {
            Mark mark = e.getProblemMark() != null ? e.getProblemMark() : e.getContextMark();
            problems.add(location(source.name(), mark), "", "YAML syntax error: " + e.getProblem());
            return List.of();
        } catch (RuntimeException e) {
            problems.add(new Location(source.name(), 1, 1), "", "YAML error: " + e.getMessage());
            return List.of();
        }
        return documents;
    }

    /** @param open the nodes {@code node} is inside of: an alias can make a node contain itself */
    private static YamlNode convert(Node node, String file, Problems problems, Set<Node> open) {
        Location location = location(file, node.getStartMark());
        if (!open.add(node)) {
            problems.add(location, "", "a value can't contain itself through an alias");
            return new YamlNode.ScalarNode(location, null);
        }
        YamlNode converted = switch (node) {
            case ScalarNode scalar -> new YamlNode.ScalarNode(location,
                    Tag.NULL.equals(scalar.getTag()) ? null : scalar.getValue());
            case SequenceNode sequence -> new YamlNode.ListNode(location,
                    sequence.getValue().stream().map(item -> convert(item, file, problems, open)).toList());
            case MappingNode mapping -> {
                Map<String, YamlNode.Entry> entries = new LinkedHashMap<>();
                for (NodeTuple tuple : mapping.getValue()) {
                    Location keyLocation = location(file, tuple.getKeyNode().getStartMark());
                    if (!(tuple.getKeyNode() instanceof ScalarNode key) || Tag.NULL.equals(key.getTag())) {
                        problems.add(keyLocation, "", "mapping keys must be plain values");
                        continue;
                    }
                    YamlNode.Entry previous = entries.get(key.getValue());
                    if (previous != null) {
                        problems.add(keyLocation, "", "key '" + key.getValue() + "' appears more than once (first at line "
                                + previous.keyLocation().line() + ")");
                        continue;
                    }
                    entries.put(key.getValue(), new YamlNode.Entry(key.getValue(), keyLocation,
                            convert(tuple.getValueNode(), file, problems, open)));
                }
                yield new YamlNode.MapNode(location, entries);
            }
            default -> throw new IllegalStateException("Unexpected YAML node: " + node.getNodeId());
        };
        open.remove(node);
        return converted;
    }

    private static Location location(String file, Mark mark) {
        return mark == null ? new Location(file, 1, 1) : new Location(file, mark.getLine() + 1, mark.getColumn() + 1);
    }
}
