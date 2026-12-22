package com.payneteasy.dcagent.operator.service.rollout.yaml;

import java.time.Duration;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Durations of a rollout file: {@code 45s}, {@code 2m}, {@code 1m30s}. */
public final class RolloutDurations {

    private static final Pattern PATTERN = Pattern.compile("(?:(\\d{1,4})m)?(?:(\\d{1,5})s)?");

    private RolloutDurations() {
    }

    public static Optional<Duration> parse(String aText) {
        Matcher matcher = PATTERN.matcher(aText);
        if (aText.isEmpty() || !matcher.matches()) {
            return Optional.empty();
        }
        long minutes = matcher.group(1) == null ? 0 : Long.parseLong(matcher.group(1));
        long seconds = matcher.group(2) == null ? 0 : Long.parseLong(matcher.group(2));
        return Optional.of(Duration.ofSeconds(minutes * 60 + seconds));
    }

    public static String format(Duration aDuration) {
        long seconds = aDuration.toSeconds();
        if (seconds < 60) {
            return seconds + "s";
        }
        return seconds % 60 == 0 ? seconds / 60 + "m" : seconds / 60 + "m" + seconds % 60 + "s";
    }
}
