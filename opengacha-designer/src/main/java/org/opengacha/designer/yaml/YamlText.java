package org.opengacha.designer.yaml;

import java.io.StringReader;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.yaml.snakeyaml.DumperOptions.FlowStyle;
import org.yaml.snakeyaml.DumperOptions.ScalarStyle;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;
import org.yaml.snakeyaml.error.Mark;
import org.yaml.snakeyaml.error.YAMLException;
import org.yaml.snakeyaml.nodes.CollectionNode;
import org.yaml.snakeyaml.nodes.MappingNode;
import org.yaml.snakeyaml.nodes.Node;
import org.yaml.snakeyaml.nodes.NodeTuple;
import org.yaml.snakeyaml.nodes.ScalarNode;
import org.yaml.snakeyaml.nodes.SequenceNode;
import org.yaml.snakeyaml.nodes.Tag;

/**
 * The text of a YAML file, and edits to it. An edit replaces only the characters of the value it
 * changes, so comments, key order and formatting stay as they were.
 *
 * <p>Every edit is checked before it is returned: the new text is parsed again and must hold
 * exactly the old values with that one change. If it doesn't (anchors shared by two places, for
 * example), the edit is refused with a {@link CannotEditException} and nothing changes.
 */
public final class YamlText {

    private final String text;
    private final List<Node> nodes;
    private final List<@Nullable Object> documents;
    private final boolean irregular;

    private YamlText(String text, List<Node> nodes) {
        this.text = text;
        this.nodes = nodes;
        boolean[] irregularKeys = {false};
        List<@Nullable Object> plain = new ArrayList<>();
        for (Node node : nodes) {
            plain.add(plain(node, irregularKeys, Collections.newSetFromMap(new IdentityHashMap<>())));
        }
        this.documents = Collections.unmodifiableList(plain);
        this.irregular = irregularKeys[0];
    }

    /** @throws CannotEditException if it is not valid YAML */
    public static YamlText of(String text) {
        LoaderOptions options = new LoaderOptions();
        options.setMaxAliasesForCollections(50);
        options.setCodePointLimit(10 * 1024 * 1024);
        List<Node> nodes = new ArrayList<>();
        try {
            new Yaml(new SafeConstructor(options)).composeAll(new StringReader(text)).forEach(nodes::add);
        } catch (YAMLException e) {
            throw new CannotEditException("The file is not valid YAML: " + e.getMessage());
        }
        return new YamlText(text, List.copyOf(nodes));
    }

    public String text() {
        return text;
    }

    /** The values: maps in file order, lists, strings (whatever their YAML type) and null. */
    public List<@Nullable Object> documents() {
        return documents;
    }

    /** The value at a path; empty if there is none or it is null. */
    public Optional<Object> get(YamlPath path) {
        if (path.document() < 0 || path.document() >= documents.size()) {
            return Optional.empty();
        }
        Object value = documents.get(path.document());
        for (Object step : path.steps()) {
            value = child(value, step);
        }
        return Optional.ofNullable(value);
    }

    /** The line a value starts on, from 1; for a mapping entry, its key's line. */
    public int line(YamlPath path) {
        Node node = nodes.get(path.document());
        int line = node.getStartMark().getLine();
        for (Object step : path.steps()) {
            if (node instanceof MappingNode mapping && step instanceof String key && tuple(mapping, key) != null) {
                NodeTuple tuple = tuple(mapping, key);
                line = tuple.getKeyNode().getStartMark().getLine();
                node = tuple.getValueNode();
            } else if (node instanceof SequenceNode list && step instanceof Integer index && index < list.getValue().size()) {
                node = list.getValue().get(index);
                line = node.getStartMark().getLine();
            } else {
                break;
            }
        }
        return line + 1;
    }

    // ---------------------------------------------------------------- edits

