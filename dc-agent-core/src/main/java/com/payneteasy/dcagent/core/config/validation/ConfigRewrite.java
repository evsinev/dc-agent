package com.payneteasy.dcagent.core.config.validation;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.payneteasy.dcagent.core.util.AtomicFiles;
import com.payneteasy.dcagent.core.util.gson.Gsons;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Map;

import static java.nio.charset.StandardCharsets.UTF_8;

/**
 * Writes a changed config back to its own file in its own format: a {@code .json} as JSON, a
 * {@code .yml} as the same YAML text with only the changed fields edited ({@link YamlEdit}). The new
 * text is read again and must give the wanted object; when an edit cannot, or when it would leave a
 * plaintext key in a comment, the YAML is written anew, without its comments.
 */
public final class ConfigRewrite {

    private static final Logger LOG = LoggerFactory.getLogger(ConfigRewrite.class);

    private record Text(String text, boolean commentsLost) {
    }

    private ConfigRewrite() {
    }

    /** Replaces {@code aSource}, atomically, with its mode and owner kept. */
    public static void write(Path aSource, JsonObject aTarget) throws IOException {
        Text text = text(aSource, aTarget);
        AtomicFiles.replace(aSource, text.text().getBytes(UTF_8));
        if (text.commentsLost()) {
            LOG.warn("{}: written anew, its comments are not kept", aSource.getFileName());
        }
    }

    /** What {@link #write} would write. */
    public static byte[] contents(Path aSource, JsonObject aTarget) {
        return text(aSource, aTarget).text().getBytes(UTF_8);
    }

    private static Text text(Path aSource, JsonObject aTarget) {
        String fileName = aSource.getFileName().toString();
        if (!fileName.endsWith(".yml")) {
            return new Text(Gsons.PRETTY_GSON.toJson(aTarget), false);
        }
        // one text for the parser with the masked messages and for the edit
        String     source  = CommandConfigFile.readText(aSource, fileName);
        JsonObject current = CommandConfigFile.parseYaml(source);
        String     edited  = YamlEdit.edit(source, current, aTarget);
        if (edited != null && !mayHoldPlaintextKey(source, edited, current, aTarget) && reads(edited, aTarget)) {
            return new Text(edited, false);
        }
        String anew = YamlEdit.dump(aTarget);
        if (!reads(anew, aTarget)) {
            throw new IllegalStateException(fileName + ": cannot be written as YAML");
        }
        return new Text(anew, source.contains("#"));
    }

    private static boolean reads(String aText, JsonObject aTarget) {
        try {
            return CommandConfigFile.parseYaml(aText).equals(asYamlReads(aTarget));
        } catch (ConfigProblemException e) {
            return false;
        }
    }

    /** A key that is hashed (or removed) now, still there in a comment; one written with escapes cannot be looked for. */
    private static boolean mayHoldPlaintextKey(String aSource, String aEdited, JsonObject aCurrent, JsonObject aTarget) {
        JsonElement keys   = aCurrent.get(CommandKeys.API_KEYS);
        JsonElement target = aTarget.get(CommandKeys.API_KEYS);
        return keys != null && keys.isJsonObject() && keys.getAsJsonObject().keySet().stream()
                .filter(key -> ApiKeyHash.isPlaintext(key) && !(target != null && target.isJsonObject() && target.getAsJsonObject().has(key)))
                .anyMatch(key -> !aSource.contains(key) || aEdited.contains(key));
    }

    /** Every scalar of a YAML config is read as a string; a null has no field. */
    static JsonElement asYamlReads(JsonElement aElement) {
        if (aElement.isJsonObject()) {
            JsonObject object = new JsonObject();
            for (Map.Entry<String, JsonElement> field : aElement.getAsJsonObject().entrySet()) {
                if (!field.getValue().isJsonNull()) {
                    object.add(field.getKey(), asYamlReads(field.getValue()));
                }
            }
            return object;
        }
        if (aElement.isJsonArray()) {
            JsonArray array = new JsonArray();
            aElement.getAsJsonArray().forEach(element -> array.add(asYamlReads(element)));
            return array;
        }
        return aElement.isJsonNull() ? aElement : new JsonPrimitive(aElement.getAsString());
    }
}
