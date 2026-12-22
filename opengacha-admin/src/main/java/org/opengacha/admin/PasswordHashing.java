package org.opengacha.admin;

/** A slow, salted password hash. */
public interface PasswordHashing {

    String hash(String password);

    boolean matches(String password, String hash);
}