    /** Sets a value; a key that is not there yet is added at the end of its mapping. */
    public YamlText set(YamlPath path, @Nullable Object newValue) {
        Object value = YamlWriter.plain(newValue);
        List<@Nullable Object> expected = copyForEdit(path);
        Object parent = container(expected, path);
        if (parent instanceof List<?> && !(path.last() instanceof Integer index && index < ((List<?>) parent).size())) {
            throw new CannotEditException(path + " is not in the file");
        }
        put(parent, path.last(), value);
        Node node = node(path.parent());
        if (node instanceof MappingNode mapping) {
            NodeTuple tuple = tuple(mapping, (String) path.last());
            return tuple == null ? checked(insert(mapping, (String) path.last(), value), expected)
                    : checked(replace(offsetAfterColon(tuple), tuple.getValueNode(), value, mapping.getFlowStyle()), expected);
        }
        SequenceNode list = (SequenceNode) node;
        Node item = list.getValue().get((Integer) path.last());
        return checked(replace(start(item), item, value, list.getFlowStyle()), expected);
    }

    /** Adds an item to the end of a list; a list that is not there yet is created. */
    public YamlText append(YamlPath path, @Nullable Object newValue) {
        Object value = YamlWriter.plain(newValue);
        if (get(path).isEmpty()) {
            return set(path, Collections.singletonList(value));
        }
        List<@Nullable Object> expected = copyForEdit(path);
        if (!(child(container(expected, path), path.last()) instanceof List<?> target)) {
            throw new CannotEditException(path + " is not a list");
        }
        add(target, value);
        SequenceNode list = (SequenceNode) node(path);
        if (list.getValue().isEmpty()) {
            return checked(splice(start(list), end(list), YamlWriter.flow(List.of(java.util.Objects.requireNonNullElse(value, "null")))),
                    expected);
        }
        Node last = list.getValue().getLast();
        if (list.getFlowStyle() == FlowStyle.FLOW) {
            return checked(splice(end(last), end(last), ", " + YamlWriter.flow(value)), expected);
        }
        int column = column(dash(last));
        String item = "- " + YamlWriter.block(value, column + 2);
        return checked(insertLine(end(last), column, item), expected);
    }

    /** Adds an item before the one at {@code index}; at the end if there is none. */
    public YamlText insert(YamlPath path, int index, @Nullable Object newValue) {
        if (!(get(path).orElse(null) instanceof List<?> now) || index >= now.size()) {
            return append(path, newValue);
        }
        Object value = YamlWriter.plain(newValue);
        List<@Nullable Object> expected = copyForEdit(path);
        List<@Nullable Object> added = new ArrayList<>((List<?>) java.util.Objects.requireNonNull(child(container(expected, path), path.last())));
        added.add(index, value);
        put(container(expected, path), path.last(), added);
        SequenceNode list = (SequenceNode) node(path);
        Node next = list.getValue().get(index);
        if (list.getFlowStyle() == FlowStyle.FLOW) {
            return checked(splice(start(next), start(next), YamlWriter.flow(value) + ", "), expected);
        }
        int column = column(dash(next));
        int at = lineStart(dash(next));
        return checked(splice(at, at, " ".repeat(column) + "- " + lines(YamlWriter.block(value, column + 2)) + newline()), expected);
    }

