package mandatum.server.controller;

import java.io.IOException;
import java.io.PrintWriter;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import org.springframework.http.HttpHeaders;

import jakarta.servlet.http.HttpServletResponse;

import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

// A file as the answer to a request
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
class Csv {
    private final PrintWriter out;

    static Csv start(HttpServletResponse response, String file, Object... header) throws IOException {
        response.setContentType("text/csv;charset=UTF-8");
        response.setHeader(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=" + file);
        var csv = new Csv(response.getWriter());
        csv.row(header);
        return csv;
    }

    void row(Object... values) {
        out.print(Stream.of(values).map(Csv::escape).collect(Collectors.joining(",", "", "\n")));
    }

    private static String escape(Object value) {
        var text = value.toString();
        return text.matches("[^,\"\r\n]*") ? text : '"' + text.replace("\"", "\"\"") + '"';
    }
}
