package org.opengacha.console.catalog;

import com.vaadin.flow.component.UI;
import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.html.H2;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.html.Pre;
import com.vaadin.flow.component.orderedlayout.HorizontalLayout;
import com.vaadin.flow.component.orderedlayout.VerticalLayout;
import com.vaadin.flow.component.upload.Upload;
import com.vaadin.flow.router.PageTitle;
import com.vaadin.flow.router.Route;
import com.vaadin.flow.server.streams.UploadHandler;
import com.vaadin.flow.spring.security.AuthenticationContext;
import jakarta.annotation.security.RolesAllowed;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.opengacha.catalog.CatalogImport;
import org.opengacha.catalog.ImportReport;
import org.opengacha.config.ConfigLoader;
import org.opengacha.config.ConfigSource;
import org.opengacha.config.LoadedConfig;
import org.opengacha.console.Roles;
import org.opengacha.console.ui.Actions;
import org.opengacha.persistence.TransactionRunner;

/**
 * Imports a configuration bundle: the complete set of files, checked as a whole. New and changed
 * rate tables, banners and shops become drafts that a second person approves.
 */
@Route("import")
@PageTitle("Import")
@RolesAllowed({Roles.CATALOG, Roles.ADMIN})
public class ImportView extends VerticalLayout {

    private final TransactionRunner transactions;
    private final CatalogImport importer;
    private final AuthenticationContext authentication;
    private final Map<String, String> uploaded = new LinkedHashMap<>();
    private final Pre result = new Pre();
    private final Paragraph files = new Paragraph("No files uploaded.");

    public ImportView(TransactionRunner transactions, CatalogImport importer, AuthenticationContext authentication) {
        this.transactions = transactions;
        this.importer = importer;
        this.authentication = authentication;

        Button example = new Button("Import the example bundle", click -> importSources(ExampleBundle.sources()));
        example.addThemeVariants(ButtonVariant.PRIMARY);

        Upload upload = new Upload(UploadHandler.inMemory((metadata, data) -> {
            String name = metadata.fileName();
            String text = new String(data, StandardCharsets.UTF_8);
            UI ui = UI.getCurrent();
            synchronized (uploaded) {
                uploaded.put(name, text);
            }
            if (ui != null) {
                ui.access(this::showFiles);
            }
        }));
        upload.setAcceptedFileTypes(".yaml", ".yml");
        upload.setMaxFiles(200);
        upload.addAllFinishedListener(event -> showFiles());
        Button importUploaded = new Button("Import uploaded files", click -> {
            List<ConfigSource> sources = new ArrayList<>();
            synchronized (uploaded) {
                uploaded.forEach((name, text) -> sources.add(new ConfigSource(name, text)));
            }
            if (sources.isEmpty()) {
                Actions.error("Upload the bundle's YAML files first");
                return;
            }
            importSources(sources);
        });
        Button clear = new Button("Clear", click -> {
            synchronized (uploaded) {
                uploaded.clear();
            }
            showFiles();
        });

        result.setWidthFull();
        result.getStyle().set("white-space", "pre-wrap");
        add(new H2("Import configuration"),
                new Paragraph("The example bundle is opengacha-config's example game configuration, plus a limited banner "
                        + "(demo_limited) and a shop (demo_shop) that are open now."),
                example,
                new H2("Or upload a bundle"),
                new Paragraph("Upload every file of the bundle: the import checks them together, and anything the bundle "
                        + "no longer has is deprecated. Files that hold only campaigns can be uploaded by themselves."),
                upload, files, new HorizontalLayout(importUploaded, clear), result);
    }

    private void showFiles() {
        synchronized (uploaded) {
            files.setText(uploaded.isEmpty() ? "No files uploaded." : uploaded.size() + " file(s): " + String.join(", ", uploaded.keySet()));
        }
    }

    private void importSources(List<ConfigSource> sources) {
        ImportReport report = Actions.call(() -> {
            LoadedConfig config = ConfigLoader.load(sources);
            return transactions.inTransaction(dsl -> importer.importConfig(dsl, config, Actions.actor(authentication)));
        }, "Imported");
        if (report == null) {
            result.setText("");
            return;
        }
        StringBuilder text = new StringBuilder();
        section(text, "Created", report.created());
        section(text, "Updated", report.updated());
        section(text, "Deprecated", report.deprecated());
        text.append("Unchanged: ").append(report.unchanged().size()).append("\n");
        result.setText(text.toString());
    }

    private static void section(StringBuilder text, String title, List<String> lines) {
        if (lines.isEmpty()) {
            return;
        }
        text.append(title).append(" (").append(lines.size()).append("):\n");
        lines.forEach(line -> text.append("  ").append(line).append("\n"));
    }
}
