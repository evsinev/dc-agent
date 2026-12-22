package com.payneteasy.dcagent.core.config.migration;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.config.validation.CommandConfigFile;
import com.payneteasy.dcagent.core.config.validation.ConfigProblemException;
import com.payneteasy.dcagent.core.config.validation.ConfigRewrite;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * {@code dc-agent add-types}: configs written before 1.9 have no {@code type}, and the agent refuses
 * them. The type is set only where the name or the fields leave one possibility; otherwise the
 * possible ones are listed for a person to choose from — a wrong type starts, and then answers 401.
 */
public class TypeMigration {

    private static final String TYPE = "type";

    /** The fields only one type has (jarFilename: NODE too, see {@link #isAssumed}). */
    private static final Map<String, TaskType> FIELD_TYPES = new TreeMap<>(Map.of("versionFile", TaskType.ZIP_ARCHIVE_VERSION,
            "warFilename", TaskType.WAR, "jarFilename", TaskType.JAR, "extension", TaskType.SAVE_ARTIFACT,
            "replaceDirChars", TaskType.SAVE_ARTIFACT, "delete", TaskType.ZIP_DIRS));

    /** What a command of any type has. */
    private static final Set<String> COMMON = Set.of(TYPE, "apiKeys", "keys");

    /** Shown by {@link #describe}; the value of any other field may be a secret. */
    private static final Set<String> SHOWN = Set.of("dir", "extension", "replaceDirChars", "delete", "versionFile", "versionPattern",
            "jarFilename", "warFilename", "serviceName", "serviceDir", "serviceLogFile", "serviceStopTimeout", "serviceStartTimeout",
            "waitDuration", "waitConnectTimeout", "waitReadTimeout", "waitTimeout", "maxBytes", "maxEntries", "maxUploadBytes");

    /** A config without a type: the types it can be (called: what the log says of them), or why it cannot be read. */
    public record Untyped(Path source, String name, JsonObject original, List<TaskType> candidates, Set<TaskType> called, String problem) {

        /** The type, when there is no choice. */
        public TaskType only() {
            return problem == null && candidates.size() == 1 ? candidates.get(0) : null;
        }
    }

    /** A config the agent types itself at start: its fields (and the log) leave one type. */
    public record Typed(Untyped config, TaskType type, JsonObject typed) {

        public String report() {
            String why = "";
            if (config.called().contains(type)) {
                why = " (called so in the log)";
            } else if (isAssumed(config.original(), type)) {
                why = " (assumed from its fields; if it is called by another URL, correct it)";
            }
            return config.source().getFileName() + ": type " + type + " added" + why;
        }
    }

    /** What the agent adds at start, by file; a config that can be of several types is left to a
     * person, and so is one with {@code keys}: they came with 1.12, so it is no config from before 1.9. */
    public Map<Path, Typed> planStart(Path aConfigDir, Map<String, Set<TaskType>> aCalled) throws IOException {
        Map<Path, Typed> typed = new TreeMap<>();
        for (Untyped config : plan(aConfigDir, aCalled)) {
            TaskType type = config.only();
            if (type != null && !config.original().has("keys")) {
                typed.put(config.source(), new Typed(config, type, withType(config.original(), type)));
            }
        }
        return typed;
    }

    public List<Untyped> plan(Path aConfigDir) throws IOException {
        return plan(aConfigDir, Map.of());
    }

