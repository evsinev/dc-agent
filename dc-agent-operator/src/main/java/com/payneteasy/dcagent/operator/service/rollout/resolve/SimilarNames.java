package com.payneteasy.dcagent.operator.service.rollout.resolve;

import java.util.Comparator;
import java.util.List;

/** "Did you mean": names close to a mistyped one. */
final class SimilarNames {

    private static final int MAX_HINTS = 5;

    private SimilarNames() {
    }

    static String hint(String aName, List<String> aNames) {
        int          limit   = Math.max(2, aName.length() / 3);
        List<String> similar = aNames.stream()
                .filter(it -> distance(aName, it) <= limit)
                .sorted(Comparator.comparingInt((String it) -> distance(aName, it)).thenComparing(it -> it))
                .limit(MAX_HINTS)
                .toList();
        return similar.isEmpty() ? "" : "; similar: " + String.join(", ", similar);
    }

    /** Levenshtein distance. */
    static int distance(String aLeft, String aRight) {
        int[] previous = new int[aRight.length() + 1];
        for (int j = 0; j <= aRight.length(); j++) {
            previous[j] = j;
        }
        for (int i = 1; i <= aLeft.length(); i++) {
            int[] current = new int[aRight.length() + 1];
            current[0] = i;
            for (int j = 1; j <= aRight.length(); j++) {
                int replace = previous[j - 1] + (aLeft.charAt(i - 1) == aRight.charAt(j - 1) ? 0 : 1);
                current[j] = Math.min(replace, Math.min(previous[j], current[j - 1]) + 1);
            }
            previous = current;
        }
        return previous[aRight.length()];
    }
}
