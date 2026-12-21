package com.payneteasy.dcagent;

import com.google.gson.JsonObject;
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

/**
 * {@code add-types [--write] [--type <command>=<TYPE>]...}: the missing {@code type} of old configs.
 * Without {@code --write} it only reports. With it, a config that can be of several types is shown
 * without its keys and the type is asked for on stdin; an empty line (or no stdin) skips the config.
 * Each result is checked as the agent would check it, and only one that passes is written.
 */
final class AddTypesCommand {

    static final String NAME = "add-types";

    private final CommandConfigValidator validator;
    private final BufferedReader         in;
    private final PrintStream            out;

    /** The parsed arguments; {@code null} from {@link #parse} for a wrong usage. */
    record Options(boolean write, Map<String, TaskType> types) {

        static Options parse(String[] aArgs) {
            boolean               write = false;
            Map<String, TaskType> types = new HashMap<>();
            for (int i = 1; i < aArgs.length; i++) {
                if ("--write".equals(aArgs[i])) {
                    write = true;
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
            return new Options(write, types);
        }
    }

    AddTypesCommand(CommandConfigValidator aValidator, BufferedReader aIn, PrintStream aOut) {
        validator = aValidator;
        in        = aIn;
        out       = aOut;
    }

    /** The exit code: 0 when every config has (or, without --write, would get) a type. */
    int run(Path aConfigDir, Options aOptions) throws IOException {
        TypeMigration               migration = new TypeMigration();
        List<TypeMigration.Untyped> configs   = migration.plan(aConfigDir);
        int                         left      = 0;
        int                         ready     = 0;
        if (configs.isEmpty()) {
            out.println("Nothing to do: every config in " + aConfigDir + " has a type");
        }
        for (String name : aOptions.types().keySet()) {
            if (configs.stream().noneMatch(config -> config.name().equals(name))) {
                out.println("--type " + name + ": no config without a type has this name");
                left++;
            }
        }
        for (TypeMigration.Untyped config : configs) {
            String file = config.source().getFileName().toString();
            if (config.problem() != null) {
                out.println("SKIP " + file + ": " + config.problem());
                left++;
                continue;
            }
            TaskType type = aOptions.types().getOrDefault(config.name(), config.only());
            if (type == null && aOptions.write()) {
                type = ask(file, config);
            }
            if (type == null) {
                out.println((aOptions.write() ? "SKIP " : "CHOOSE ") + file + ": can be " + config.candidates()
                        + "; --write asks, or give --type " + config.name() + "=<TYPE>");
                left++;
                continue;
            }
            JsonObject   typed    = TypeMigration.withType(config.original(), type);
            // plaintext keys are fine here: the agent hashes them at its first start
            List<String> problems = validator.validate(config.name(), typed, ConfigCheckMode.PRE_MIGRATION);
            if (!problems.isEmpty()) {
                out.println("SKIP " + file + ": as " + type + ": " + String.join("; ", problems));
                left++;
                continue;
            }
            if (aOptions.write()) {
                migration.write(aConfigDir, config, typed);
            }
            ready++;
            TaskType lookalike = config.only() == null || aOptions.types().containsKey(config.name()) ? null
                    : TypeMigration.lookalike(config.original(), type);
            out.println((aOptions.write() ? "WROTE " : "WOULD WRITE ") + file + ": type " + type
                    + (file.endsWith(".yml") ? ", as " + config.name() + ".json (YAML comments are not kept)" : "")
                    + (lookalike != null ? " (assumed; if it is called by /" + endpoint(lookalike) + "/, give --type "
                    + config.name() + "=" + lookalike + ")" : ""));
        }
        if (!aOptions.write() && ready + left > 0) {
            out.println("Nothing written; run " + NAME + " --write");
        }
        return left == 0 ? 0 : 1;
    }

    private TaskType ask(String aFile, TypeMigration.Untyped aConfig) throws IOException {
        List<TaskType> candidates = aConfig.candidates();
        out.println();
        out.println("--- " + aFile);
        out.print(TypeMigration.describe(aConfig.original()));
        out.println("The type is the URL this command is called by:");
        for (int i = 0; i < candidates.size(); i++) {
            out.println("  " + (i + 1) + ") " + candidates.get(i) + "  /dc-agent/" + endpoint(candidates.get(i)) + "/" + aConfig.name());
        }
        while (true) {
            out.print("Number, or Enter to skip: ");
            out.flush();
            String line = in.readLine();
            if (line == null || line.isBlank()) {
                out.println();
                return null;
            }
            for (int i = 0; i < candidates.size(); i++) {
                if (line.trim().equals(String.valueOf(i + 1)) || line.trim().equalsIgnoreCase(candidates.get(i).name())) {
                    return candidates.get(i);
                }
            }
        }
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
