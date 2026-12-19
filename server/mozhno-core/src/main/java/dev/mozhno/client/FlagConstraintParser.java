package dev.mozhno.client;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import dev.mozhno.Operator;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.io.IOException;

public final class FlagConstraintParser {

    private static final ObjectMapper objectMapper = new ObjectMapper();
    private static final Logger log = LoggerFactory.getLogger(FlagConstraintParser.class);

    private FlagConstraintParser() {}

    public record StrategyConstraint(int cd, String op, String val) {
        public StrategyConstraint {
            op = op != null ? op : Operator.IN.getValue();
            val = val != null ? val : "";
        }
    }

    /**
     * Strictly parses and validates the shape of a strategy constraints JSON array.
     * Throws {@link IllegalArgumentException} when the JSON is malformed or does not
     * match the expected array-of-objects format.
     */
    public static List<StrategyConstraint> parseStrategyConstraintsStrict(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(json);
        } catch (Exception e) {
            throw new IllegalArgumentException("Invalid constraints JSON", e);
        }
        if (root == null || !root.isArray()) {
            throw new IllegalArgumentException("Constraints must be a JSON array");
        }
        List<StrategyConstraint> result = new ArrayList<>(root.size());
        for (JsonNode item : root) {
            if (item == null || !item.isObject()) {
                throw new IllegalArgumentException("Each constraint must be a JSON object");
            }
            JsonNode cdNode = item.get("cd");
            if (cdNode == null || !cdNode.isIntegralNumber() || !cdNode.canConvertToInt() || cdNode.asInt() <= 0) {
                throw new IllegalArgumentException("Each constraint requires a positive integer 'cd'");
            }
            JsonNode opNode = item.get("op");
            if (opNode != null && !opNode.isNull() && !opNode.isTextual()) {
                throw new IllegalArgumentException("Constraint 'op' must be a string");
            }
            String op = item.hasNonNull("op") ? item.get("op").asText() : Operator.IN.getValue();
            JsonNode valNode = item.get("val");
            String val;
            if (valNode == null || valNode.isNull()) {
                val = "";
            } else if (valNode.isTextual() || valNode.isNumber() || valNode.isBoolean()) {
                val = valNode.asText();
            } else {
                throw new IllegalArgumentException("Constraint 'val' must be a scalar value");
            }
            result.add(new StrategyConstraint(cdNode.asInt(), op, val));
        }
        return result;
    }

    public static List<StrategyConstraint> parseStrategyConstraints(String json) {
        if (json == null || json.isBlank()) {
            return Collections.emptyList();
        }
        try {
            List<Map<String, Object>> list = objectMapper.readValue(json,
                    new TypeReference<>() {});
            List<StrategyConstraint> result = new ArrayList<>(list.size());
            for (Map<String, Object> item : list) {
                int cd = toInt(item.get("cd"));
                String op = toString(item.get("op"));
                String val = toString(item.get("val"));
                result.add(new StrategyConstraint(cd, op, val));
            }
            return result;
        } catch (IOException e) {
            log.warn("Failed to parse strategy constraints JSON: {}", json, e);
            return Collections.emptyList();
        } catch (RuntimeException e) {
            log.error("Unexpected error parsing strategy constraints JSON: {}", json, e);
            return Collections.emptyList();
        }
    }

    private static int toInt(Object obj) {
        if (obj instanceof Number n) return n.intValue();
        if (obj instanceof String s) {
            try { return Integer.parseInt(s); } catch (NumberFormatException e) { return 0; }
        }
        return 0;
    }

    private static String toString(Object obj) {
        return obj != null ? obj.toString() : "";
    }
}
