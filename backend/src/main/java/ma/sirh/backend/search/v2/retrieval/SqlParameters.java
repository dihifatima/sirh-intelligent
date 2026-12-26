package ma.sirh.backend.search.v2.retrieval;

import java.sql.Date;
import java.sql.Types;
import java.util.List;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;

/** Allocates typed, deterministic SQL parameter names. */
final class SqlParameters {
    final MapSqlParameterSource source;
    int counter = 0;

    SqlParameters() {
        this.source = new MapSqlParameterSource();
    }

    SqlParameters(MapSqlParameterSource target) {
        this.source = target;
    }

    String addString(String value) {
        String name = "p" + (counter++);
        source.addValue(name, value, Types.VARCHAR);
        return ":" + name;
    }

    String addInt(int value) {
        String name = "p" + (counter++);
        source.addValue(name, value, Types.INTEGER);
        return ":" + name;
    }

    String addLong(long value) {
        String name = "p" + (counter++);
        source.addValue(name, value, Types.BIGINT);
        return ":" + name;
    }

    String addDate(Date value) {
        String name = "p" + (counter++);
        source.addValue(name, value, Types.DATE);
        return ":" + name;
    }

    String addStringList(List<String> values) {
        String name = "p" + (counter++);
        source.addValue(name, values);
        return ":" + name;
    }

    String addLongList(List<Long> values) {
        String name = "p" + (counter++);
        source.addValue(name, values);
        return ":" + name;
    }
}
