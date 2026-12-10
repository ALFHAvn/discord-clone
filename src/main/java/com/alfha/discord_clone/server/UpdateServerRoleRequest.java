package com.alfha.discord_clone.server;

import jakarta.validation.constraints.NotNull;

public record UpdateServerRoleRequest(@NotNull ServerRole role) {
}
