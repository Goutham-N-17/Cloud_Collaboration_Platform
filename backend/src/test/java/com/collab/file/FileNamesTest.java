package com.collab.file;

import com.collab.common.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class FileNamesTest {
    @ParameterizedTest
    @ValueSource(strings = {"", "  ", ".", "..", "a/b", "a\\b", "a\nb", "a\u0000", "evil\u202Efdp.exe"})
    void refusesUnsafeNames(String name) {
        assertThatThrownBy(() -> FileNames.clean(name)).isInstanceOf(ApiException.class);
    }

    @Test
    void keepsNormalNames() {
        assertThat(FileNames.clean(" Résumé (final).pdf ")).isEqualTo("Résumé (final).pdf");
    }

    @Test
    void numbersGoBeforeTheExtension() {
        assertThat(FileNames.numbered("report.pdf", 2)).isEqualTo("report (2).pdf");
        assertThat(FileNames.numbered(".env", 1)).isEqualTo(".env (1)");
        assertThat(FileNames.numbered("x".repeat(255), 1)).hasSize(255).endsWith(" (1)");
    }
}
