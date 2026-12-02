package com.platform.persistence.jpa.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import lombok.AllArgsConstructor;
import lombok.EqualsAndHashCode;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.io.Serializable;
import java.util.UUID;

@Embeddable
@Getter
@Setter
@EqualsAndHashCode
@NoArgsConstructor
@AllArgsConstructor
public class ModelConnectionEnvironmentId implements Serializable {

    @Column(name = "model_connection_id")
    private UUID modelConnectionId;

    @Column(name = "environment_id")
    private UUID environmentId;
}
