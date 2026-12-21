package org.opengacha.console.ui;

import com.vaadin.flow.component.button.Button;
import com.vaadin.flow.component.button.ButtonVariant;
import com.vaadin.flow.component.dialog.Dialog;
import com.vaadin.flow.component.html.Paragraph;
import com.vaadin.flow.component.textfield.TextField;
import java.util.function.Consumer;

/** A dialog asking for one line of text, such as the reason for a change. */
public final class Prompt {

    private Prompt() {}

    /**
     * @param required whether the text must not be blank
     * @param then receives the stripped text; runs only on confirm
     */
    public static void ask(String title, String explanation, String label, boolean required, Consumer<String> then) {
        Dialog dialog = new Dialog();
        dialog.setHeaderTitle(title);
        TextField text = new TextField(label);
        text.setWidthFull();
        text.setRequired(required);
        dialog.add(new Paragraph(explanation), text);
        Button confirm = new Button("Confirm", click -> {
            if (required && text.getValue().isBlank()) {
                text.setInvalid(true);
                text.setErrorMessage("Required");
                return;
            }
            dialog.close();
            then.accept(text.getValue().strip());
        });
        confirm.addThemeVariants(ButtonVariant.PRIMARY);
        dialog.getFooter().add(new Button("Cancel", click -> dialog.close()), confirm);
        dialog.open();
        text.focus();
    }
}
