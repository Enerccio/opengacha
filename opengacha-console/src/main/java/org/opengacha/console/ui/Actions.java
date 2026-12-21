package org.opengacha.console.ui;

import com.vaadin.flow.component.notification.Notification;
import com.vaadin.flow.component.notification.NotificationVariant;
import com.vaadin.flow.spring.security.AuthenticationContext;
import java.util.function.Supplier;
import org.opengacha.common.error.DomainException;
import org.opengacha.common.id.Actor;
import org.opengacha.config.InvalidConfigException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Running console actions: the acting user, and success or the reason for failure as a notification. */
public final class Actions {

    private static final Logger LOG = LoggerFactory.getLogger(Actions.class);

    private Actions() {}

    public static Actor actor(AuthenticationContext authentication) {
        return new Actor(authentication.getPrincipalName().orElseThrow(() -> new IllegalStateException("Not signed in")));
    }

    /** Runs the action; shows {@code success} or the error. Returns whether it succeeded. */
    public static boolean run(Runnable action, String success) {
        return call(() -> {
            action.run();
            return Boolean.TRUE;
        }, success) != null;
    }

    /** Runs the action; shows {@code success} (if not null) or the error. Returns its result, null on failure. */
    public static <T> T call(Supplier<T> action, String success) {
        try {
            T result = action.get();
            if (success != null) {
                Notification.show(success, 3000, Notification.Position.BOTTOM_END).addThemeVariants(NotificationVariant.SUCCESS);
            }
            return result;
        } catch (DomainException e) {
            error(e.getMessage());
        } catch (InvalidConfigException e) {
            error(e.getMessage());
        } catch (RuntimeException e) {
            LOG.warn("Console action failed", e);
            error("Failed: " + e);
        }
        return null;
    }

    public static void error(String message) {
        Notification notification = new Notification(message, 8000, Notification.Position.MIDDLE);
        notification.addThemeVariants(NotificationVariant.ERROR);
        notification.open();
    }
}
