package com.automationcenter.dto.auth;

import com.automationcenter.entity.Role;
import jakarta.validation.constraints.NotNull;

public record RoleRequest(@NotNull Role role) {}