    /** The configs without a type; nothing is written. {@code aCalled} — {@link CalledTypes}. */
    public List<Untyped> plan(Path aConfigDir, Map<String, Set<TaskType>> aCalled) throws IOException {
        Map<String, Path> files = new TreeMap<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(aConfigDir)) {
            for (Path entry : stream) {
                String fileName = entry.getFileName().toString();
                if (CommandConfigFile.isConfigFileName(fileName)) {
                    files.put(fileName, entry);
                }
            }
        }
        List<Untyped> untyped = new ArrayList<>();
        for (Map.Entry<String, Path> file : files.entrySet()) {
            String     name = CommandConfigFile.commandName(file.getKey());
            JsonObject object;
            try {
                object = CommandConfigFile.read(file.getValue());
            } catch (RuntimeException e) {
                untyped.add(new Untyped(file.getValue(), name, null, List.of(), Set.of(), e.getMessage())); // the reader's messages mask keys
                continue;
            }
            JsonElement type = object.get(TYPE);
            if (type != null && !type.isJsonNull()) {
                continue;
            }
            // the agent refuses such a pair, with a type or without
            String problem = files.containsKey(name + ".json") && files.containsKey(name + ".yml")
                    ? name + ".json and " + name + ".yml both exist; keep one" : null;
            Set<TaskType> called = aCalled.getOrDefault(name, Set.of());
            untyped.add(new Untyped(file.getValue(), name, object, withCalls(candidates(name, object), called), called, problem));
        }
        return untyped;
    }

    /** By the fixed name, then by the fields only one kind of command has; both when they disagree. */
    static List<TaskType> candidates(String aName, JsonObject aObject) {
        TaskType byName = "dc-docker".equals(aName) ? TaskType.DOCKER : "fetch-url".equals(aName) ? TaskType.FETCH_URL : null;
        if (byName == null) {
            return byFields(aObject);
        }
        List<TaskType> types = new ArrayList<>(List.of(byName));
        if (!COMMON.containsAll(aObject.keySet())) { // these two have no field of their own
            types.addAll(byFields(aObject));
        }
        return types;
    }

    /**
     * The log only confirms what the fields say; if they disagree a person chooses, the called types
     * first. It never decides alone: a log cut off before the "rejected" line shows a call with a
     * wrong key as a good one.
     */
    static List<TaskType> withCalls(List<TaskType> aCandidates, Set<TaskType> aCalled) {
        Set<TaskType> all = new LinkedHashSet<>(aCalled);
        all.addAll(aCandidates);
        return List.copyOf(all);
    }

    private static List<TaskType> byFields(JsonObject aObject) {
        List<TaskType> types = new ArrayList<>();
        FIELD_TYPES.forEach((field, type) -> {
            if (aObject.has(field) && !types.contains(type)) {
                types.add(type);
            }
        });
        if (!types.isEmpty()) {
            return types; // more than one: the fields contradict each other
        }
        if (isOnlyDir(aObject)) {
            return List.of(TaskType.ZIP_ARCHIVE);
        }
        return List.of(TaskType.ZIP_ARCHIVE, TaskType.ZIP_DIRS, TaskType.SAVE_ARTIFACT, TaskType.JAR, TaskType.WAR, TaskType.NODE);
    }

    /**
     * Whether another type has the same fields: a NODE config those of a JAR, a ZIP_DIRS and a
     * SAVE_ARTIFACT can be a "dir" alone, too. The common one is taken, and the command says so.
     */
    public static boolean isAssumed(JsonObject aObject, TaskType aTaken) {
        return aTaken == TaskType.JAR || aTaken == TaskType.ZIP_ARCHIVE && isOnlyDir(aObject);
    }

    private static boolean isOnlyDir(JsonObject aObject) {
        return aObject.has("dir") && aObject.keySet().stream().allMatch(name -> "dir".equals(name) || COMMON.contains(name));
    }

    /** The config with {@code type} as its first field. */
    public static JsonObject withType(JsonObject aObject, TaskType aType) {
        JsonObject typed = new JsonObject();
        typed.addProperty(TYPE, aType.name());
        for (Map.Entry<String, JsonElement> field : aObject.entrySet()) {
            if (!TYPE.equals(field.getKey())) {
                typed.add(field.getKey(), field.getValue().deepCopy());
            }
        }
        return typed;
    }

    /** The config as YAML for a person choosing the type: no key, no owner, nothing of an unknown field. */
    public static String describe(JsonObject aObject) {
        StringBuilder yaml = new StringBuilder();
        for (Map.Entry<String, JsonElement> field : aObject.entrySet()) {
            if (!CommandConfigFile.isKnownField(field.getKey())) {
                yaml.append("# an unknown field, its name not shown").append(System.lineSeparator());
                continue;
            }
            yaml.append(field.getKey()).append(": ");
            JsonElement value = field.getValue();
            if (SHOWN.contains(field.getKey()) && value.isJsonPrimitive()) {
                JsonPrimitive primitive = value.getAsJsonPrimitive();
                yaml.append(primitive.isString() ? "\"" + printable(primitive.getAsString()) + "\"" : primitive.getAsString());
            } else {
                yaml.append("# not shown");
            }
            yaml.append(System.lineSeparator());
        }
        return yaml.toString();
    }

    private static String printable(String aText) {
        return aText.replaceAll("\\p{Cntrl}", "?");
    }

    /** Why the typed config must not be written over the source, or null. */
    public static String refusal(Untyped aConfig, JsonObject aTyped) {
        // edited by hand while the question was open: the lock does not stop an editor
        try {
            if (!CommandConfigFile.read(aConfig.source()).equals(aConfig.original())) {
                return "changed meanwhile; run the command again";
            }
            return ConfigRewrite.contents(aConfig.source(), aTyped).length > CommandConfigFile.MAX_BYTES
                    ? "with the type it is larger than " + CommandConfigFile.MAX_BYTES + " bytes" : null;
        } catch (ConfigProblemException e) {
            return e.getMessage();
        }
    }

    /** Writes one config, in its own format. */
    public void write(Untyped aConfig, JsonObject aTyped) throws IOException {
        ConfigRewrite.write(aConfig.source(), aTyped);
    }
}
