package ma.sirh.backend.ingestion;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.util.Set;

/** Validates fact references, normalized values and date bounds before writing them. */
final class CvFactValidation {
    private static final Set<String> DATE_RANGE_STATUSES = Set.of("bounded", "ongoing", "incomplete", "invalid");
    private static final Set<String> DATE_ENDPOINT_STATES = Set.of("exact", "ongoing", "unknown", "invalid");
    private static final Set<String> DATE_PRECISIONS = Set.of("year", "month", "day");
    private final ObjectMapper canonicalMapper;

    CvFactValidation(ObjectMapper canonicalMapper) {
        this.canonicalMapper = canonicalMapper;
    }

    ParsedRange parseAndValidateDateRange(
            JsonNode dateRange,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (dateRange == null || !dateRange.isObject()) {
            throw new IllegalArgumentException("Plage de dates manquante : " + path);
        }
        String status = requiredEnum(dateRange, "status", DATE_RANGE_STATUSES, path + ".status");
        ParsedEndpoint start = parseEndpoint(dateRange.get("start"), false, "start_ref", refs, draft, validBlockIds, path + ".start");
        ParsedEndpoint end = parseEndpoint(dateRange.get("end"), true, "end_ref", refs, draft, validBlockIds, path + ".end");
        JsonNode issueCodes = requiredArray(dateRange, "issue_codes", path + ".issue_codes");
        for (int i = 0; i < issueCodes.size(); i++) {
            if (!issueCodes.get(i).isTextual()) {
                throw new IllegalArgumentException("Code d'erreur de date invalide : " + path);
            }
        }
        return new ParsedRange(status, start, end, toJson(issueCodes));
    }

    private ParsedEndpoint parseEndpoint(
            JsonNode endpoint,
            boolean isEnd,
            String refKey,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (endpoint == null || !endpoint.isObject()) {
            throw new IllegalArgumentException("Borne de date manquante : " + path);
        }
        String state = requiredEnum(endpoint, "state", DATE_ENDPOINT_STATES, path + ".state");
        if (!isEnd && "ongoing".equals(state)) {
            throw new IllegalArgumentException("Date de début ongoing interdite : " + path);
        }
        String value = optionalText(endpoint, "value");
        String precision = optionalEnum(endpoint, "precision", DATE_PRECISIONS, path + ".precision");
        JsonNode refNode = endpoint.get("evidence_ref");
        if (refNode != null && !refNode.isNull()) {
            Ref ref = validateRef(refNode, draft, validBlockIds, path + ".evidence_ref");
            refs.set(refKey, refNode(ref));
        }

        if ("exact".equals(state)) {
            if (value == null || precision == null) {
                throw new IllegalArgumentException("Date exacte incomplète : " + path);
            }
            LocalDate[] bounds = dayBounds(value, precision, path);
            return new ParsedEndpoint(state, value, precision, bounds[0], bounds[1]);
        }
        if (value != null || precision != null) {
            throw new IllegalArgumentException("Date non-exacte ne doit pas porter value/precision : " + path);
        }
        return new ParsedEndpoint(state, null, null, null, null);
    }

    private static LocalDate[] dayBounds(String value, String precision, String path) {
        try {
            return switch (precision) {
                case "year" -> {
                    if (!value.matches("\\d{4}")) throw new IllegalArgumentException("Format année invalide : " + path);
                    int year = Integer.parseInt(value);
                    yield new LocalDate[]{LocalDate.of(year, 1, 1), LocalDate.of(year, 12, 31)};
                }
                case "month" -> {
                    YearMonth ym = YearMonth.parse(value);
                    yield new LocalDate[]{ym.atDay(1), ym.atEndOfMonth()};
                }
                case "day" -> {
                    LocalDate day = LocalDate.parse(value);
                    yield new LocalDate[]{day, day};
                }
                default -> throw new IllegalArgumentException("Précision de date invalide : " + path);
            };
        } catch (DateTimeParseException | NumberFormatException error) {
            throw new IllegalArgumentException("Date calendaire invalide : " + path);
        }
    }

    String resolveOptionalFactText(
            JsonNode refNode,
            String key,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (refNode == null || refNode.isNull()) {
            return null;
        }
        Ref ref = validateRef(refNode, draft, validBlockIds, path + "." + key);
        refs.set(key, refNode(ref));
        JsonNode target = resolvePointer(draft, ref.pointer(), path + "." + key);
        return optionalText(target, "text");
    }

    void validateRefArray(
            JsonNode arrayNode,
            String key,
            ObjectNode refs,
            JsonNode draft,
            Set<Integer> validBlockIds,
            String path) {
        if (arrayNode == null || arrayNode.isNull()) return;
        if (!arrayNode.isArray()) {
            throw new IllegalArgumentException("Liste de preuves invalide : " + path + "." + key);
        }
        var out = canonicalMapper.createArrayNode();
        for (int i = 0; i < arrayNode.size(); i++) {
            Ref ref = validateRef(arrayNode.get(i), draft, validBlockIds, path + "." + key + "[" + i + "]");
            out.add(refNode(ref));
        }
        refs.set(key, out);
    }

