package com.kharmine.common.application.identity;

/** 비밀번호 해시 (Argon2id, ARCH 10장). */
public interface PasswordHasher {

    String hash(String rawPassword);

    boolean matches(String rawPassword, String hash);
}
