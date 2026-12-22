package com.payneteasy.dcagent.core.config.validation;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.snakeyaml.engine.v2.api.Dump;
import org.snakeyaml.engine.v2.api.DumpSettings;
import org.snakeyaml.engine.v2.api.LoadSettings;
import org.snakeyaml.engine.v2.api.lowlevel.Compose;
import org.snakeyaml.engine.v2.common.FlowStyle;
import org.snakeyaml.engine.v2.nodes.MappingNode;
import org.snakeyaml.engine.v2.nodes.Node;
import org.snakeyaml.engine.v2.nodes.NodeTuple;
import org.snakeyaml.engine.v2.nodes.ScalarNode;
import org.snakeyaml.engine.v2.nodes.SequenceNode;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Edits the top-level fields of a YAML config in its text, so the comments and the layout of the rest
 * stay. It does not have to be right for every YAML: {@link ConfigRewrite} reads the result again.
 */
final class YamlEdit {

    private static final String TYPE = "type";

    /** Replace [start, end) by the text. */
    private record Edit(int start, int end, String text) {
    }

    private final String     source;
    private final JsonObject current;
    private final JsonObject target; // as it will be read: every scalar a string
    private final JsonObject typed;  // as given: a number is written without quotes
    private final List<Edit> edits = new ArrayList<>();

    private YamlEdit(String aSource, JsonObject aCurrent, JsonObject aTarget) {
        source  = aSource;
        current = aCurrent;
        target  = (JsonObject) ConfigRewrite.asYamlReads(aTarget);
        typed   = aTarget;
    }

    /** {@code aSource}, which reads as {@code aCurrent}, changed to read as {@code aTarget}; null when it is no block mapping. */
    static String edit(String aSource, JsonObject aCurrent, JsonObject aTarget) {
        Node root = new Compose(LoadSettings.builder().build()).composeString(aSource).orElse(null);
        if (!(root instanceof MappingNode mapping) || mapping.getFlowStyle() == FlowStyle.FLOW || mapping.getValue().isEmpty()) {
            return null;
        }
        return new YamlEdit(aSource, aCurrent, aTarget).edit(mapping);
    }

    private String edit(MappingNode aRoot) {
        boolean keysReplaced = target.has(CommandKeys.KEYS) && !current.has(CommandKeys.KEYS) && !target.has(CommandKeys.API_KEYS);
        for (NodeTuple field : aRoot.getValue()) {
            String name = ((ScalarNode) field.getKeyNode()).getValue();
            if (keysReplaced && CommandKeys.API_KEYS.equals(name)) {
                replace(field, CommandKeys.KEYS);
            } else if (!target.has(name)) {
                edits.add(new Edit(lineStart(start(field.getKeyNode())), nextLine(end(field)), ""));
            } else if (!target.get(name).equals(current.get(name)) && !renameKeys(name, field)) {
                replace(field, name);
            }
        }
        for (String name : target.keySet()) {
            if (!current.has(name) && !(keysReplaced && CommandKeys.KEYS.equals(name) && current.has(CommandKeys.API_KEYS))) {
                add(name, aRoot);
            }
        }
        return apply();
    }

    private void replace(NodeTuple aField, String aName) {
        edits.add(new Edit(start(aField.getKeyNode()), end(aField), dump(aName).stripTrailing()));
    }

    private void add(String aName, MappingNode aRoot) {
        if (TYPE.equals(aName)) { // on top, but after a "---"
            int at = source.startsWith("---") || source.startsWith("%") ? start(aRoot.getValue().get(0).getKeyNode()) : 0;
            edits.add(new Edit(at, at, dump(aName)));
        } else {
            boolean first = edits.stream().noneMatch(edit -> edit.start() == source.length());
            edits.add(new Edit(source.length(), source.length(), (first && !source.endsWith("\n") ? "\n" : "") + dump(aName)));
        }
    }

