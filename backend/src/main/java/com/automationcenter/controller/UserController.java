package com.automationcenter.controller;

import com.automationcenter.dto.auth.RegisterRequest;
import com.automationcenter.dto.auth.RoleRequest;
import com.automationcenter.dto.auth.UserResponse;
import com.automationcenter.entity.User;
import com.automationcenter.service.UserService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.util.List;

/** Everything except /me is restricted to administrators in SecurityConfig. */
@RestController
@RequestMapping("/api/users")
@RequiredArgsConstructor
public class UserController {

    private final UserService userService;

    @GetMapping("/me")
    public UserResponse me(@AuthenticationPrincipal User user) {
        return UserResponse.from(user);
    }

    @GetMapping
    public List<UserResponse> list() {
        return userService.list();
    }

    @PostMapping
    public UserResponse create(@RequestBody @Valid RegisterRequest request) {
        return userService.create(request);
    }

    @PutMapping("/{id}/role")
    public UserResponse changeRole(@PathVariable Long id, @RequestBody @Valid RoleRequest request) {
        return userService.changeRole(id, request.role());
    }
}
