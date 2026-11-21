package ma.sirh.backend.service;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import ma.sirh.backend.dto.CandidateSearchPage;
import ma.sirh.backend.dto.CandidateSearchRequest;
import ma.sirh.backend.dto.CandidateSearchResult;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class CandidateSearchService {
    private final NamedParameterJdbcTemplate jdbc;
    public CandidateSearchService(NamedParameterJdbcTemplate jdbc) { this.jdbc = jdbc; }

    @Transactional(readOnly = true)
    public CandidateSearchPage search(CandidateSearchRequest request) {
        int page = request.page() == null ? 0 : request.page();
        int size = request.size() == null ? 20 : request.size();
        if (page < 0 || size < 1 || size > 100) throw new IllegalArgumentException("Pagination invalide");
        String query = request.query() == null ? "" : request.query().trim();
        List<String> terms = queryTerms(query);
        String city = request.city() == null ? "" : request.city().trim();
        if (query.length() > 200 || city.length() > 100) throw new IllegalArgumentException("Critère trop long");
        var required = new LinkedHashSet<String>();
        if (request.requiredSkills() != null) for (String skill : request.requiredSkills()) {
            if (skill == null || skill.isBlank() || skill.length() > 100) throw new IllegalArgumentException("Compétence obligatoire invalide");
            required.add(skill.trim().toLowerCase(Locale.ROOT));
        }
        if (required.size() > 30) throw new IllegalArgumentException("Trop de compétences obligatoires");
        var params = new MapSqlParameterSource();
        var where = new StringBuilder(" WHERE 1=1");
        if (!city.isEmpty()) {
            where.append(" AND lower(c.city) = :city");
            params.addValue("city", city.toLowerCase(Locale.ROOT));
        }
        int index = 0;
        for (String skill : required) {
            String name = "skill" + index++;
            where.append(" AND EXISTS (SELECT 1 FROM candidate_skills rs WHERE rs.candidate_id = c.id AND lower(rs.name) = :").append(name).append(")");
            params.addValue(name, skill);
        }
        for (int termIndex = 0; termIndex < terms.size(); termIndex++) {
            String parameter = "term" + termIndex;
            where.append(" AND (EXISTS (SELECT 1 FROM candidate_skills qs WHERE qs.candidate_id = c.id AND lower(qs.name) LIKE :").append(parameter).append(" ESCAPE '!')")
                .append(" OR EXISTS (SELECT 1 FROM candidate_events qe WHERE qe.candidate_id = c.id AND ")
                .append("(lower(qe.title) LIKE :").append(parameter).append(" ESCAPE '!' OR lower(qe.description) LIKE :")
                .append(parameter).append(" ESCAPE '!')))");
            params.addValue(parameter, "%" + terms.get(termIndex).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }
        String from = " FROM candidates c" + where;
        long total = jdbc.queryForObject("SELECT count(*)" + from, params, Long.class);
        params.addValue("limit", size).addValue("offset", (long) page * size);
        var candidates = jdbc.query("SELECT c.id, c.full_name, c.city" + from + " ORDER BY c.id LIMIT :limit OFFSET :offset", params,
                (row, number) -> new CandidateRow(row.getLong("id"), row.getString("full_name"), row.getString("city")));
        var results = new ArrayList<CandidateSearchResult>();
        for (CandidateRow candidate : candidates) results.add(explain(candidate, terms, required));
        return new CandidateSearchPage(results, page, size, total, (int) ((total + size - 1) / size));
    }

    private CandidateSearchResult explain(CandidateRow candidate, List<String> terms, LinkedHashSet<String> required) {
        var skills = jdbc.queryForList("SELECT name FROM candidate_skills WHERE candidate_id = :id ORDER BY id", Map.of("id", candidate.id()), String.class);
        var matching = skills.stream().filter(skill -> required.contains(skill.toLowerCase(Locale.ROOT))
                || terms.stream().anyMatch(term -> skill.toLowerCase(Locale.ROOT).contains(term))).distinct().toList();
        var reasons = new ArrayList<String>();
        if (!required.isEmpty()) reasons.add("Compétences obligatoires présentes : " + String.join(", ", matching.stream()
                .filter(skill -> required.contains(skill.toLowerCase(Locale.ROOT))).toList()));
        if (!terms.isEmpty()) {
            var events = jdbc.query("SELECT title, description FROM candidate_events WHERE candidate_id = :id ORDER BY id",
                    Map.of("id", candidate.id()), (row, number) -> new String[]{row.getString("title"), row.getString("description")});
            for (String term : terms) {
                if (skills.stream().anyMatch(skill -> skill.toLowerCase(Locale.ROOT).contains(term)))
                    reasons.add("« " + term + " » présent dans les compétences");
                else if (events.stream().anyMatch(event -> event[0] != null && event[0].toLowerCase(Locale.ROOT).contains(term)))
                    reasons.add("« " + term + " » présent dans un titre de parcours");
                else if (events.stream().anyMatch(event -> event[1] != null && event[1].toLowerCase(Locale.ROOT).contains(term)))
                    reasons.add("« " + term + " » présent dans une description de parcours");
            }
        }
        return new CandidateSearchResult(candidate.id(), candidate.name(), candidate.city(), matching, reasons);
    }
    private static List<String> queryTerms(String query) {
        var terms = new LinkedHashSet<String>();
        Matcher matcher = Pattern.compile("\"([^\"]+)\"|(\\S+)").matcher(query);
        while (matcher.find()) terms.add((matcher.group(1) == null ? matcher.group(2) : matcher.group(1)).toLowerCase(Locale.ROOT));
        return List.copyOf(terms);
    }
    private record CandidateRow(Long id, String name, String city) {}
}
