package com.automationcenter.service;

import com.automationcenter.dto.auth.RegisterRequest;
import com.automationcenter.entity.Role;
import com.automationcenter.entity.User;
import com.automationcenter.exception.RegistrationClosedException;
import com.automationcenter.repository.UserRepository;
import com.automationcenter.security.JwtService;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.util.ReflectionTestUtils;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

@ExtendWith(MockitoExtension.class)
class AuthServiceTest {

    @Mock private UserRepository userRepository;
    @Mock private PasswordEncoder passwordEncoder;
    @Mock private JwtService jwtService;
    @Mock private AuthenticationManager authenticationManager;
    @InjectMocks private AuthService service;

    private static RegisterRequest request() {
        var r = new RegisterRequest();
        r.setName("n");
        r.setEmail("n@example.com");
        r.setPassword("secret1");
        return r;
    }

    @Test
    void firstAccountBecomesAdministrator() {
        when(userRepository.existsByEmailNot(anyString())).thenReturn(false);

        assertThat(service.register(request()).getRole()).isEqualTo("ADMIN");
    }

    @Test
    void registrationClosesAfterTheFirstAccount() {
        when(userRepository.existsByEmailNot(anyString())).thenReturn(true);

        assertThat(service.isRegistrationOpen()).isFalse();
        assertThatThrownBy(() -> service.register(request())).isInstanceOf(RegistrationClosedException.class);
        verify(userRepository, never()).save(any(User.class));
    }

    @Test
    void laterAccountsAreNeverAdministrators() {
        ReflectionTestUtils.setField(service, "registrationEnabled", true);
        when(userRepository.existsByEmailNot(anyString())).thenReturn(true);

        assertThat(service.register(request()).getRole()).isEqualTo(Role.USER.name());
    }
}