    /** Only the keys of apiKeys are hashed: each is replaced in its place, the comments between them stay. */
    private boolean renameKeys(String aName, NodeTuple aField) {
        if (!CommandKeys.API_KEYS.equals(aName) || !(aField.getValueNode() instanceof MappingNode keys)
                || !hashed(current.getAsJsonObject(aName)).equals(target.get(aName))) {
            return false;
        }
        for (NodeTuple entry : keys.getValue()) {
            String key = ((ScalarNode) entry.getKeyNode()).getValue();
            if (ApiKeyHash.isPlaintext(key)) {
                edits.add(new Edit(start(entry.getKeyNode()), offset(entry.getKeyNode().getEndMark().orElseThrow().getIndex()),
                        "\"" + ApiKeyHash.hash(key) + "\""));
            }
        }
        return true;
    }

    private static JsonObject hashed(JsonObject aKeys) {
        JsonObject hashed = new JsonObject();
        for (Map.Entry<String, JsonElement> key : aKeys.entrySet()) {
            hashed.add(ApiKeyHash.isPlaintext(key.getKey()) ? ApiKeyHash.hash(key.getKey()) : key.getKey(), key.getValue());
        }
        return hashed;
    }

    private String apply() {
        StringBuilder text = new StringBuilder(source);
        // from the end, so the offsets before an edit stay; of the additions in one place the last goes first
        List<Edit> ordered = new ArrayList<>(edits);
        java.util.Collections.reverse(ordered);
        ordered.sort(Comparator.comparingInt(Edit::start).reversed());
        for (Edit edit : ordered) {
            text.replace(edit.start(), edit.end(), edit.text());
        }
        return text.toString();
    }

    private String dump(String aName) {
        JsonObject field = new JsonObject();
        field.add(aName, typed.get(aName));
        return dump(field);
    }

    /** The object as block YAML. */
    static String dump(JsonObject aObject) {
        DumpSettings settings = DumpSettings.builder().setDefaultFlowStyle(FlowStyle.BLOCK).setSplitLines(false).build();
        return new Dump(settings).dumpToString(plain(aObject));
    }

    private static Object plain(JsonElement aElement) {
        if (aElement.isJsonObject()) {
            Map<String, Object> map = new LinkedHashMap<>();
            for (Map.Entry<String, JsonElement> field : aElement.getAsJsonObject().entrySet()) {
                if (!field.getValue().isJsonNull()) {
                    map.put(field.getKey(), plain(field.getValue()));
                }
            }
            return map;
        }
        if (aElement.isJsonArray()) {
            List<Object> list = new ArrayList<>();
            aElement.getAsJsonArray().forEach(element -> list.add(plain(element)));
            return list;
        }
        if (aElement.isJsonNull()) {
            return "null";
        }
        JsonPrimitive primitive = aElement.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            return primitive.getAsBoolean();
        }
        return primitive.isNumber() && primitive.getAsString().matches("\\d{1,18}") ? (Object) primitive.getAsLong() : primitive.getAsString();
    }

    private int start(Node aNode) {
        return offset(aNode.getStartMark().orElseThrow().getIndex());
    }

    private int end(NodeTuple aField) {
        return offset(endIndex(aField.getValueNode()));
    }

    /** The end mark of a block collection is where the next field starts, past the comments between them. */
    private static int endIndex(Node aNode) {
        if (aNode instanceof MappingNode mapping && mapping.getFlowStyle() == FlowStyle.BLOCK && !mapping.getValue().isEmpty()) {
            return endIndex(mapping.getValue().get(mapping.getValue().size() - 1).getValueNode());
        }
        if (aNode instanceof SequenceNode sequence && sequence.getFlowStyle() == FlowStyle.BLOCK && !sequence.getValue().isEmpty()) {
            return endIndex(sequence.getValue().get(sequence.getValue().size() - 1));
        }
        return aNode.getEndMark().orElseThrow().getIndex();
    }

    /** A mark counts code points. */
    private int offset(int aIndex) {
        return source.offsetByCodePoints(0, aIndex);
    }

    private int lineStart(int aOffset) {
        return source.lastIndexOf('\n', aOffset - 1) + 1;
    }

    private int nextLine(int aOffset) {
        if (aOffset > 0 && source.charAt(aOffset - 1) == '\n') {
            return aOffset;
        }
        int end = source.indexOf('\n', aOffset);
        return end < 0 ? source.length() : end + 1;
    }
}
