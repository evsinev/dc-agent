package com.payneteasy.dcagent.core.config.migration;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.payneteasy.dcagent.core.config.model.TaskType;
import com.payneteasy.dcagent.core.config.validation.CommandConfigFile;
import com.payneteasy.dcagent.core.util.AtomicFiles;
import com.payneteasy.dcagent.core.util.gson.Gsons;

import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * {@code dc-agent add-types}: configs written before 1.9 have no {@code type}, and the agent refuses
 * them. The type is set only where the name or the fields leave one possibility; otherwise the
 * possible ones are listed for a person to choose from — a wrong type starts, and then answers 401.
 */
public class TypeMigration {

    private static final String TYPE = "type";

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
            // the agent refuses such a pair; a rewritten YAML would replace the JSON
            String problem = files.containsKey(name + ".json") && files.containsKey(name + ".yml")
                    ? name + ".json and " + name + ".yml both exist; keep one" : null;
            Set<TaskType> called = aCalled.getOrDefault(name, Set.of());
            untyped.add(new Untyped(file.getValue(), name, object, withCalls(candidates(name, object), object, called), called, problem));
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

    /** The one type the command was called as, if its fields allow it; any other disagreement is a choice. */
    static List<TaskType> withCalls(List<TaskType> aCandidates, JsonObject aObject, Set<TaskType> aCalled) {
        if (aCalled.size() == 1) {
            TaskType called = aCalled.iterator().next();
            if (aCandidates.contains(called) || aCandidates.size() == 1 && called == lookalike(aObject, aCandidates.get(0))) {
                return List.of(called);
            }
        }
        Set<TaskType> all = new LinkedHashSet<>(aCalled);
        all.addAll(aCandidates);
        return List.copyOf(all);
    }

    private static List<TaskType> byFields(JsonObject aObject) {
        if (aObject.has("versionFile")) {
            return List.of(TaskType.ZIP_ARCHIVE_VERSION);
        }
        if (aObject.has("warFilename")) {
            return List.of(TaskType.WAR);
        }
        if (aObject.has("jarFilename")) {
            return List.of(TaskType.JAR);
        }
        if (aObject.has("extension") || aObject.has("replaceDirChars")) {
            return List.of(TaskType.SAVE_ARTIFACT);
        }
        if (aObject.has("delete")) {
            return List.of(TaskType.ZIP_DIRS);
        }
        if (isOnlyDir(aObject)) {
            return List.of(TaskType.ZIP_ARCHIVE);
        }
        return List.of(TaskType.ZIP_ARCHIVE, TaskType.ZIP_DIRS, TaskType.SAVE_ARTIFACT, TaskType.JAR, TaskType.WAR, TaskType.NODE);
    }

    /**
     * The type that looks the same as the one taken, or null: a NODE config has the fields of a JAR, a
     * ZIP_DIRS without "delete" those of a ZIP_ARCHIVE. The common one is taken, and the command says so.
     */
    public static TaskType lookalike(JsonObject aObject, TaskType aTaken) {
        if (aTaken == TaskType.JAR) {
            return TaskType.NODE;
        }
        return aTaken == TaskType.ZIP_ARCHIVE && isOnlyDir(aObject) ? TaskType.ZIP_DIRS : null;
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
    public static String refusal(Path aConfigDir, Untyped aConfig, JsonObject aTyped) {
        if (toJson(aTyped).length > CommandConfigFile.MAX_BYTES) {
            return "with the type it is larger than " + CommandConfigFile.MAX_BYTES + " bytes";
        }
        // edited by hand while the question was open: the lock does not stop an editor
        JsonObject now;
        try {
            now = CommandConfigFile.read(aConfig.source());
        } catch (RuntimeException e) {
            return e.getMessage();
        }
        Path target = target(aConfigDir, aConfig);
        if (!now.equals(aConfig.original()) || !aConfig.source().equals(target) && Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            return "changed meanwhile; run the command again";
        }
        return null;
    }

    private static byte[] toJson(JsonObject aTyped) {
        return Gsons.PRETTY_GSON.toJson(aTyped).getBytes(UTF_8);
    }

    private static Path target(Path aConfigDir, Untyped aConfig) {
        return aConfigDir.resolve(aConfig.name() + ".json");
    }

    /** Writes one config; a {@code .yml} becomes {@code <name>.json}, as in {@link ApiKeyMigration}. */
    public void write(Path aConfigDir, Untyped aConfig, JsonObject aTyped) throws IOException {
        byte[] json   = toJson(aTyped);
        Path   target = target(aConfigDir, aConfig);
        if (aConfig.source().equals(target)) {
            AtomicFiles.replace(target, json);
        } else {
            AtomicFiles.replace(target, json, aConfig.source());
            Files.delete(aConfig.source());
            AtomicFiles.syncDir(aConfigDir);
        }
    }
}
