package dev.supportplatform.gateway;

import java.util.Set;
import org.springframework.http.HttpStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;

/** Checks a request, and makes sure its cost has an upper limit. */
final class ChatRequest {

    /** Only fields whose cost the gateway can predict. Others could add charges it doesn't know. */
    private static final Set<String> KNOWN = Set.of("model", "messages", "stream", "stream_options",
            "temperature", "top_p", "seed", "stop", "frequency_penalty", "presence_penalty", "max_tokens",
            "max_completion_tokens", "tools", "tool_choice", "parallel_tool_calls", "response_format",
            "reasoning_effort", "n", "user");

    private ChatRequest() {}

    static ObjectNode check(JsonNode body, GatewayProperties properties) {
        if (!(body instanceof ObjectNode request)) throw wrong("The request must be a JSON object.");
        for (String field : request.propertyNames()) {
            if (!KNOWN.contains(field)) throw wrong("This gateway doesn't support the field \"" + field + "\".");
        }
        if (!properties.routes().containsKey(request.path("model").asString(""))) {
            throw new GatewayException(HttpStatus.NOT_FOUND, "model_not_found", "There is no such model.");
        }
        if (request.has("n") && request.path("n").asInt(0) != 1) throw wrong("\"n\" must be 1.");
        JsonNode messages = request.path("messages");
        if (!messages.isArray() || messages.isEmpty()) throw wrong("\"messages\" must not be empty.");
        for (JsonNode message : messages) {
            for (JsonNode part : message.path("content")) {
                if (!part.path("type").asString("").equals("text")) throw wrong("Only text is supported.");
            }
        }
        ObjectNode clean = request.deepCopy();
        int asked = request.path("max_completion_tokens").asInt(
                request.path("max_tokens").asInt(properties.maxOutputTokens()));
        if (asked < 1) throw wrong("\"max_tokens\" must be at least 1.");
        clean.put("max_tokens", Math.min(asked, properties.maxOutputTokens()));
        clean.remove("max_completion_tokens");
        clean.remove("n");
        clean.remove("user");
        return clean;
    }

    private static GatewayException wrong(String message) {
        return new GatewayException(HttpStatus.BAD_REQUEST, "invalid_request_error", message);
    }
}
