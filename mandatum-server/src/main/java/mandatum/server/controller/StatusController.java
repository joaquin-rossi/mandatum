package mandatum.server.controller;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.TreeMap;
import java.util.stream.Stream;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;

import mandatum.server.Connections;
import mandatum.server.MandatumProperties;
import mandatum.server.OrderLoad;

import lombok.RequiredArgsConstructor;

@RestController
@RequiredArgsConstructor
@Tag(name = "Admin")
public class StatusController {
    public record Day(LocalDate day, long bytes) {}
    public record Status(
        @Schema(description = "In the last 10 seconds")
        double ordersPerSecond,
        int streams,
        int webSockets,
        @Schema(description = "Of the current state, which is apart from the history")
        long stateBytes,
        long freeBytes,
        @Schema(description = "The history, newest first")
        List<Day> days
    ) {}

    private final MandatumProperties properties;
    private final Connections connections;
    private final OrderLoad load;

    @GetMapping("/admin/status")
    @Operation(summary = "How much the server is doing, and what its data takes on disk")
    public Status status() throws IOException {
        var state = properties.database();
        var days = new TreeMap<LocalDate, Long>(Comparator.reverseOrder());
        var history = state.resolveSibling("history");
        // 2026-12-24.db, and beside it 2026-12-24.db-wal while it is written
        if (Files.isDirectory(history)) {
            for (var file : list(history)) {
                var name = file.getFileName().toString();
                if (name.matches("\\d{4}-\\d\\d-\\d\\d\\.db.*")) days.merge(LocalDate.parse(name.substring(0, 10)), size(file), Long::sum);
            }
        }
        long stateBytes = list(state.getParent()).stream().filter(f -> f.getFileName().toString().startsWith(state.getFileName().toString())).mapToLong(StatusController::size).sum();
        return new Status(load.perSecond(), connections.streams(), connections.webSockets(), stateBytes, Files.getFileStore(state).getUsableSpace(),
            days.entrySet().stream().map(d -> new Day(d.getKey(), d.getValue())).toList());
    }

    @GetMapping("/admin/load")
    @Operation(summary = "The orders of the last hour", description = "Every 30 seconds, oldest first, since the server started: how many were sent, and how long they took until they were recorded")
    public List<OrderLoad.Interval> load() {
        return load.lastHour();
    }

    private static List<Path> list(Path dir) throws IOException {
        try (Stream<Path> files = Files.list(dir)) {
            return files.toList();
        }
    }

    private static long size(Path file) {
        try {
            return Files.size(file);
        } catch (NoSuchFileException e) {
            return 0;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