    /** Removes a mapping entry or a list item. Comments on lines of their own stay. */
    public YamlText remove(YamlPath path) {
        List<@Nullable Object> expected = copyForEdit(path);
        Object parent = container(expected, path);
        if (parent instanceof Map<?, ?> map && map.containsKey(path.last())) {
            map.remove(path.last());
        } else if (parent instanceof List<?> list && path.last() instanceof Integer index && index < list.size()) {
            list.remove((int) index);
        } else {
            throw new CannotEditException(path + " is not in the file");
        }
        Node node = node(path.parent());
        List<int[]> spans = new ArrayList<>();
        int position;
        if (node instanceof MappingNode mapping) {
            mapping.getValue().forEach(tuple -> spans.add(new int[] {start(tuple.getKeyNode()), end(tuple)}));
            position = mapping.getValue().indexOf(tuple(mapping, (String) path.last()));
        } else {
            boolean block = ((CollectionNode<?>) node).getFlowStyle() != FlowStyle.FLOW;
            ((SequenceNode) node).getValue().forEach(item -> spans.add(new int[] {block ? dash(item) : start(item), end(item)}));
            position = (Integer) path.last();
        }
        if (spans.size() == 1) {
            String empty = node instanceof MappingNode ? "{}" : "[]";
            return checked(splice(spans.getFirst()[0] < start(node) ? spans.getFirst()[0] : start(node), end(node), empty), expected);
        }
        int[] span = spans.get(position);
        if (((CollectionNode<?>) node).getFlowStyle() == FlowStyle.FLOW) {
            return checked(position + 1 < spans.size() ? splice(span[0], spans.get(position + 1)[0], "")
                    : splice(spans.get(position - 1)[1], span[1], ""), expected);
        }
        int line = lineStart(span[0]);
        if (text.substring(line, span[0]).isBlank()) {
            return checked(splice(line, nextLine(span[1]), ""), expected);
        }
        // the first entry shares its line with a dash
        if (position + 1 == spans.size()) {
            throw new CannotEditException("Can't remove " + path + " here; edit the file as text");
        }
        return checked(splice(span[0], spans.get(position + 1)[0], ""), expected);
    }

    /** Adds a document to the end of the file. */
    public YamlText addDocument(Map<String, ?> document) {
        Object value = YamlWriter.plain(document);
        List<@Nullable Object> expected = copy();
        expected.add(value);
        String body = lines(YamlWriter.block(value, 0)) + newline();
        if (nodes.isEmpty()) {
            String head = text.isBlank() || text.endsWith("\n") ? text : text + newline();
            return checked(head + body, expected);
        }
        return checked(text + (text.endsWith("\n") ? "" : newline()) + newline() + "---" + newline() + body, expected);
    }

    /** Copies a top-level section into a new document at the end, as written, comments included. */
    public YamlText copySection(YamlPath section) {
        NodeTuple tuple = tuple((MappingNode) nodes.get(section.document()), (String) section.last());
        List<@Nullable Object> expected = copy();
        Map<String, @Nullable Object> added = new LinkedHashMap<>();
        added.put((String) section.last(), copy(get(section).orElse(null)));
        expected.add(added);
        String body = text.substring(start(tuple.getKeyNode()), nextLine(end(tuple)));
        return checked(text + (text.endsWith("\n") ? "" : newline()) + newline() + "---" + newline() + body
                + (body.endsWith("\n") ? "" : newline()), expected);
    }

    /** Removes a whole document, with the comments in it. */
    public YamlText removeDocument(int document) {
        List<@Nullable Object> expected = copy();
        expected.remove(document);
        int first = start(nodes.get(document));
        int from = -1;
        int to = -1;
        for (int line = 0; line < text.length(); line = nextLine(line)) {
            if (text.startsWith("---", line)) {
                if (line <= first) {
                    from = line;
                } else if (to < 0) {
                    to = line;
                }
            }
        }
        if (from < 0) { // the first document: keep the comments that open the file
            return checked(text.substring(0, first) + (to < 0 ? "" : text.substring(nextLine(to))), expected);
        }
        return checked(text.substring(0, from) + (to < 0 ? "" : text.substring(to)), expected);
    }

    // ---------------------------------------------------------------- text

    private String replace(int from, Node old, @Nullable Object value, FlowStyle around) {
        int begin = start(old);
        int end = end(old);
        if (value instanceof String string && old instanceof ScalarNode scalar && !scalar.isPlain()
                && scalar.getScalarStyle() != ScalarStyle.LITERAL && scalar.getScalarStyle() != ScalarStyle.FOLDED) {
            return splice(begin, end, YamlWriter.quoted(string)); // stays quoted
        }
        // a value on lines of its own moves up behind the key, unless a comment is between them
        boolean ownLine = old instanceof CollectionNode<?> collection && collection.getFlowStyle() != FlowStyle.FLOW
                || begin == end;
        if (from < begin && ownLine && text.substring(from, begin).isBlank()) {
            begin = from;
        }
        boolean space = begin > 0 && !Character.isWhitespace(text.charAt(begin - 1)) && "[{".indexOf(text.charAt(begin - 1)) < 0;
        return splice(begin, end, (space ? " " : "") + YamlWriter.flow(value));
    }

