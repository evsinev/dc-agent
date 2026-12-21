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
import java.nio.file.Path;
import java.util.ArrayList;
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

    /** Shown by {@link #describe}; any other field may hold a secret, so only its name is. */
    private static final Set<String> SHOWN = Set.of("dir", "extension", "replaceDirChars", "delete", "versionFile", "versionPattern",
            "jarFilename", "warFilename", "serviceName", "serviceDir", "serviceLogFile", "serviceStopTimeout", "serviceStartTimeout",
            "waitDuration", "waitConnectTimeout", "waitReadTimeout", "waitTimeout", "maxBytes", "maxEntries", "maxUploadBytes");

    /** A config without a type: the types it can be, or why it cannot be read. */
    public record Untyped(Path source, String name, JsonObject original, List<TaskType> candidates, String problem) {

        /** The type, when there is no choice. */
        public TaskType only() {
            return problem == null && candidates.size() == 1 ? candidates.get(0) : null;
        }
    }

    /** The configs without a type; nothing is written. */
    public List<Untyped> plan(Path aConfigDir) throws IOException {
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
                untyped.add(new Untyped(file.getValue(), name, null, List.of(), e.getMessage())); // the reader's messages mask keys
                continue;
            }
            JsonElement type = object.get(TYPE);
            if (type != null && !type.isJsonNull()) {
                continue;
            }
            // the agent refuses such a pair; a rewritten YAML would replace the JSON
            String problem = files.containsKey(name + ".json") && files.containsKey(name + ".yml")
                    ? name + ".json and " + name + ".yml both exist; keep one" : null;
            untyped.add(new Untyped(file.getValue(), name, object, candidates(name, object), problem));
        }
        return untyped;
    }

    /** By the fixed name, then by the fields only one kind of command has. */
    static List<TaskType> candidates(String aName, JsonObject aObject) {
        if ("dc-docker".equals(aName)) {
            return List.of(TaskType.DOCKER);
        }
        if ("fetch-url".equals(aName)) {
            return List.of(TaskType.FETCH_URL);
        }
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
        return aObject.has("dir") && Set.of("dir", TYPE, "apiKeys", "keys").containsAll(aObject.keySet());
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

    /** The config as YAML for a person choosing the type: no key, no owner, no value of an unknown field. */
    public static String describe(JsonObject aObject) {
        StringBuilder yaml = new StringBuilder();
        for (Map.Entry<String, JsonElement> field : aObject.entrySet()) {
            yaml.append(printable(field.getKey())).append(": ");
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

    /** Writes one config; a {@code .yml} becomes {@code <name>.json}, as in {@link ApiKeyMigration}. */
    public void write(Path aConfigDir, Untyped aConfig, JsonObject aTyped) throws IOException {
        byte[] json   = Gsons.PRETTY_GSON.toJson(aTyped).getBytes(UTF_8);
        Path   target = aConfigDir.resolve(aConfig.name() + ".json");
        if (aConfig.source().equals(target)) {
            AtomicFiles.replace(target, json);
        } else {
            AtomicFiles.replace(target, json, aConfig.source());
            Files.delete(aConfig.source());
            AtomicFiles.syncDir(aConfigDir);
        }
    }
}
