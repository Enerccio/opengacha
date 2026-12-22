package org.opengacha.designer.ui;

import com.vaadin.flow.component.dependency.StyleSheet;
import com.vaadin.flow.component.page.AppShellConfigurator;
import com.vaadin.flow.server.AppShellSettings;
import com.vaadin.flow.theme.aura.Aura;

/** The page shell: the Aura theme and the designer's own styles. */
@StyleSheet(Aura.STYLESHEET)
@StyleSheet("designer.css")
public class DesignerShell implements AppShellConfigurator {

    @Override
    public void configurePage(AppShellSettings settings) {
        settings.setPageTitle("OpenGacha designer");
    }
}