    private String insert(MappingNode mapping, String key, @Nullable Object value) {
        List<NodeTuple> tuples = mapping.getValue();
        String name = YamlWriter.scalar(key);
        if (tuples.isEmpty()) {
            return splice(start(mapping), end(mapping), YamlWriter.flow(Collections.singletonMap(key, value)));
        }
        int end = end(tuples.getLast());
        if (mapping.getFlowStyle() == FlowStyle.FLOW) {
            return splice(end, end, ", " + name + ": " + YamlWriter.flow(value));
        }
        int column = column(start(tuples.getFirst().getKeyNode()));
        return insertLine(end, column, YamlWriter.entry(name, value, column));
    }

    /** A new line after the one {@code offset} is on. */
    private String insertLine(int offset, int column, String line) {
        int at = nextLine(offset);
        String before = at > 0 && text.charAt(at - 1) != '\n' ? newline() : "";
        return splice(at, at, before + " ".repeat(column) + lines(line) + newline());
    }

    private String splice(int from, int to, String with) {
        return text.substring(0, from) + with + text.substring(to);
    }

    private String lines(String written) {
        return written.replace("\n", newline());
    }

    private String newline() {
        return text.contains("\r\n") ? "\r\n" : "\n";
    }

    private int lineStart(int offset) {
        return text.lastIndexOf('\n', offset - 1) + 1;
    }

    private int nextLine(int offset) {
        int newline = text.indexOf('\n', offset);
        return newline < 0 ? text.length() : newline + 1;
    }

    private int column(int offset) {
        return offset - lineStart(offset);
    }

    private int offset(Mark mark) {
        return text.offsetByCodePoints(0, mark.getIndex()); // marks count code points
    }

    private int start(Node node) {
        return offset(node.getStartMark());
    }

    /** Where a node's own text ends; the parser's end mark of a block includes what follows it. */
    private int end(Node node) {
        if (node instanceof CollectionNode<?> collection && collection.getFlowStyle() != FlowStyle.FLOW) {
            return switch (node) {
                case MappingNode mapping when !mapping.getValue().isEmpty() -> end(mapping.getValue().getLast());
                case SequenceNode list when !list.getValue().isEmpty() -> end(list.getValue().getLast());
                default -> offset(node.getEndMark());
            };
        }
        int end = offset(node.getEndMark());
        if (node instanceof ScalarNode scalar
                && (scalar.getScalarStyle() == ScalarStyle.LITERAL || scalar.getScalarStyle() == ScalarStyle.FOLDED)) {
            while (end > 0 && Character.isWhitespace(text.charAt(end - 1))) {
                end--;
            }
        }
        return end;
    }

    private int end(NodeTuple tuple) {
        int key = offset(tuple.getKeyNode().getEndMark());
        int start = start(tuple.getValueNode());
        int end = end(tuple.getValueNode());
        if (start < key) {
            throw new CannotEditException("This part of the file uses an alias (*name); edit it as text");
        }
        return end;
    }

    private int offsetAfterColon(NodeTuple tuple) {
        end(tuple);
        int colon = text.indexOf(':', offset(tuple.getKeyNode().getEndMark()));
        return colon < 0 ? start(tuple.getValueNode()) : colon + 1;
    }

    private int dash(Node item) {
        int at = start(item) - 1;
        while (at >= 0 && Character.isWhitespace(text.charAt(at))) {
            at--;
        }
        if (at < 0 || text.charAt(at) != '-') {
            throw new CannotEditException("Can't change this list here; edit the file as text");
        }
        return at;
    }

    // ---------------------------------------------------------------- values

