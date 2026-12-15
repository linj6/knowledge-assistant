package com.lnjecit.knowledge.assistant.memory;

import java.util.List;
import java.util.Set;
import java.util.function.Function;

final class MemoryEvaluationMetrics {
    record Gold(Set<Long> required, Set<Long> optional) {}

    record Counts(int returned, int relevant, int required, int requiredFound) {
        Double precision() {
            return ratio(relevant, returned);
        }

        Double recall() {
            return ratio(requiredFound, required);
        }

        Double f1() {
            Double p = precision();
            Double r = recall();
            if (p == null || r == null) return null;
            return p + r == 0 ? 0 : 2 * p * r / (p + r);
        }
    }

    record Average(Double value, int defined, int undefined) {}

    static Counts counts(List<Long> returned, Gold gold) {
        Set<Long> ids = Set.copyOf(returned);
        if (ids.size() != returned.size()) throw new IllegalArgumentException("Duplicate memory ID");
        int requiredFound = (int) ids.stream().filter(gold.required()::contains).count();
        int optionalFound = (int) ids.stream().filter(gold.optional()::contains).count();
        return new Counts(
                ids.size(), requiredFound + optionalFound, gold.required().size(), requiredFound);
    }

    static Counts micro(List<Counts> rows) {
        return new Counts(
                rows.stream().mapToInt(Counts::returned).sum(),
                rows.stream().mapToInt(Counts::relevant).sum(),
                rows.stream().mapToInt(Counts::required).sum(),
                rows.stream().mapToInt(Counts::requiredFound).sum());
    }

    static Average macro(List<Counts> rows, Function<Counts, Double> metric) {
        List<Double> defined =
                rows.stream().map(metric).filter(value -> value != null).toList();
        return new Average(
                ratio(defined.stream().mapToDouble(Double::doubleValue).sum(), defined.size()),
                defined.size(),
                rows.size() - defined.size());
    }

    static Double ratio(double numerator, int denominator) {
        return denominator == 0 ? null : numerator / denominator;
    }
}
