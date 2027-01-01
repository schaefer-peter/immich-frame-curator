package dev.schaefer.immich.sidecar.adapters.upload.aura;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

/**
 * Shared defensive JSON access helpers for the unofficial Aura API responses. Never echoes
 * arbitrary response bodies unless they contain a recognized error message, and truncates errors.
 */
public final class AuraJson {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private AuraJson() {
    }

    public static JsonNode findField(JsonNode root, String field) {
        if (root == null || !root.isObject()) {
            return null;
        }
        JsonNode direct = root.get(field);
        if (direct != null) {
            return direct;
        }
        JsonNode result = root.get("result");
        if (result != null && result.isObject()) {
            return result.get(field);
        }
        return null;
    }

    public static String textValue(JsonNode node, String... fields) {
        if (node == null || !node.isObject()) {
            return null;
        }
        for (String field : fields) {
            JsonNode value = node.get(field);
            if (value != null && value.isString() && !value.asString().isBlank()) {
                return value.asString();
            }
        }
        return null;
    }

    public static String errorText(JsonNode error) {
        if (error == null || error.isNull()) {
            return null;
        }
        if (error.isString()) {
            String text = error.asString();
            return text.isBlank() ? null : text;
        }
        if (error.isObject()) {
            String message = textValue(error, "message", "error");
            if (message != null) {
                return message;
            }
        }
        return null;
    }

    public static String responseErrorMessage(String body) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            JsonNode root = OBJECT_MAPPER.readTree(body);
            String error = errorText(findField(root, "error"));
            if (error == null) {
                error = errorText(findField(root, "message"));
            }
            if (error != null) {
                return truncate(error);
            }
        } catch (RuntimeException ignored) {
            // Do not echo arbitrary response bodies in errors.
        }
        return null;
    }

    private static String truncate(String value) {
        String trimmed = value.strip();
        return trimmed.length() <= 200 ? trimmed : trimmed.substring(0, 200) + "...";
    }
}
