package com.platform.application.definition;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.application.crypto.AesGcmCipher;
import com.platform.persistence.jpa.entity.EnvironmentVariableEntity;
import com.platform.persistence.jpa.repository.EnvironmentVariableRepository;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedVariableSchema;
import com.platform.sync.definition.DefinitionKinds;
import com.platform.sync.definition.VariableSchemaDefinitionKind;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/**
 * {@code variables.yaml} ⇄ the schema half of {@code environment_variables} (key, type, secret flag,
 * description). Values are never in the file: a newly declared key gets a row without a value
 * ({@code needsValue}); a kept key keeps its value (re-encoded when its secret flag flips); a key the
 * file no longer declares is removed with its value.
 */
@Component
public class VariableSchemaDefinitionType extends SingletonDefinitionType {

    private final EnvironmentVariableRepository variables;
    private final AesGcmCipher cipher;

    public VariableSchemaDefinitionType(EnvironmentVariableRepository variables, AesGcmCipher cipher, ObjectMapper objectMapper) {
        super(DefinitionKinds.VARIABLES, objectMapper);
        this.variables = variables;
        this.cipher = cipher;
    }

    @Override
    public Optional<ParsedEntity> current(UUID environmentId) {
        List<EnvironmentVariableEntity> rows = variables.findByEnvironmentId(environmentId);
        return rows.isEmpty() ? Optional.empty() : Optional.of(toParsed(rows));
    }

    /** The document for a set of variable rows (also used to render a proposed change). */
    public ParsedVariableSchema toParsed(List<EnvironmentVariableEntity> rows) {
        Map<String, ParsedVariableSchema.Declaration> out = new LinkedHashMap<>();
        rows.stream().sorted(Comparator.comparing(EnvironmentVariableEntity::getKey)).forEach(row -> out.put(row.getKey(),
                new ParsedVariableSchema.Declaration(VariableSchemaDefinitionKind.normalizeType(row.getType()), row.isSecret(),
                        row.getDescription())));
        return new ParsedVariableSchema(kind().documentId(), kind().path(), null, out);
    }

    @Override
    public void apply(UUID environmentId, ParsedEntity parsedEntity) {
        ParsedVariableSchema parsed = (ParsedVariableSchema) parsedEntity;
        Instant now = Instant.now();
        Map<String, EnvironmentVariableEntity> existing = new LinkedHashMap<>();
        variables.findByEnvironmentId(environmentId).forEach(row -> existing.put(row.getKey(), row));
        for (Map.Entry<String, ParsedVariableSchema.Declaration> entry : parsed.variables().entrySet()) {
            ParsedVariableSchema.Declaration d = entry.getValue();
            String type = VariableSchemaDefinitionKind.normalizeType(d.type());
            EnvironmentVariableEntity row = existing.remove(entry.getKey());
            if (row == null) {
                variables.save(EnvironmentVariableEntity.builder().environmentId(environmentId).key(entry.getKey())
                        .value(null).secret(d.secret()).type(type).description(d.description())
                        .createdAt(now).updatedAt(now).build());
                continue;
            }
            if (row.isSecret() == d.secret() && Objects.equals(row.getType(), type) && Objects.equals(row.getDescription(), d.description())) {
                continue;
            }
            if (row.isSecret() != d.secret() && row.getValue() != null) {
                // Same storage rule as the variables API: secret values are encrypted at rest.
                String plain = row.isSecret() ? cipher.decryptFromBase64(row.getValue()) : row.getValue();
                row.setValue(d.secret() ? cipher.encryptToBase64(plain) : plain);
            }
            row.setSecret(d.secret());
            row.setType(type);
            row.setDescription(d.description());
            row.setUpdatedAt(now);
            variables.save(row);
        }
        variables.deleteAll(existing.values());
    }
}
