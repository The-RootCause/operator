package com.platform.application.definition;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.platform.persistence.jpa.entity.StateVariableDeclarationEntity;
import com.platform.persistence.jpa.repository.StateVariableDeclarationRepository;
import com.platform.sync.ParsedEntity;
import com.platform.sync.ParsedStateVariables;
import com.platform.sync.definition.DefinitionKinds;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** {@code state/variables.yaml} ⇄ {@code state_variable_declarations}. */
@Component
public class StateVariablesDefinitionType extends SingletonDefinitionType {

    private final StateVariableDeclarationRepository declarations;

    public StateVariablesDefinitionType(StateVariableDeclarationRepository declarations, ObjectMapper objectMapper) {
        super(DefinitionKinds.STATE_VARIABLES, objectMapper);
        this.declarations = declarations;
    }

    @Override
    public Optional<ParsedEntity> current(UUID environmentId) {
        List<StateVariableDeclarationEntity> rows = declarations.findByEnvironmentId(environmentId);
        if (rows.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(toParsed(rows));
    }

    /** The document for a set of declaration rows (also used to render a proposed change). */
    public ParsedStateVariables toParsed(List<StateVariableDeclarationEntity> rows) {
        Map<String, ParsedStateVariables.Declaration> out = new LinkedHashMap<>();
        rows.stream().sorted(Comparator.comparing(StateVariableDeclarationEntity::getKey)).forEach(row -> out.put(row.getKey(),
                new ParsedStateVariables.Declaration(row.getType(), row.getDescription(), row.getDefaultValue() != null,
                        row.getDefaultValue() == null ? null : objectMapper.convertValue(row.getDefaultValue(), Object.class))));
        return new ParsedStateVariables(kind().documentId(), kind().path(), null, out);
    }

    @Override
    public void apply(UUID environmentId, ParsedEntity parsedEntity) {
        ParsedStateVariables parsed = (ParsedStateVariables) parsedEntity;
        Instant now = Instant.now();
        Map<String, StateVariableDeclarationEntity> existing = new LinkedHashMap<>();
        declarations.findByEnvironmentId(environmentId).forEach(row -> existing.put(row.getKey(), row));
        for (Map.Entry<String, ParsedStateVariables.Declaration> entry : parsed.variables().entrySet()) {
            ParsedStateVariables.Declaration d = entry.getValue();
            JsonNode defaultValue = d.hasDefault() && d.defaultValue() != null ? objectMapper.valueToTree(d.defaultValue()) : null;
            StateVariableDeclarationEntity row = existing.remove(entry.getKey());
            if (row == null) {
                row = StateVariableDeclarationEntity.builder().environmentId(environmentId).key(entry.getKey()).createdAt(now).build();
            } else if (Objects.equals(row.getType(), d.type()) && Objects.equals(row.getDescription(), d.description())
                    && Objects.equals(row.getDefaultValue(), defaultValue)) {
                continue;
            }
            row.setType(d.type());
            row.setDescription(d.description());
            row.setDefaultValue(defaultValue);
            row.setUpdatedAt(now);
            declarations.save(row);
        }
        declarations.deleteAll(existing.values());
    }
}
