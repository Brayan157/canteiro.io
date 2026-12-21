package com.renovar.canteiro.io.identity.api;

import com.renovar.canteiro.io.identity.application.AccessTokenIssuer;
import com.renovar.canteiro.io.identity.application.LoginDevices;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/v1/auth/sessions")
public class LoginDevicesController {
    private final LoginDevices devices;

    @GetMapping
    public List<LoginDevices.Device> list(@AuthenticationPrincipal Jwt jwt) {
        return devices.list(UUID.fromString(jwt.getSubject()), current(jwt));
    }

    @PostMapping("/{id}/revoke")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void revoke(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID id) {
        devices.end(UUID.fromString(jwt.getSubject()), current(jwt), id);
    }

    private UUID current(Jwt jwt) {
        return UUID.fromString(jwt.getClaimAsString(AccessTokenIssuer.SESSION_CLAIM));
    }
}
