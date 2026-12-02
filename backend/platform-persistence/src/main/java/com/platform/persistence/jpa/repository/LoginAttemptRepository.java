package com.platform.persistence.jpa.repository;

import com.platform.persistence.jpa.entity.LoginAttemptEntity;
import org.springframework.data.jpa.repository.JpaRepository;

public interface LoginAttemptRepository extends JpaRepository<LoginAttemptEntity, String> {
}
