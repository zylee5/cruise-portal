package com.cruiseportal.dining;

import com.cruiseportal.dining.DiningSession.Settings;
import com.cruiseportal.dining.DiningSession.View;
import com.cruiseportal.voyage.api.VoyageDirectory.Schedule;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;

@Component
class DiningBatch {
    record Conflict(String mealPeriod, String localStart, String localEnd) {
        static Conflict from(Settings settings) {
            return new Conflict(settings.mealPeriod(), settings.start().toString(), settings.end().toString());
        }
    }

    record Result(int index, String outcome, String reason, Conflict conflict, View session) {
        static Result skipped(int index, String reason) {
            return new Result(index, "SKIPPED", reason, null, null);
        }

        static Result overlap(int index, Settings conflict) {
            return new Result(index, "SKIPPED", "SESSION_OVERLAP", Conflict.from(conflict), null);
        }
    }

    private record Candidate(Settings settings, Instant start, Instant end) {
        boolean overlaps(Candidate other) {
            return start.isBefore(other.end) && other.start.isBefore(end);
        }
    }

    private final DiningStore store;
    private final TransactionTemplate itemTransaction;

    DiningBatch(DiningStore store, PlatformTransactionManager manager) {
        this.store = store;
        this.itemTransaction = new TransactionTemplate(manager);
        this.itemTransaction.setPropagationBehavior(TransactionDefinition.PROPAGATION_NESTED);
    }

    List<Result> evaluate(UUID restaurant, Schedule voyage, DiningRequest request, Instant now, boolean create) {
        var items = parseItems(request, voyage);
        var zone = ZoneId.of(voyage.shipTimezone());
        var results = new ArrayList<Result>(items.size());
        var previewAdds = new ArrayList<Candidate>();
        for (int index = 0; index < items.size(); index++) {
            Settings settings = items.get(index);
            Instant start;
            try {
                start = settings.validate(zone);
            } catch (DiningProblem invalid) {
                String reason = invalid.fieldName().startsWith("booking") ? "INVALID_BOOKING_TIME" : "INVALID_TIME";
                results.add(Result.skipped(index, reason));
                continue;
            }
            if (start.isBefore(now)) {
                results.add(Result.skipped(index, "SESSION_STARTED"));
                continue;
            }
            var candidate = new Candidate(settings, start, settings.date().atTime(settings.end()).atZone(zone).toInstant());
            results.add(create ? create(restaurant, voyage, index, candidate, now)
                    : preview(restaurant, index, candidate, previewAdds));
        }
        return results;
    }

    private static List<Settings> parseItems(DiningRequest request, Schedule voyage) {
        var items = request.body().path("items");
        DiningProblem.require(items.isArray() && items.size() >= 1 && items.size() <= 200, "items");
        var parsed = new ArrayList<Settings>(items.size());
        var unique = new HashSet<Settings>();
        for (int index = 0; index < items.size(); index++) {
            String field = "items[" + index + "]";
            var item = items.get(index);
            DiningProblem.require(item.isObject(), field);
            Settings settings;
            try {
                settings = Settings.from(new DiningRequest(item), voyage);
            } catch (DiningProblem invalid) {
                throw DiningProblem.field(field + "." + invalid.fieldName());
            }
            DiningProblem.require(unique.add(settings), field);
            parsed.add(settings);
        }
        return parsed;
    }

    private Result preview(UUID restaurant, int index, Candidate candidate, List<Candidate> earlierAdds) {
        var conflict = store.overlappingSession(restaurant, candidate.start(), candidate.end());
        if (conflict.isEmpty()) {
            conflict = earlierAdds.stream().filter(candidate::overlaps).findFirst().map(Candidate::settings);
        }
        if (conflict.isPresent()) {
            return Result.overlap(index, conflict.get());
        }
        earlierAdds.add(candidate);
        return new Result(index, "ADD", null, null, null);
    }

    private Result create(UUID restaurant, Schedule voyage, int index, Candidate candidate, Instant now) {
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var saved = itemTransaction.execute(status -> store.createSession(restaurant, voyage.id(),
                        voyage.shipTimezone(), candidate.settings(), 1));
                return new Result(index, "ADDED", null, null, store.view(saved, voyage, now));
            } catch (DiningProblem problem) {
                if (!"SESSION_OVERLAP".equals(problem.code())) {
                    throw problem;
                }
                var conflict = store.overlappingSession(restaurant, candidate.start(), candidate.end());
                if (conflict.isPresent()) {
                    return Result.overlap(index, conflict.get());
                }
                // The conflicting session changed after the insert failed. Check again.
            }
        }
        throw new IllegalStateException("Could not resolve the conflicting dining session.");
    }
}
