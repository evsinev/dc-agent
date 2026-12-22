package com.payneteasy.dcagent;

import com.google.gson.JsonObject;
import com.payneteasy.dcagent.core.config.migration.CalledTypes;
import com.payneteasy.dcagent.core.config.migration.TypeMigration;
import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.config.validation.CommandConfigValidator;
import com.payneteasy.dcagent.core.config.validation.ConfigCheckMode;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * {@code add-types [--write] [--type <command>=<TYPE>]... [--logs <dir>]}: the missing {@code type} of old
 * configs, by their fields; the calls in the agent's log confirm it or make it a question.
 * Without {@code --write} it only reports. With it, a config that can be of several types is shown
 * without its keys and the type is asked for on stdin; an empty line (or no stdin) skips the config.
 * Each result is checked as the agent would check it, and only one that passes is written.
 */
final class AddTypesCommand {

    static final String NAME = "add-types";

    private final TypeMigration          migration = new TypeMigration();
    private final CommandConfigValidator validator;
    private final BufferedReader         in;
    private final PrintStream            out;

    /** The parsed arguments; {@code null} from {@link #parse} for a wrong usage. */
    record Options(boolean write, Map<String, TaskType> types, Path logs) {

        private static final Path DEFAULT_LOGS = Path.of("/var/log/dc-agent");

        static Options parse(String[] aArgs) {
            boolean               write = false;
            Map<String, TaskType> types = new HashMap<>();
            Path                  logs  = DEFAULT_LOGS;
            for (int i = 1; i < aArgs.length; i++) {
                if ("--write".equals(aArgs[i])) {
                    write = true;
                } else if ("--logs".equals(aArgs[i]) && i + 1 < aArgs.length) {
                    logs = Path.of(aArgs[++i]);
                } else if ("--type".equals(aArgs[i]) && i + 1 < aArgs.length) {
                    String[] pair = aArgs[++i].split("=", 2);
                    TaskType type = pair.length == 2 ? type(pair[1]) : null;
                    if (type == null) {
                        return null;
                    }
                    types.put(pair[0], type);
                } else {
                    return null;
                }
            }
            return new Options(write, types, logs);
        }
    }

    AddTypesCommand(CommandConfigValidator aValidator, BufferedReader aIn, PrintStream aOut) {
        validator = aValidator;
        in        = aIn;
        out       = aOut;
    }

    /** The exit code: 0 when every config has (or, without --write, would get) a type. */
    int run(Path aConfigDir, Options aOptions) throws IOException {
        List<TypeMigration.Untyped> configs = migration.plan(aConfigDir, calledTypes(aOptions.logs()));
        int                         left    = 0;
        if (configs.isEmpty()) {
            out.println("Nothing to do: every config in " + aConfigDir + " has a type");
        }
        for (String name : aOptions.types().keySet()) {
            if (configs.stream().noneMatch(config -> config.name().equals(name))) {
                // a typo: the config meant would get the assumed type, and a type is written only once
                out.println("--type " + name + ": no config without a type has this name; nothing written");
                return 1;
            }
        }
        for (TypeMigration.Untyped config : configs) {
            if (!addType(aConfigDir, config, aOptions)) {
                left++;
            }
        }
        if (!aOptions.write() && !configs.isEmpty()) {
            out.println("Nothing written; run " + NAME + " --write");
        }
        return left == 0 ? 0 : 1;
    }

    private Map<String, Set<TaskType>> calledTypes(Path aLogDir) {
        try {
            return CalledTypes.read(aLogDir);
        } catch (IOException e) {
            out.println("Log " + aLogDir + " not read (" + e.getClass().getSimpleName() + "): the types come from the fields only");
            return Map.of();
        }
    }

