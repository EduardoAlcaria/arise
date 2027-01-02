package com.automationcenter.repository;

import com.automationcenter.entity.Role;
import com.automationcenter.entity.User;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    Optional<User> findByEmail(String email);
    boolean existsByEmail(String email);
    boolean existsByEmailNot(String email);
    long countByRole(Role role);
    Optional<User> findByWebhookToken(String webhookToken);
}
