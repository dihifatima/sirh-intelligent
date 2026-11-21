package ma.sirh.backend.service;

import com.fasterxml.jackson.databind.JsonNode;
import java.net.URI;
import java.time.Duration;
import java.time.YearMonth;
import java.time.format.DateTimeParseException;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.text.Normalizer;
import ma.sirh.backend.dto.CandidateMatchPage;
import ma.sirh.backend.dto.CandidateMatchRequest;
import ma.sirh.backend.dto.CandidateMatchResult;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.client.RestClient;

@Service
public class CandidateMatchService {
    private static final Map<String, String> TECHNOLOGIES = Map.ofEntries(
            Map.entry("spring boot", "spring boot"), Map.entry("springboot", "spring boot"),
            Map.entry("react", "react"), Map.entry("reactjs", "react"), Map.entry("react.js", "react"),
            Map.entry("javascript", "javascript"), Map.entry("java script", "javascript"),
            Map.entry("java", "java"), Map.entry("python", "python"), Map.entry("fastapi", "fastapi"),
            Map.entry("fast api", "fastapi"), Map.entry("typescript", "typescript"),
            Map.entry("type script", "typescript"), Map.entry("angular", "angular"),
            Map.entry("sql", "sql"), Map.entry("docker", "docker"), Map.entry("postgresql", "postgresql"));
    private static final Set<String> CONTEXT_STOP_WORDS = Set.of("de", "du", "des", "un", "une", "et", "en", "avec", "pour", "sur", "dans", "le", "la", "les", "je", "cherche", "developpeur", "developpeuse", "profil", "expert", "experte");
    private final NamedParameterJdbcTemplate jdbc;
    private final RestClient ollama;
    private final String model;
    private final Map<String, Double> weights;

