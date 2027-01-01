package dev.schaefer.immich.sidecar.config;

import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Shared secret inventory and redactor used by the sidecar entrypoint and the Aura adapter.
 * Secrets are collected from resolved configuration so error messages redact the values that
 * were actually applied (environment variables are already mapped into {@link SidecarConfig}).
 */
public final class SecretRedactor {

    public static final String REDACTED = "***REDACTED***";

    private final List<String> secrets;

    private SecretRedactor(Collection<String> values) {
        Set<String> unique = new LinkedHashSet<>();
        if (values != null) {
            for (String value : values) {
                if (value != null && !value.isBlank()) {
                    unique.add(value);
                }
            }
        }
        this.secrets = unique.stream()
                .sorted(Comparator.comparingInt(String::length).reversed())
                .toList();
    }

    public static SecretRedactor of(String... values) {
        return new SecretRedactor(values == null ? List.of() : Arrays.asList(values));
    }

    public static SecretRedactor of(Collection<String> values) {
        return new SecretRedactor(values);
    }

    public static SecretRedactor fromConfig(SidecarConfig config) {
        Set<String> values = new LinkedHashSet<>();
        if (config != null) {
            try {
                SidecarConfig.Aura aura = config.aura();
                if (aura != null) {
                    addSecret(values, aura.authToken());
                    addSecret(values, aura.userId());
                    SidecarConfig.Aura.Login login = aura.login();
                    if (login != null) {
                        addSecret(values, login.password());
                        addSecret(values, login.email());
                    }
                }
            } catch (RuntimeException ignored) {
                // Best effort redaction if configuration itself is partially invalid.
            }
        }
        return new SecretRedactor(values);
    }

    public String redact(String text) {
        if (text == null) {
            return null;
        }
        String redacted = text;
        for (String secret : secrets) {
            redacted = redacted.replace(secret, REDACTED);
        }
        return redacted;
    }

    private static void addSecret(Set<String> secrets, Optional<String> value) {
        if (value != null) {
            addSecret(secrets, value.orElse(null));
        }
    }

    private static void addSecret(Set<String> secrets, String value) {
        if (value != null && !value.isBlank()) {
            secrets.add(value);
        }
    }
}
