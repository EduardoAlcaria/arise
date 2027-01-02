package com.automationcenter.service;

import com.automationcenter.dto.auth.RegisterRequest;
import com.automationcenter.dto.auth.UserResponse;
import com.automationcenter.entity.Role;
import com.automationcenter.entity.User;
import com.automationcenter.exception.EmailAlreadyExistsException;
import com.automationcenter.exception.ResourceNotFoundException;
import com.automationcenter.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Sort;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class UserService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;

    public List<UserResponse> list() {
        return userRepository.findAll(Sort.by("id")).stream().map(UserResponse::from).toList();
    }

    public UserResponse create(RegisterRequest request) {
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new EmailAlreadyExistsException(request.getEmail());
        }
        return UserResponse.from(userRepository.save(User.builder()
                .name(request.getName())
                .email(request.getEmail())
                .password(passwordEncoder.encode(request.getPassword()))
                .role(Role.USER)
                .build()));
    }

    @Transactional
    public UserResponse changeRole(Long id, Role role) {
        User user = userRepository.findById(id)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        if (user.getRole() == Role.ADMIN && role != Role.ADMIN && userRepository.countByRole(Role.ADMIN) <= 1) {
            throw new IllegalArgumentException("The last administrator cannot be demoted");
        }
        user.setRole(role);
        return UserResponse.from(userRepository.save(user));
    }

    @Transactional
    public Map<String, String> getOrCreateWebhookCredentials(Long userId) {
        var user = userRepository.findById(userId)
                .orElseThrow(() -> new ResourceNotFoundException("User not found"));
        boolean changed = false;
        if (user.getWebhookToken() == null) {
            user.setWebhookToken(UUID.randomUUID().toString());
            changed = true;
        }
        if (user.getWebhookSecret() == null) {
            user.setWebhookSecret(UUID.randomUUID().toString());
            changed = true;
        }
        if (changed) userRepository.save(user);
        return Map.of("webhookToken", user.getWebhookToken(), "webhookSecret", user.getWebhookSecret());
    }
}
