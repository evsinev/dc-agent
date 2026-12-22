package com.payneteasy.dcagent;

import com.google.gson.JsonObject;
import com.payneteasy.dcagent.core.config.migration.CalledTypes;
import com.payneteasy.dcagent.core.config.migration.TypeMigration;
import com.payneteasy.dcagent.core.config.model.TaskType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The missing types of old configs the agent adds itself at start ({@link TypeMigration#planStart}).
 * Used by the start and by check-config only: a request never guesses a type.
 */
final class StartTypes {

    private static final Logger LOG = LoggerFactory.getLogger(StartTypes.class);

    private final TypeMigration                  migration = new TypeMigration();
    private final Map<Path, TypeMigration.Typed> types;

    private StartTypes(Map<Path, TypeMigration.Typed> aTypes) {
        types = aTypes;
    }

    /** Nothing is written. A directory that cannot be read gives no types: the check that follows reports it. */
    static StartTypes plan(Path aConfigDir, Path aLogDir) {
        try {
            TypeMigration migration = new TypeMigration();
            return new StartTypes(migration.plan(aConfigDir).isEmpty()
                    ? Map.of() // the usual start: the log is not read
                    : migration.planStart(aConfigDir, calledTypes(aLogDir)));
        } catch (IOException | RuntimeException e) {
            return new StartTypes(Map.of());
        }
    }

    private static Map<String, Set<TaskType>> calledTypes(Path aLogDir) {
        try {
            return CalledTypes.read(aLogDir);
        } catch (IOException | RuntimeException e) {
            LOG.info("Log {} not read ({}): the missing types come from the fields only", aLogDir, e.getClass().getSimpleName());
            return Map.of();
        }
    }

    /** The configs as they will be, by file. */
    Map<Path, JsonObject> configs() {
        Map<Path, JsonObject> configs = new HashMap<>();
        types.forEach((file, type) -> configs.put(file, type.typed()));
        return configs;
    }

    List<String> reports() {
        return types.values().stream().map(TypeMigration.Typed::report).toList();
    }

    /** Why a typed config must not be written, before the first write. */
    List<String> problems() {
        List<String> problems = new ArrayList<>();
        types.forEach((file, type) -> {
            String refusal = TypeMigration.refusal(type.config(), type.typed());
            if (refusal != null) {
                problems.add(file.getFileName() + ": " + refusal);
            }
        });
        return problems;
    }

    /** For check-config, which runs outside the sandbox: the start inside it could not write the types. */
    List<String> sandboxProblems() {
        return types.keySet().stream().map(file -> file.getFileName()
                + ": no \"type\", and the sandboxed agent cannot write it; run " + AddTypesCommand.NAME + " --write").toList();
    }

    /** Writes the types; the problem of the first config that cannot be written, or none. */
    List<String> write() {
        for (TypeMigration.Typed type : types.values()) {
            try {
                migration.write(type.config(), type.typed());
            } catch (IOException e) { // a sandboxed agent: its configs are read-only
                return List.of(type.config().source().getFileName() + ": no \"type\", and the agent cannot write it, run "
                        + AddTypesCommand.NAME + " --write (" + e.getClass().getSimpleName() + ")");
            }
            String report = type.report();
            LOG.warn("Migrated {}", report);
        }
        return List.of();
    }
}
