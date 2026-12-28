package dev.supportplatform.gateway;

import java.util.Optional;
import reactor.core.publisher.Flux;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** Turns an answer in pieces into a whole one, and back. */
final class Answers {

    private Answers() {}

    /** Not cut off, and not a wish to use a tool. */
    static boolean isComplete(JsonNode answer) {
        JsonNode choice = answer.path("choices").path(0);
        return choice.path("finish_reason").asString("").equals("stop")
                && !choice.path("message").path("content").asString("").isBlank();
    }

    static Flux<ObjectNode> asPieces(ObjectNode answer) {
        JsonNode choice = answer.path("choices").path(0);
        ObjectNode text = piece(answer);
        ObjectNode part = text.putArray("choices").addObject().put("index", 0);
        part.putObject("delta").put("role", "assistant")
                .put("content", choice.path("message").path("content").asString(""));
        part.putNull("finish_reason");
        ObjectNode end = piece(answer);
        ObjectNode last = end.putArray("choices").addObject().put("index", 0);
        last.putObject("delta");
        last.put("finish_reason", "stop");
        ObjectNode usage = piece(answer);
        usage.putArray("choices");
        usage.set("usage", answer.path("usage"));
        return Flux.just(text, end, usage);
    }

    private static ObjectNode piece(ObjectNode answer) {
        ObjectNode piece = answer.objectNode();
        piece.put("id", answer.path("id").asString(""));
        piece.put("object", "chat.completion.chunk");
        piece.put("created", answer.path("created").asLong(0));
        piece.put("model", answer.path("model").asString(""));
        return piece;
    }

    /** Collects pieces to remember the answer. Used by one stream at a time. */
    static final class Collector {

        private final ObjectNode answer;
        private final StringBuilder text = new StringBuilder();
        private String finish = "";
        private boolean tools;

        Collector(JsonMapper json) {
            answer = json.createObjectNode();
        }

        void add(ObjectNode piece) {
            if (!answer.has("id")) {
                answer.put("id", piece.path("id").asString(""));
                answer.put("object", "chat.completion");
                answer.put("created", piece.path("created").asLong(0));
                answer.put("model", piece.path("model").asString(""));
            }
            JsonNode choice = piece.path("choices").path(0);
            text.append(choice.path("delta").path("content").asString(""));
            tools |= choice.path("delta").has("tool_calls");
            finish = choice.path("finish_reason").asString(finish);
            if (piece.path("usage").isObject()) answer.set("usage", piece.path("usage"));
        }

        Optional<ObjectNode> answer() {
            ObjectNode choice = answer.putArray("choices").addObject().put("index", 0);
            choice.putObject("message").put("role", "assistant").put("content", text.toString());
            choice.put("finish_reason", finish);
            return tools || !isComplete(answer) ? Optional.empty() : Optional.of(answer);
        }
    }
}
