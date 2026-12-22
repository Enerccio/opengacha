package org.opengacha.designer.workspace;

/** Something the user has to know or decide, such as a file that changed on disk. */
public class WorkspaceException extends RuntimeException {

    public WorkspaceException(String message) {
        super(message);
    }
}