    public CandidateMatchService(NamedParameterJdbcTemplate jdbc,
            @Value("${embedding.ollama.url:http://127.0.0.1:11434}") String url,
            @Value("${embedding.model:embeddinggemma:300m-qat-q4_0}") String model,
            @Value("${embedding.timeout-seconds:60}") int timeoutSeconds,
            @Value("${matching.weight.semantic:0.60}") double semanticWeight,
            @Value("${matching.weight.experience:0.20}") double experienceWeight,
            @Value("${matching.weight.city:0.10}") double cityWeight,
            @Value("${matching.weight.preferred-skills:0.10}") double skillsWeight) {
        if (model.isBlank() || timeoutSeconds < 1) throw new IllegalArgumentException("Configuration embeddings invalide");
        this.weights = Map.of("semantic", semanticWeight, "experience", experienceWeight,
                "city", cityWeight, "preferredSkills", skillsWeight);
        if (weights.values().stream().anyMatch(w -> !Double.isFinite(w) || w < 0) || weights.values().stream().mapToDouble(Double::doubleValue).sum() == 0)
            throw new IllegalArgumentException("Poids de matching invalides");
        this.jdbc = jdbc;
        this.model = model;
        var factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(timeoutSeconds));
        this.ollama = RestClient.builder().baseUrl(URI.create(url).toString()).requestFactory(factory).build();
    }

    @Transactional(readOnly = true)
    public CandidateMatchPage match(CandidateMatchRequest request) {
        if (request == null) throw new IllegalArgumentException("Requête requise");
        String query = request.query() == null ? "" : request.query().strip();
        String city = request.preferredCity() == null ? "" : request.preferredCity().strip();
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? 20 : request.size();
        if (query.length() > 200 || city.length() > 100 || page < 0 || size < 1 || size > 100)
            throw new IllegalArgumentException("Critères ou pagination invalides");
        Integer minimum = request.minExperienceMonths();
        if (minimum != null && minimum < 1) throw new IllegalArgumentException("minExperienceMonths doit être positif");
        var required = skills(request.requiredSkills());
        var preferred = skills(request.preferredSkills());
        var technologies = requestedTechnologies(query);
        var active = new LinkedHashMap<String, Double>();
        if (!query.isEmpty()) active.put("semantic", weights.get("semantic"));
        if (minimum != null) active.put("experience", weights.get("experience"));
        if (!city.isEmpty()) active.put("city", weights.get("city"));
        if (!preferred.isEmpty()) active.put("preferredSkills", weights.get("preferredSkills"));
        double totalWeight = active.values().stream().mapToDouble(Double::doubleValue).sum();
        if (totalWeight == 0) throw new IllegalArgumentException("Au moins un critère pondéré est requis");
        active.replaceAll((key, value) -> value / totalWeight);

        var params = new MapSqlParameterSource();
        var from = new StringBuilder(" FROM candidates c");
        if (!query.isEmpty()) {
            from.append(" JOIN candidate_embeddings e ON e.candidate_id = c.id AND e.model_name = :model AND vector_dims(e.embedding) = 768");
            params.addValue("model", model);
        }
        from.append(" WHERE 1=1");
        int index = 0;
        for (String skill : required) {
            String parameter = "skill" + index++;
            from.append(" AND EXISTS (SELECT 1 FROM candidate_skills s WHERE s.candidate_id = c.id AND "
                    + "regexp_replace(lower(btrim(s.name)), '[[:space:]]+', ' ', 'g') = :")
                .append(parameter).append(")");
            params.addValue(parameter, skill);
        }
        long eligibleCount = jdbc.queryForObject("SELECT count(*)" + from, params, Long.class);
        if (eligibleCount == 0) return new CandidateMatchPage(List.of(), page, size, 0, 0);
        String select = query.isEmpty() ? "SELECT c.id, c.full_name, c.city, 0.0 AS cosine" + from
                : "SELECT c.id, c.full_name, c.city, (1 - (e.embedding <=> CAST(:vector AS vector))) AS cosine" + from;
        if (!query.isEmpty()) params.addValue("vector", embed(query));
        var rows = jdbc.query(select + " ORDER BY c.id", params, (row, number) ->
                new CandidateRow(row.getLong("id"), row.getString("full_name"), row.getString("city"), row.getDouble("cosine")));
        var results = new ArrayList<CandidateMatchResult>();
        for (CandidateRow row : rows) {
            if (!city.isEmpty() && !normalizeCity(city).equals(normalizeCity(row.city()))) continue;
            int months = documentedMonths(row.id());
            if (minimum == null || months >= minimum)
                results.add(technologies.isEmpty() ? score(row, query, required, preferred, city, minimum, active, months)
                        : technicalScore(row, query, required, preferred, city, minimum, months, technologies));
        }
        results.sort(Comparator.comparingDouble(CandidateMatchResult::score).reversed().thenComparing(CandidateMatchResult::id));
        long count = results.size();
        long start = (long) page * size;
        int fromIndex = (int) Math.min(start, results.size());
        int toIndex = (int) Math.min(start + size, results.size());
        return new CandidateMatchPage(results.subList(fromIndex, toIndex), page, size, count, (int) ((count + size - 1) / size));
    }

    private CandidateMatchResult score(CandidateRow row, String query, LinkedHashSet<String> required,
            LinkedHashSet<String> preferred, String preferredCity, Integer minimum, Map<String, Double> active, int months) {
        var allSkills = jdbc.queryForList("SELECT name FROM candidate_skills WHERE candidate_id = :id ORDER BY id",
                Map.of("id", row.id()), String.class);
        var matched = allSkills.stream().filter(skill -> required.contains(normalize(skill)) || preferred.contains(normalize(skill))).distinct().toList();
        var missing = preferred.stream().filter(skill -> allSkills.stream().noneMatch(known -> normalize(known).equals(skill))).toList();
        double semantic = query.isEmpty() ? 0 : Math.max(0, Math.min(1, (row.cosine() + 1) / 2));
        double experience = minimum == null ? 0 : Math.min(1, (double) months / minimum);
        double city = preferredCity.isEmpty() ? 0 : normalizeCity(preferredCity).equals(normalizeCity(row.city())) ? 1 : 0;
        double skills = preferred.isEmpty() ? 0 : (double) (preferred.size() - missing.size()) / preferred.size();
        var subScores = Map.of("semantic", semantic, "experience", experience, "city", city, "preferredSkills", skills);
        double global = active.entrySet().stream().mapToDouble(entry -> entry.getValue() * subScores.get(entry.getKey())).sum();
        var explanations = new ArrayList<String>();
        if (!required.isEmpty()) explanations.add("Compétences obligatoires attestées : " + String.join(", ",
                matched.stream().filter(skill -> required.contains(normalize(skill))).toList()));
        if (!query.isEmpty()) explanations.add("Similarité cosinus brute : " + row.cosine()
                + " ; sous-score normalisé pour le calcul. Ce score n'est ni une probabilité ni un niveau de compétence.");
        if (minimum != null) explanations.add("Expérience documentée : " + months + " mois couverts par les événements EXPERIENCE aux bornes connues ; minimum demandé : " + minimum + " mois.");
        if (!preferredCity.isEmpty()) explanations.add("Ville enregistrée : " + row.city() + " ; filtre de localisation : " + preferredCity + ".");
        if (!preferred.isEmpty()) explanations.add("Compétences préférées attestées : " + String.join(", ",
                matched.stream().filter(skill -> preferred.contains(normalize(skill))).toList())
                + (missing.isEmpty() ? "." : " ; manquantes : " + String.join(", ", missing) + "."));
        return new CandidateMatchResult(row.id(), row.name(), row.city(), global, subScores, Map.copyOf(active),
                matched, missing, months, explanations);
    }

    private CandidateMatchResult technicalScore(CandidateRow row, String query, LinkedHashSet<String> required,
            LinkedHashSet<String> preferred, String city, Integer minimum, int months, LinkedHashSet<String> technologies) {
        var skills = jdbc.query("SELECT name, evidence, source_page, source_block FROM candidate_skills WHERE candidate_id = :id",
                Map.of("id", row.id()), (rs, n) -> new Proof(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4)));
        var events = jdbc.query("SELECT type, title, description, evidence, source_page, source_block FROM candidate_events WHERE candidate_id = :id",
                Map.of("id", row.id()), (rs, n) -> new EventProof(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4), rs.getInt(5), rs.getInt(6)));
        double technology = 0, projects = 0, experience = 0, semantic = 0;
        var matched = new ArrayList<String>();
        var explanations = new ArrayList<String>();
        String context = normalizedText(query);
        for (var entry : TECHNOLOGIES.entrySet()) if (technologies.contains(entry.getValue()))
            context = context.replaceAll("(?<![\\p{L}\\p{N}])" + Pattern.quote(entry.getKey()) + "(?![\\p{L}\\p{N}])", " ");
        var contextWords = Pattern.compile("\\s+").splitAsStream(context)
                .filter(word -> word.length() > 2 && !CONTEXT_STOP_WORDS.contains(word)).toList();
        for (String tech : technologies) {
            var skillProofs = skills.stream().filter(proof -> hasProof(proof.evidence(), proof.page()) && containsTechnology(proof.name(), tech)).toList();
            var eventProofs = events.stream().filter(proof -> hasProof(proof.evidence(), proof.page())
                    && (containsTechnology(proof.title(), tech) || containsTechnology(proof.description(), tech))).toList();
            if (skillProofs.isEmpty() && eventProofs.isEmpty()) {
                explanations.add(tech + " : aucune preuve attestée ; 0 point.");
                continue;
            }
            matched.add(tech);
            technology += 1;
            boolean project = eventProofs.stream().anyMatch(proof -> "PROJECT".equals(proof.type()));
            boolean work = eventProofs.stream().anyMatch(proof -> "EXPERIENCE".equals(proof.type()) || "INTERNSHIP".equals(proof.type()));
            if (project) projects += 1;
            if (work) experience += 1;
            var proofs = new ArrayList<String>();
            skillProofs.forEach(proof -> proofs.add(proof.name() + " (page " + proof.page() + ", bloc " + proof.block() + ")"));
            eventProofs.forEach(proof -> proofs.add(proof.title() + " (page " + proof.page() + ", bloc " + proof.block() + ")"));
            double relevance = contextWords.isEmpty() ? 0 : contextWords.stream().filter(word -> proofs.stream().anyMatch(proof -> normalizedText(proof).contains(word))
                    || eventProofs.stream().anyMatch(proof -> normalizedText(proof.description()).contains(word))).count() / (double) contextWords.size();
            double vectorScore = Double.isFinite(row.cosine()) ? Math.max(0, Math.min(1, (row.cosine() + 1) / 2)) : 0;
            semantic += contextWords.isEmpty() ? vectorScore : .5 * vectorScore + .5 * relevance;
            explanations.add(tech + " : " + String.join(" ; ", new LinkedHashSet<>(proofs)) + ".");
        }
        int n = technologies.size();
        var subScores = Map.of("semantic", semantic / n, "experience", experience / n,
                "city", city.isEmpty() ? 0.0 : 1.0, "preferredSkills", preferred.isEmpty() ? 0.0 : 1.0,
                "technologies", technology / n, "projects", projects / n);
        var applied = Map.of("technologies", .50, "projects", .25, "experience", .15, "semantic", .10);
        double total = .50 * technology / n + .25 * projects / n + .15 * experience / n + .10 * semantic / n;
        if (!required.isEmpty()) explanations.add("Compétences obligatoires vérifiées dans la liste des compétences.");
        if (!city.isEmpty()) explanations.add("Ville filtrée : " + row.city() + ".");
        if (minimum != null) explanations.add("Expérience documentée : " + months + " mois ; minimum : " + minimum + ".");
        explanations.add("Score technique normalisé de 0 à 1, non assimilable à une probabilité de recrutement.");
        return new CandidateMatchResult(row.id(), row.name(), row.city(), total, subScores, applied,
                matched, preferred.stream().filter(p -> skills.stream().noneMatch(s -> normalize(s.name()).equals(p))).toList(), months, explanations);
    }

    private static LinkedHashSet<String> requestedTechnologies(String query) {
        String normalized = normalizedText(query);
        var found = new LinkedHashSet<String>();
        TECHNOLOGIES.entrySet().stream().sorted(Comparator.comparingInt((Map.Entry<String, String> entry) -> entry.getKey().length()).reversed())
                .forEach(entry -> { if (containsPhrase(normalized, entry.getKey())) found.add(entry.getValue()); });
        return found;
    }
    private static boolean containsTechnology(String text, String tech) {
        String normalized = normalizedText(text);
        return TECHNOLOGIES.entrySet().stream().anyMatch(entry -> entry.getValue().equals(tech) && containsPhrase(normalized, entry.getKey()));
    }
    private static boolean containsPhrase(String text, String phrase) {
        return Pattern.compile("(?<![\\p{L}\\p{N}])" + Pattern.quote(phrase) + "(?![\\p{L}\\p{N}])").matcher(text).find();
    }
    private static String normalizedText(String text) {
        return Normalizer.normalize(text == null ? "" : text, Normalizer.Form.NFD).replaceAll("\\p{M}+", "")
                .toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").strip();
    }
    private static boolean hasProof(String evidence, int page) { return evidence != null && !evidence.isBlank() && page > 0; }
    private record Proof(String name, String evidence, int page, int block) {}
    private record EventProof(String type, String title, String description, String evidence, int page, int block) {}

    int documentedMonths(long candidateId) {
        var periods = jdbc.query("SELECT start_date, end_date FROM candidate_events WHERE candidate_id = :id AND type = 'EXPERIENCE'",
                Map.of("id", candidateId), (row, number) -> new String[]{row.getString(1), row.getString(2)});
        var intervals = new ArrayList<Period>();
        for (String[] period : periods) {
            YearMonth start = knownMonth(period[0]), end = knownMonth(period[1]);
            if (start != null && end != null && !end.isBefore(start)) intervals.add(new Period(start, end));
        }
        intervals.sort(Comparator.comparing(Period::start));
        if (intervals.isEmpty()) return 0;
        int months = 0;
        YearMonth start = intervals.getFirst().start(), end = intervals.getFirst().end();
        for (int i = 1; i < intervals.size(); i++) {
            Period next = intervals.get(i);
            if (!next.start().isAfter(end.plusMonths(1))) {
                if (next.end().isAfter(end)) end = next.end();
            } else {
                months += (int) ChronoUnit.MONTHS.between(start, end.plusMonths(1));
                start = next.start(); end = next.end();
            }
        }
        return months + (int) ChronoUnit.MONTHS.between(start, end.plusMonths(1));
    }
    private static YearMonth knownMonth(String value) {
        if (value == null || !value.matches("\\d{4}-\\d{2}(?:-\\d{2})?")) return null;
        try { return YearMonth.parse(value.substring(0, 7)); }
        catch (DateTimeParseException error) { return null; }
    }
    private static LinkedHashSet<String> skills(List<String> values) {
        var result = new LinkedHashSet<String>();
        if (values != null) for (String value : values) {
            if (value == null || value.isBlank() || value.length() > 100) throw new IllegalArgumentException("Compétence invalide");
            result.add(normalize(value));
        }
        if (result.size() > 30) throw new IllegalArgumentException("Trop de compétences");
        return result;
    }
    private static String normalize(String value) { return value.strip().replaceAll("\\s+", " ").toLowerCase(Locale.ROOT); }
    private static String normalizeCity(String value) {
        if (value == null) return "";
        return Normalizer.normalize(value.strip(), Normalizer.Form.NFD)
                .replaceAll("\\p{M}+", "").replaceAll("\\s+", " ").toLowerCase(Locale.ROOT);
    }
    private String embed(String query) {
        JsonNode response;
        try { response = ollama.post().uri("/api/embed").body(Map.of("model", model, "input", query)).retrieve().body(JsonNode.class); }
        catch (Exception error) { throw new SemanticSearchException(503, "Service d'embeddings Ollama indisponible"); }
        JsonNode embeddings = response == null ? null : response.path("embeddings");
        if (embeddings == null || !embeddings.isArray() || embeddings.size() != 1 || !embeddings.get(0).isArray() || embeddings.get(0).size() != 768)
            throw new SemanticSearchException(502, "Vecteur Ollama invalide : 768 dimensions attendues");
        var vector = new StringBuilder("[");
        for (int i = 0; i < 768; i++) {
            JsonNode value = embeddings.get(0).get(i);
            if (!value.isNumber() || !Double.isFinite(value.doubleValue())) throw new SemanticSearchException(502, "Vecteur Ollama invalide");
            if (i > 0) vector.append(',');
            vector.append(value.doubleValue());
        }
        return vector.append(']').toString();
    }
    private record CandidateRow(Long id, String name, String city, double cosine) {}
    private record Period(YearMonth start, YearMonth end) {}
}
