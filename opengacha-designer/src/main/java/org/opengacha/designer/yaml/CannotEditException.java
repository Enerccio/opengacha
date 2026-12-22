package org.opengacha.designer.yaml;

/** An edit that can't be made without touching something else; the text is unchanged. */
public class CannotEditException extends RuntimeException {

    public CannotEditException(String message) {
        super(message);
    }
}