    private YamlText checked(String changed, List<@Nullable Object> expected) {
        YamlText result;
        try {
            result = of(changed);
        } catch (CannotEditException e) {
            throw new CannotEditException("Can't make this change without rewriting more of the file; edit it as text");
        }
        if (!result.documents.equals(expected)) {
            throw new CannotEditException("Can't make this change without changing something else; edit the file as text");
        }
        return result;
    }

    private List<@Nullable Object> copyForEdit(YamlPath path) {
        if (irregular) {
            throw new CannotEditException("The file has a key twice, or a key that is not a plain value; fix that as text first");
        }
        if (path.steps().isEmpty() || path.document() < 0 || path.document() >= nodes.size()) {
            throw new CannotEditException("Nothing to edit at " + path);
        }
        return copy();
    }

    private List<@Nullable Object> copy() {
        List<@Nullable Object> all = new ArrayList<>();
        documents.forEach(document -> all.add(copy(document)));
        return all;
    }

    private static @Nullable Object copy(@Nullable Object value) {
        return YamlWriter.plain(value);
    }

    private static Object container(List<@Nullable Object> documents, YamlPath path) {
        Object value = documents.get(path.document());
        for (Object step : path.parent().steps()) {
            value = child(value, step);
        }
        if (value instanceof Map && path.last() instanceof String || value instanceof List && path.last() instanceof Integer) {
            return value;
        }
        throw new CannotEditException(path.parent() + " can't hold " + path.last());
    }

    private static @Nullable Object child(@Nullable Object value, Object step) {
        if (value instanceof Map<?, ?> map && step instanceof String) {
            return map.get(step);
        }
        return value instanceof List<?> list && step instanceof Integer index && index >= 0 && index < list.size()
                ? list.get(index) : null;
    }

    @SuppressWarnings("unchecked") // copies hold only what plain() makes
    private static void put(Object container, Object step, @Nullable Object value) {
        if (container instanceof Map<?, ?> map) {
            ((Map<String, @Nullable Object>) map).put((String) step, value);
        } else {
            ((List<@Nullable Object>) container).set((Integer) step, value);
        }
    }

    @SuppressWarnings("unchecked")
    private static void add(List<?> list, @Nullable Object value) {
        ((List<@Nullable Object>) list).add(value);
    }

    private Node node(YamlPath path) {
        Node node = nodes.get(path.document());
        for (Object step : path.steps()) {
            node = step instanceof String key ? tuple((MappingNode) node, key).getValueNode()
                    : ((SequenceNode) node).getValue().get((Integer) step);
        }
        return node;
    }

    private static @Nullable NodeTuple tuple(MappingNode mapping, String key) {
        for (NodeTuple tuple : mapping.getValue()) {
            if (tuple.getKeyNode() instanceof ScalarNode scalar && scalar.getValue().equals(key)) {
                return tuple;
            }
        }
        return null;
    }

    private static @Nullable Object plain(Node node, boolean[] irregular, Set<Node> open) {
        if (!open.add(node)) {
            throw new CannotEditException("The file contains itself through an alias");
        }
        Object value = switch (node) {
            case ScalarNode scalar -> Tag.NULL.equals(scalar.getTag()) ? null : scalar.getValue();
            case SequenceNode list -> {
                List<@Nullable Object> items = new ArrayList<>();
                list.getValue().forEach(item -> items.add(plain(item, irregular, open)));
                yield items;
            }
            case MappingNode mapping -> {
                Map<String, @Nullable Object> entries = new LinkedHashMap<>();
                for (NodeTuple tuple : mapping.getValue()) {
                    if (!(tuple.getKeyNode() instanceof ScalarNode key) || entries.containsKey(key.getValue())) {
                        irregular[0] = true;
                        continue;
                    }
                    entries.put(key.getValue(), plain(tuple.getValueNode(), irregular, open));
                }
                yield entries;
            }
            default -> throw new CannotEditException("Unexpected YAML: " + node.getNodeId());
        };
        open.remove(node);
        return value;
    }
}