    Ref validateRef(JsonNode node, JsonNode draft, Set<Integer> validBlockIds, String path) {
        if (node == null || !node.isObject()) {
            throw new IllegalArgumentException("Preuve manquante ou invalide : " + path);
        }
        String pointer = requiredText(node, "json_pointer", path + ".json_pointer");
        if (!pointer.startsWith("/")) {
            throw new IllegalArgumentException("Pointeur JSON invalide : " + path);
        }
        JsonNode blockNode = node.get("block_id");
        if (blockNode == null || !blockNode.isInt()) {
            throw new IllegalArgumentException("block_id invalide : " + path);
        }
        int blockId = blockNode.asInt();
        if (blockId < 1 || !validBlockIds.contains(blockId)) {
            throw new IllegalArgumentException("block_id hors analyse : " + path);
        }
        JsonNode resolved = resolvePointer(draft, pointer, path);
        if (!resolved.isObject() || !resolved.path("block_id").isInt() || resolved.path("block_id").asInt() != blockId) {
            throw new IllegalArgumentException("Preuve incohérente avec le draft : " + path);
        }
        return new Ref(pointer, blockId);
    }

    private static JsonNode resolvePointer(JsonNode root, String pointer, String path) {
        JsonNode current = root;
        String[] tokens = pointer.split("/", -1);
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i].replace("~1", "/").replace("~0", "~");
            if (current.isArray()) {
                int idx;
                try {
                    idx = Integer.parseInt(token);
                } catch (NumberFormatException error) {
                    throw new IllegalArgumentException("Index JSON pointer invalide : " + path);
                }
                if (idx < 0 || idx >= current.size()) {
                    throw new IllegalArgumentException("Index JSON pointer hors limites : " + path);
                }
                current = current.get(idx);
            } else if (current.isObject()) {
                if (!current.has(token)) {
                    throw new IllegalArgumentException("Chemin JSON pointer introuvable : " + path);
                }
                current = current.get(token);
            } else {
                throw new IllegalArgumentException("Traversée JSON pointer invalide : " + path);
            }
        }
        return current;
    }

    ObjectNode refNode(Ref ref) {
        ObjectNode node = canonicalMapper.createObjectNode();
        node.put("json_pointer", ref.pointer());
        node.put("block_id", ref.blockId());
        return node;
    }

    String toJson(JsonNode node) {
        try {
            return canonicalMapper.writeValueAsString(node);
        } catch (JsonProcessingException error) {
            throw new IllegalStateException("Sérialisation JSON impossible", error);
        }
    }

    static JsonNode requiredObject(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isObject()) throw new IllegalArgumentException("Objet requis manquant : " + path);
        return value;
    }

    static JsonNode requiredArray(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isArray()) throw new IllegalArgumentException("Liste requise manquante : " + path);
        return value;
    }

    static String requiredText(JsonNode parent, String field, String path) {
        String value = optionalText(parent, field);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Texte requis manquant : " + path);
        return value;
    }

    static String optionalText(JsonNode parent, String field) {
        JsonNode value = parent == null ? null : parent.get(field);
        if (value == null || value.isNull()) return null;
        if (!value.isTextual()) throw new IllegalArgumentException("Type texte attendu : " + field);
        return value.asText();
    }

    static boolean requiredBoolean(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isBoolean()) throw new IllegalArgumentException("Booléen requis : " + path);
        return value.asBoolean();
    }

    static int requiredNonNegativeInt(JsonNode parent, String field, String path) {
        JsonNode value = parent.get(field);
        if (value == null || !value.isInt() || value.asInt() < 0) {
            throw new IllegalArgumentException("Entier >= 0 requis : " + path);
        }
        return value.asInt();
    }

    static String requiredEnum(JsonNode parent, String field, Set<String> allowed, String path) {
        String value = requiredText(parent, field, path);
        if (!allowed.contains(value)) throw new IllegalArgumentException("Valeur non autorisée : " + path);
        return value;
    }

    static String optionalEnum(JsonNode parent, String field, Set<String> allowed, String path) {
        String value = optionalText(parent, field);
        if (value == null) return null;
        if (!allowed.contains(value)) throw new IllegalArgumentException("Valeur non autorisée : " + path);
        return value;
    }

    record Ref(String pointer, int blockId) {}
    record ParsedEndpoint(String state, String value, String precision, LocalDate earliest, LocalDate latest) {}
    record ParsedRange(String status, ParsedEndpoint start, ParsedEndpoint end, String issueCodesJson) {}}
