package org.opengacha.designer.workspace;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Optional;
import java.util.SortedMap;
import java.util.TreeMap;
import java.util.function.UnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.jspecify.annotations.Nullable;
import org.opengacha.designer.yaml.CannotEditException;
import org.opengacha.designer.yaml.YamlText;

/**
 * The open bundle: the YAML files directly in one directory. Edits stay in memory until
 * {@link #save()}, which writes the changed files back and nothing else. Every browser tab works
 * on the same bundle; an edit names the revision it was made on, and is refused if another tab
 * has changed something since.
 */
public final class Workspace {

    public static final List<String> EXAMPLE_FILES = List.of("acquisition", "banners", "campaigns", "catalog", "currencies",
            "jurisdiction_policies", "limited_char", "limited_duo", "limited_spark", "limited_weapon", "price_catalog", "rewards", "shop",
            "standard", "store_products");

    private static final Pattern FILE_NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]*\\.ya?ml");
    private static final int MAX_UNDO = 200;

    private @Nullable Snapshot current;
    private long revision;
    private final Deque<SortedMap<String, String>> undo = new ArrayDeque<>();
    private final Deque<SortedMap<String, String>> redo = new ArrayDeque<>();

    /** Opens a directory; unsaved edits to the one open before are dropped. */
    public synchronized void open(Path directory) {
        Path real;
        try {
            real = directory.toRealPath();
        } catch (IOException e) {
            throw new WorkspaceException("There is no directory " + directory);
        }
        if (!Files.isDirectory(real)) {
            throw new WorkspaceException(directory + " is not a directory");
        }
        SortedMap<String, String> files = read(real);
        undo.clear();
        redo.clear();
        current = Snapshot.of(++revision, real, files, files);
    }

    /** Fills an empty or new directory with the example bundle and opens it. */
    public synchronized void createExample(Path directory) {
        try {
            Files.createDirectories(directory);
            try (Stream<Path> existing = Files.list(directory)) {
                if (existing.findAny().isPresent()) {
                    throw new WorkspaceException(directory + " is not empty");
                }
            }
            for (String name : EXAMPLE_FILES) {
                try (InputStream in = Snapshot.class.getResourceAsStream("/opengacha/examples/" + name + ".yaml")) {
                    Files.copy(java.util.Objects.requireNonNull(in, name), directory.resolve(name + ".yaml"));
                }
            }
        } catch (IOException e) {
            throw new WorkspaceException("Can't write the example to " + directory + ": " + e.getMessage());
        }
        open(directory);
    }

    public synchronized Optional<Snapshot> current() {
        return Optional.ofNullable(current);
    }

    public synchronized Snapshot snapshot() {
        if (current == null) {
            throw new WorkspaceException("No bundle is open");
        }
        return current;
    }

    /** Applies an edit to one file. */
    public Snapshot edit(long basedOn, String file, UnaryOperator<YamlText> edit) {
        return change(basedOn, files -> {
            String text = files.get(file);
            if (text == null) {
                throw new CannotEditException("There is no file " + file);
            }
            files.put(file, edit.apply(YamlText.of(text)).text());
        });
    }

    /** Replaces a file's whole text, valid or not. */
    public Snapshot replace(long basedOn, String file, String text) {
        return change(basedOn, files -> {
            String old = files.get(file);
            if (old == null) {
                throw new CannotEditException("There is no file " + file);
            }
            // browsers send plain newlines
            files.put(file, old.contains("\r\n") ? text.replace("\r\n", "\n").replace("\n", "\r\n") : text);
        });
    }

    public Snapshot addFile(long basedOn, String name) {
        if (!FILE_NAME.matcher(name).matches()) {
            throw new CannotEditException("A file name has letters, digits, '.', '_' and '-', and ends in .yaml");
        }
        return change(basedOn, files -> {
            if (files.keySet().stream().anyMatch(name::equalsIgnoreCase)) {
                throw new CannotEditException("There already is a file " + name);
            }
            files.put(name, "");
        });
    }

    private synchronized Snapshot change(long basedOn, java.util.function.Consumer<SortedMap<String, String>> change) {
        Snapshot before = snapshot();
        if (before.revision() != basedOn) {
            throw new WorkspaceException("The bundle was changed in another tab. This page now shows the latest; please repeat your edit.");
        }
        SortedMap<String, String> files = new TreeMap<>(before.files());
        change.accept(files);
        if (files.equals(before.files())) {
            return before;
        }
        undo.push(before.files());
        if (undo.size() > MAX_UNDO) {
            undo.removeLast();
        }
        redo.clear();
        return show(files, before.saved());
    }

    private Snapshot show(SortedMap<String, String> files, SortedMap<String, String> saved) {
        current = Snapshot.of(++revision, snapshot().directory(), files, saved);
        return current;
    }

    public synchronized boolean canUndo() {
        return !undo.isEmpty();
    }

    public synchronized boolean canRedo() {
        return !redo.isEmpty();
    }

    public synchronized void undo() {
        step(undo, redo);
    }

    public synchronized void redo() {
        step(redo, undo);
    }

    private void step(Deque<SortedMap<String, String>> from, Deque<SortedMap<String, String>> to) {
        if (!from.isEmpty()) {
            to.push(snapshot().files());
            show(from.pop(), snapshot().saved());
        }
    }

    /**
     * Writes the changed files.
     *
     * @return their names
     * @throws WorkspaceException if one of them has changed on disk since it was opened; nothing is
     *     written then
     */
    public synchronized List<String> save() {
        Snapshot now = snapshot();
        List<String> changed = now.changedFiles();
        SortedMap<String, String> onDisk = read(now.directory());
        List<String> conflicts = changed.stream()
                .filter(name -> !java.util.Objects.equals(onDisk.get(name), now.saved().get(name))).toList();
        if (!conflicts.isEmpty()) {
            throw new WorkspaceException("Not saved: " + String.join(", ", conflicts) + " changed on disk since you opened the bundle. "
                    + "Reload to see that version; your unsaved edits are lost then.");
        }
        SortedMap<String, String> saved = new TreeMap<>(now.saved());
        for (String name : changed) {
            String text = now.files().get(name);
            write(now.directory().resolve(name), text);
            saved.put(name, text);
            show(now.files(), saved); // what is written counts as saved even if the next file fails
        }
        return changed;
    }

    /** Whether the files on disk differ from what was opened or last saved. */
    public synchronized boolean changedOnDisk() {
        Snapshot now = snapshot();
        return !read(now.directory()).equals(now.saved());
    }

    /** Reads the directory again and drops unsaved edits. */
    public synchronized void reload() {
        open(snapshot().directory());
    }

    private static void write(Path file, String text) {
        try {
            Path target = Files.exists(file) ? file.toRealPath() : file; // a link stays a link
            Path temporary = Files.createTempFile(target.getParent(), "." + target.getFileName(), ".tmp");
            try {
                Files.writeString(temporary, text, StandardCharsets.UTF_8);
                if (Files.getFileStore(target.getParent()).supportsFileAttributeView("posix")) {
                    Files.setPosixFilePermissions(temporary, Files.exists(target) ? Files.getPosixFilePermissions(target)
                            : java.nio.file.attribute.PosixFilePermissions.fromString("rw-r--r--"));
                }
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } finally {
                Files.deleteIfExists(temporary);
            }
        } catch (IOException e) {
            throw new WorkspaceException("Can't write " + file + ": " + e.getMessage());
        }
    }

    private static SortedMap<String, String> read(Path directory) {
        SortedMap<String, String> files = new TreeMap<>();
        try (Stream<Path> list = Files.list(directory)) {
            for (Path file : list.filter(Files::isRegularFile).toList()) {
                String name = file.getFileName().toString();
                if (!name.startsWith(".") && (name.endsWith(".yaml") || name.endsWith(".yml"))) {
                    try {
                        files.put(name, Files.readString(file, StandardCharsets.UTF_8));
                    } catch (java.nio.charset.CharacterCodingException e) {
                        throw new WorkspaceException(name + " is not UTF-8 text");
                    }
                }
            }
        } catch (IOException | UncheckedIOException e) {
            throw new WorkspaceException("Can't read " + directory + ": " + e.getMessage());
        }
        return files;
    }
}
