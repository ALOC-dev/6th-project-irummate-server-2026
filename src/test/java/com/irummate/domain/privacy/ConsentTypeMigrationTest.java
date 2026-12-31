package com.irummate.domain.privacy;

import com.irummate.domain.privacy.entity.ConsentType;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ConsentTypeMigrationTest {
    @ParameterizedTest
    @ValueSource(strings = {"migration-consent-type-check.sql", "migration-privacy-consents.sql"})
    void consentTypeCheckAllowsEveryConsentType(String file) throws Exception {
        var sql = Files.readString(Path.of(file));
        var check = sql.substring(sql.lastIndexOf("CHECK (consent_type IN ("));
        var missing = Arrays.stream(ConsentType.values()).map(Enum::name)
                .filter(name -> !check.contains("'" + name + "'")).toList();
        assertEquals(List.of(), missing, file);
    }
}
