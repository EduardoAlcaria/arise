package com.automationcenter.service;

import com.automationcenter.config.DataSeeder;
import com.automationcenter.dto.auth.AuthResponse;
import com.automationcenter.dto.auth.LoginRequest;
import com.automationcenter.dto.auth.RegisterRequest;
import com.automationcenter.entity.Role;
import com.automationcenter.entity.User;
import com.automationcenter.exception.EmailAlreadyExistsException;
import com.automationcenter.exception.RegistrationClosedException;
import com.automationcenter.repository.UserRepository;
import com.automationcenter.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
@RequiredArgsConstructor
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final JwtService jwtService;
    private final AuthenticationManager authenticationManager;

    @Value("${registration.enabled:false}")
    private boolean registrationEnabled;

    /** The very first account can always be created: it becomes the administrator. */
    public boolean isRegistrationOpen() {
        return registrationEnabled || isFirstAccount();
    }

    private boolean isFirstAccount() {
        return !userRepository.existsByEmailNot(DataSeeder.getDemoEmail());
    }

    // synchronized: two simultaneous first registrations must not both become administrator.
    public synchronized AuthResponse register(RegisterRequest request) {
        boolean firstAccount = isFirstAccount();
        if (!firstAccount && !registrationEnabled) {
            throw new RegistrationClosedException();
        }
        if (userRepository.existsByEmail(request.getEmail())) {
            throw new EmailAlreadyExistsException(request.getEmail());
        }
        User user = User.builder()
                .name(request.getName())
                .email(request.getEmail())
                .password(passwordEncoder.encode(request.getPassword()))
                .role(firstAccount ? Role.ADMIN : Role.USER)
                .build();
        userRepository.save(user);
        return new AuthResponse(jwtService.generateToken(user), user.getEmail(), user.getName(), user.getRole().name());
    }

    public AuthResponse login(LoginRequest request) {
        authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(request.getEmail(), request.getPassword())
        );
        User user = userRepository.findByEmail(request.getEmail())
                .orElseThrow(() -> new RuntimeException("User not found"));
        return new AuthResponse(jwtService.generateToken(user), user.getEmail(), user.getName(), user.getRole().name());
    }
}
