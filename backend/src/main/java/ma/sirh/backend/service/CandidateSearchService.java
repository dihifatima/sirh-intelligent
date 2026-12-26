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

    public CandidateSearchService(NamedParameterJdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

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
        if (request.requiredSkills() != null) {
            for (String skill : request.requiredSkills()) {
                if (skill == null || skill.isBlank() || skill.length() > 100) {
                    throw new IllegalArgumentException("Compétence obligatoire invalide");
                }
                required.add(skill.trim().toLowerCase(Locale.ROOT));
            }
        }
        if (required.size() > 30) throw new IllegalArgumentException("Trop de compétences obligatoires");

        var params = new MapSqlParameterSource();
        var where = new StringBuilder(" WHERE 1=1");
        if (!city.isEmpty()) {
            where.append(" AND (lower(c.city) = :city OR EXISTS (SELECT 1 FROM cv_residences cr WHERE cr.candidate_id = c.id AND (lower(cr.city_display) = :city OR cr.city_key = :city)))");
            params.addValue("city", city.toLowerCase(Locale.ROOT));
        }
        int index = 0;
        for (String skill : required) {
            String name = "skill" + index++;
            where.append(" AND EXISTS (SELECT 1 FROM cv_skill_facts sf WHERE sf.candidate_id = c.id AND (lower(sf.display_name) = :")
                    .append(name)
                    .append(" OR sf.canonical_key = :")
                    .append(name)
                    .append("))");
            params.addValue(name, skill);
        }
        for (int termIndex = 0; termIndex < terms.size(); termIndex++) {
            String parameter = "term" + termIndex;
            where.append(" AND (EXISTS (SELECT 1 FROM cv_skill_facts qs WHERE qs.candidate_id = c.id AND (lower(qs.display_name) LIKE :")
                    .append(parameter)
                    .append(" ESCAPE '!' OR qs.canonical_key LIKE :")
                    .append(parameter)
                    .append(" ESCAPE '!'))")
                    .append(" OR EXISTS (SELECT 1 FROM cv_activities qa WHERE qa.candidate_id = c.id AND ")
                    .append("(lower(coalesce(qa.position_text, '')) LIKE :")
                    .append(parameter)
                    .append(" ESCAPE '!' OR lower(coalesce(qa.organization_or_project_name, '')) LIKE :")
                    .append(parameter)
                    .append(" ESCAPE '!'))")
                    .append(" OR EXISTS (SELECT 1 FROM cv_roles qr WHERE qr.candidate_id = c.id AND lower(coalesce(qr.normalized_text, '')) LIKE :")
                    .append(parameter)
                    .append(" ESCAPE '!')")
                    .append(" OR EXISTS (SELECT 1 FROM cv_education qe WHERE qe.candidate_id = c.id AND lower(coalesce(qe.qualification_label, '')) LIKE :")
                    .append(parameter)
                    .append(" ESCAPE '!'))");
            params.addValue(
                    parameter,
                    "%" + terms.get(termIndex).replace("!", "!!").replace("%", "!%").replace("_", "!_") + "%");
        }

        String from = " FROM candidates c" + where;
        Long totalObj = jdbc.queryForObject("SELECT count(*)" + from, params, Long.class);
        long total = totalObj == null ? 0L : totalObj;
        params.addValue("limit", size).addValue("offset", (long) page * size);
        var candidates = jdbc.query(
                "SELECT c.id, c.full_name, c.city" + from + " ORDER BY c.id LIMIT :limit OFFSET :offset",
                params,
                (row, number) -> new CandidateRow(row.getLong("id"), row.getString("full_name"), row.getString("city")));
        var results = new ArrayList<CandidateSearchResult>();
        for (CandidateRow candidate : candidates) {
            results.add(explain(candidate, terms, required));
        }
        return new CandidateSearchPage(results, page, size, total, (int) ((total + size - 1) / size));
    }

    private CandidateSearchResult explain(CandidateRow candidate, List<String> terms, LinkedHashSet<String> required) {
        var skills = jdbc.query(
                "SELECT canonical_key, display_name FROM cv_skill_facts WHERE candidate_id = :id ORDER BY canonical_key",
                Map.of("id", candidate.id()),
                (row, number) -> new String[]{row.getString("canonical_key"), row.getString("display_name")});
        var matching = skills.stream()
                .filter(skill -> required.contains(skill[0].toLowerCase(Locale.ROOT))
                        || required.contains(skill[1].toLowerCase(Locale.ROOT))
                        || terms.stream().anyMatch(term -> skill[1].toLowerCase(Locale.ROOT).contains(term)
                                || skill[0].toLowerCase(Locale.ROOT).contains(term)))
                .map(skill -> skill[1])
                .distinct()
                .toList();
        var reasons = new ArrayList<String>();
        if (!required.isEmpty()) {
            var matchedRequired = skills.stream()
                    .filter(skill -> required.contains(skill[0].toLowerCase(Locale.ROOT))
                            || required.contains(skill[1].toLowerCase(Locale.ROOT)))
                    .map(skill -> skill[1])
                    .distinct()
                    .toList();
            reasons.add("Compétences obligatoires présentes : " + String.join(", ", matchedRequired));
        }
        if (!terms.isEmpty()) {
            var activities = jdbc.query(
                    "SELECT position_text, organization_or_project_name FROM cv_activities WHERE candidate_id = :id ORDER BY section_index, activity_id",
                    Map.of("id", candidate.id()),
                    (row, number) -> new String[]{row.getString("position_text"), row.getString("organization_or_project_name")});
            var roles = jdbc.queryForList(
                    "SELECT normalized_text FROM cv_roles WHERE candidate_id = :id AND normalized_text IS NOT NULL ORDER BY id",
                    Map.of("id", candidate.id()),
                    String.class);
            for (String term : terms) {
                if (skills.stream().anyMatch(skill -> skill[1].toLowerCase(Locale.ROOT).contains(term)
                        || skill[0].toLowerCase(Locale.ROOT).contains(term))) {
                    reasons.add("« " + term + " » présent dans les compétences");
                } else if (activities.stream().anyMatch(act -> act[0] != null && act[0].toLowerCase(Locale.ROOT).contains(term))
                        || roles.stream().anyMatch(role -> role.toLowerCase(Locale.ROOT).contains(term))) {
                    reasons.add("« " + term + " » présent dans un titre de parcours");
                } else if (activities.stream().anyMatch(act -> act[1] != null && act[1].toLowerCase(Locale.ROOT).contains(term))) {
                    reasons.add("« " + term + " » présent dans une organisation ou un projet");
                }
            }
        }
        return new CandidateSearchResult(candidate.id(), candidate.name(), candidate.city(), matching, reasons);
    }

    private static List<String> queryTerms(String query) {
        var terms = new LinkedHashSet<String>();
        Matcher matcher = Pattern.compile("\"([^\"]+)\"|(\\S+)").matcher(query);
        while (matcher.find()) {
            terms.add((matcher.group(1) == null ? matcher.group(2) : matcher.group(1)).toLowerCase(Locale.ROOT));
        }
        return List.copyOf(terms);
    }

    private record CandidateRow(Long id, String name, String city) {}
}