    /** Whether the config got (or, without --write, would get) its type. */
    private boolean addType(Path aConfigDir, TypeMigration.Untyped aConfig, Options aOptions) throws IOException {
        if (aConfig.problem() != null) {
            return skip(aConfig, aConfig.problem());
        }
        TaskType type = chooseType(aConfig, aOptions);
        if (type == null) {
            return skip(aConfig, "can be " + aConfig.candidates() + inLog(aConfig) + "; --write asks, or give --type " + aConfig.name() + "=<TYPE>");
        }
        JsonObject   typed    = TypeMigration.withType(aConfig.original(), type);
        // plaintext keys are fine here: the agent hashes them at its first start
        List<String> problems = validator.validate(aConfig.name(), typed, ConfigCheckMode.PRE_MIGRATION);
        if (!problems.isEmpty()) {
            return skip(aConfig, "as " + type + ": " + String.join("; ", problems));
        }
        String refusal = TypeMigration.refusal(aConfigDir, aConfig, typed);
        if (refusal != null) {
            return skip(aConfig, refusal);
        }
        if (aOptions.write()) {
            migration.write(aConfigDir, aConfig, typed);
        }
        String file = fileName(aConfig);
        out.println((aOptions.write() ? "WROTE " : "WOULD WRITE ") + file + ": type " + type
                + (file.endsWith(".yml") ? ", as " + aConfig.name() + ".json (YAML comments are not kept)" : "")
                + assumed(aConfig, type, aOptions));
        return true;
    }

    private TaskType chooseType(TypeMigration.Untyped aConfig, Options aOptions) throws IOException {
        TaskType type = aOptions.types().getOrDefault(aConfig.name(), aConfig.only());
        return type == null && aOptions.write() ? ask(aConfig) : type;
    }

    private boolean skip(TypeMigration.Untyped aConfig, String aReason) {
        out.println("SKIP " + fileName(aConfig) + ": " + aReason);
        return false;
    }

    private static String fileName(TypeMigration.Untyped aConfig) {
        return aConfig.source().getFileName().toString();
    }

    private static String inLog(TypeMigration.Untyped aConfig) {
        return aConfig.called().isEmpty() ? "" : " (in the log: " + aConfig.called() + ")";
    }

    private static String assumed(TypeMigration.Untyped aConfig, TaskType aType, Options aOptions) {
        if (aConfig.called().equals(Set.of(aType))) {
            return " (called so in the log)";
        }
        TaskType lookalike = aConfig.only() == null || aOptions.types().containsKey(aConfig.name()) ? null
                : TypeMigration.lookalike(aConfig.original(), aType);
        return lookalike == null ? "" : " (assumed; if it is called by /" + endpoint(lookalike) + "/, give --type "
                + aConfig.name() + "=" + lookalike + ")";
    }

    private TaskType ask(TypeMigration.Untyped aConfig) throws IOException {
        List<TaskType> candidates = aConfig.candidates();
        out.println();
        out.println("--- " + fileName(aConfig));
        out.print(TypeMigration.describe(aConfig.original()));
        out.println("The type is the URL this command is called by" + inLog(aConfig) + ":");
        for (int i = 0; i < candidates.size(); i++) {
            out.println("  " + (i + 1) + ") " + candidates.get(i) + "  " + url(candidates.get(i), aConfig.name()));
        }
        while (true) {
            out.print("Number, or Enter to skip: ");
            out.flush();
            String line = in.readLine();
            if (line == null || line.isBlank()) {
                out.println();
                return null;
            }
            TaskType answer = answer(line.trim(), candidates);
            if (answer != null) {
                return answer;
            }
        }
    }

    /** The candidate by its number or name; null for anything else. */
    private static TaskType answer(String aLine, List<TaskType> aCandidates) {
        for (int i = 0; i < aCandidates.size(); i++) {
            if (aLine.equals(String.valueOf(i + 1)) || aLine.equalsIgnoreCase(aCandidates.get(i).name())) {
                return aCandidates.get(i);
            }
        }
        return null;
    }

    private static String url(TaskType aType, String aName) {
        return "/dc-agent/" + switch (aType) {
            case DOCKER    -> "docker/push/" + aName;
            case FETCH_URL -> "fetch-url/https://…";
            default        -> endpoint(aType) + "/" + aName;
        };
    }

    private static String endpoint(TaskType aType) {
        return aType.name().toLowerCase(java.util.Locale.ROOT).replace('_', '-');
    }

    private static TaskType type(String aName) {
        try {
            TaskType type = TaskType.valueOf(aName);
            return CommandConfigValidator.isEndpointType(type) ? type : null;
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
