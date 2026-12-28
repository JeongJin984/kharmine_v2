package com.kharmine.common.integrations.secret;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SecretReferenceTest {

    @TempDir
    Path dir;

    @Test
    void readsTheFileAndStripsTheNewline() throws IOException {
        Path file = Files.writeString(dir.resolve("key"), "value-1\r\n");
        assertThat(SecretReference.resolve("NAME", "file:" + file)).isEqualTo("value-1");
    }

    @Test
    @DisplayName("AT-59 값을 그대로 적거나 파일이 없으면 거부하고, 메시지에 내용을 넣지 않는다")
    void refusesWithoutLeaking() throws IOException {
        Path empty = Files.writeString(dir.resolve("empty"), "\n");
        assertThatThrownBy(() -> SecretReference.resolve("NAME", "raw-secret-value"))
                .hasMessageContaining("SECRET_REF_UNSUPPORTED: NAME").hasMessageNotContaining("raw-secret-value");
        assertThatThrownBy(() -> SecretReference.resolve("NAME", "")).hasMessageContaining("SECRET_REF_MISSING");
        assertThatThrownBy(() -> SecretReference.resolve("NAME", "file:" + dir.resolve("none")))
                .hasMessageContaining("SECRET_NOT_FOUND");
        assertThatThrownBy(() -> SecretReference.resolve("NAME", "file:" + empty)).hasMessageContaining("SECRET_EMPTY");
    }
}
