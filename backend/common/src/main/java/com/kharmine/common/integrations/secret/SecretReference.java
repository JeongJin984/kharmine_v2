package com.kharmine.common.integrations.secret;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.InvalidPathException;
import java.nio.file.Path;

/**
 * 비밀값의 위치({@code file:/run/secrets/...})를 읽어 값을 돌려준다. 설정에는 위치만 두고 값은 두지 않는다(ARCH 8장).
 * 지원하는 저장소는 파일로 연결된 비밀(Docker·Kubernetes secret)이다. 예외 메시지에는 설정 이름만 넣는다.
 */
public final class SecretReference {

    private static final String FILE = "file:";
    private static final int MAX_BYTES = 4096;

    private SecretReference() {
    }

    /** @param name 오류 메시지에 쓸 설정 이름 */
    public static String resolve(String name, String reference) {
        if (reference == null || reference.isBlank()) {
            throw new IllegalStateException("SECRET_REF_MISSING: " + name);
        }
        if (!reference.startsWith(FILE)) {
            // 값을 그대로 적은 경우일 수 있으므로 내용은 보여 주지 않는다.
            throw new IllegalStateException("SECRET_REF_UNSUPPORTED: " + name + " must start with file:");
        }
        String value;
        try {
            Path path = Path.of(reference.substring(FILE.length()));
            if (!Files.isRegularFile(path) || Files.size(path) > MAX_BYTES) {
                throw new IllegalStateException("SECRET_NOT_FOUND: " + name);
            }
            value = Files.readString(path).strip();
        } catch (IOException | InvalidPathException e) {
            throw new IllegalStateException("SECRET_NOT_READABLE: " + name);
        }
        if (value.isEmpty()) {
            throw new IllegalStateException("SECRET_EMPTY: " + name);
        }
        return value;
    }
}
