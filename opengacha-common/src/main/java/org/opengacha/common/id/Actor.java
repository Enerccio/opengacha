package org.opengacha.common.id;

/** Who made a change: an admin user, a player acting on their own account, or a named automated process. */
public record Actor(String id) {

    public Actor {
        if (id == null || id.isBlank() || id.length() > 64) {
            throw new IllegalArgumentException("Actor ID must be 1 to 64 characters");
        }
    }

    @Override
    public String toString() {
        return id;
    }
}
