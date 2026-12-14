package com.kraken.api.mapping;

import com.google.gson.Gson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.Reader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * One client build's offsets, loaded from {@code mappings/<version>.json} (the file the updater writes into this
 * module's resources, {@code api/src/main/resources/mappings}, so it ships on the classpath). The API
 * holds no hard-coded offsets; every struct field, global and container layout comes from here, keyed the same way
 * the updater names them:
 *
 * <pre>{
 *   "version": "241.3",
 *   "sha256": "166231c8…",
 *   "format": 1,
 *   "globals":    { "client": "0xe98c18", … },
 *   "structs":    { "Actor": { "pathX": "0x3f0", … }, … },
 *   "containers": { "hash_map": { "node.value": "0x10", … }, … },
 *   "enums":      { "gameState": { "LOGGED_IN": 30 }, … },
 *   "functions":  { "worldToScreen": "0x21eb80", … },
 *   "events":     { "ON_NPC_LOAD": [ { "fn": "0xc7930", "idArg": 0, "args": 3 } ], … }
 * }</pre>
 *
 * <ul>
 *   <li>{@link #offset(String)}: a struct field, e.g. {@code "Actor.pathX"} → {@code structs.Actor.pathX}
 *   <li>{@link #global(String)}: a global's RVA, e.g. {@code "client"} → {@code globals.client}
 *   <li>{@link #function(String)}: a function's RVA, e.g. {@code "worldToScreen"} → {@code functions.worldToScreen}
 *   <li>{@link #container(String)}: a container layout value, e.g. {@code "hash_map.node.value"}
 *   <li>{@link #eventHooks(String)}: where the client raises a native event, e.g. {@code "ON_NPC_LOAD"}
 * </ul>
 */
public final class Mapping {

    /**
     * The mapping format this API reads, the {@code format} field of every mapping it was made for. The updater writes
     * its own number, {@code MAPPING_FORMAT} in {@code native_updater/emit.py}; keep the two in step. The number goes up
     * whenever a mapping from a newer updater could mislead or break an API that reads the older format: a key renamed
     * or removed, a value whose meaning or unit changes, a key the client or the hook DLL starts to require that older
     * mappings lack, or a new shape for the {@code events} entries. A key nothing requires is no reason to bump it.
     */
    public static final int FORMAT = 1;

    private final JsonObject root;
    private final String version;
    private final String sha256;
    private final int format;

    private Mapping(JsonObject root) {
        if (root == null) {
            throw new MissingMappingException("version (the mapping is empty)");
        }
        this.root = root;
        this.version = string(root, "version");
        this.sha256 = string(root, "sha256");
        JsonElement format = root.get("format");
        this.format = format == null || format.isJsonNull() ? 0 : format.getAsInt();
    }

    /** Classpath folder holding one {@code <version>.json} per supported client version. */
    public static final String RESOURCE_DIR = "mappings/";

    /**
     * Classpath resource naming the versions of the bundled mappings, one per line. The API's build writes it from the
     * files in {@link #RESOURCE_DIR}.
     */
    public static final String VERSIONS_RESOURCE = RESOURCE_DIR + "versions.txt";

    public static Mapping load(Path file) throws IOException {
        try (Reader reader = Files.newBufferedReader(file)) {
            return parse(reader);
        }
    }

    /** The mapping bundled with the API for {@code version} (e.g. {@code "241.3"}), or null if there is none. */
    public static Mapping bundled(String version) throws IOException {
        InputStream in = Mapping.class.getClassLoader().getResourceAsStream(RESOURCE_DIR + version + ".json");
        if (in == null) {
            return null;
        }
        try (Reader reader = new InputStreamReader(in, StandardCharsets.UTF_8)) {
            return parse(reader);
        }
    }

    /**
     * The versions there is a bundled mapping for, from the classpath resource {@link #VERSIONS_RESOURCE} that the
     * API's build writes next to the mappings.
     *
     * @return the versions, e.g. {@code ["243.2"]}, in the order the resource lists them; empty if it isn't on the
     *         classpath
     * @throws IOException if the resource can't be read
     */
    public static List<String> bundledVersions() throws IOException {
        InputStream in = Mapping.class.getClassLoader().getResourceAsStream(VERSIONS_RESOURCE);
        if (in == null) {
            return List.of();
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            return reader.lines().map(String::strip).filter(line -> !line.isEmpty()).toList();
        }
    }

    /**
     * Parses a mapping from the bytes of its file, e.g. one downloaded and checked by the caller.
     *
     * @param json the mapping file's bytes, UTF-8 JSON
     * @return the mapping
     * @throws com.google.gson.JsonParseException if the bytes aren't a JSON object
     * @throws MissingMappingException            if the mapping has no {@code version} or {@code sha256}
     */
    public static Mapping parse(byte[] json) {
        return parse(new InputStreamReader(new ByteArrayInputStream(json), StandardCharsets.UTF_8));
    }

    private static Mapping parse(Reader reader) {
        return new Mapping(new Gson().fromJson(reader, JsonObject.class));
    }

    /** The client version this mapping is for, e.g. {@code "241.3"}. */
    public String version() {
        return version;
    }

    /** SHA-256 of the exact {@code osclient.exe} the mapping was made from. */
    public String sha256() {
        return sha256;
    }

    /**
     * The mapping format the file was written in, which this API reads only when it is {@link #FORMAT}.
     *
     * @return the {@code format} field, or 0 for a mapping written before the field existed
     */
    public int format() {
        return format;
    }

    /** Byte offset of a struct field, e.g. {@code "Actor.pathX"} or {@code "Client.camera.pos"}. */
    public int offset(String key) {
        String[] parts = split(key);
        return (int) parse(obj(obj(root, "structs"), parts[0]), parts[1], key);
    }

    /** Byte offset of a field, or {@code fallback} if the mapping does not define it. */
    public int offsetOr(String key, int fallback) {
        try {
            return offset(key);
        } catch (RuntimeException e) {
            return fallback;
        }
    }

    /** Whether the mapping has a struct field, e.g. {@code "Client.worldFlags"}. Older mappings may lack newer keys. */
    public boolean has(String key) {
        try {
            offset(key);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /** RVA (relative to the module base) of a global, e.g. {@code "client"}. */
    public long global(String key) {
        return parse(obj(root, "globals"), key, key);
    }

    /** Whether the mapping has a global, e.g. {@code "varpCount"}. */
    public boolean hasGlobal(String key) {
        try {
            global(key);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * RVA (relative to the module base) of a mapped function, e.g. {@code "worldToScreen"} or
     * {@code "dispatchEvent"}.
     *
     * @param key the function name under {@code functions}
     * @return the function's RVA
     */
    public long function(String key) {
        return parse(obj(root, "functions"), key, key);
    }

    /**
     * Whether the mapping has a function, e.g. {@code "dispatchEvent"}. Older mappings may lack newer keys.
     *
     * @param key the function name under {@code functions}
     * @return true if the mapping defines it
     */
    public boolean hasFunction(String key) {
        try {
            function(key);
            return true;
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * One value of an enum table, e.g. {@code enumValue("events", "ON_GAME_TICK")} → 44, or {@code fallback} if the
     * mapping doesn't have it.
     */
    public int enumValue(String table, String name, int fallback) {
        Map<String, Integer> values = enumTable(table);
        return values.getOrDefault(name, fallback);
    }

    /** A whole enum table ({@code enums.<table>}) as name → value, or an empty map if the mapping doesn't have it. */
    public Map<String, Integer> enumTable(String table) {
        JsonObject enums = root.getAsJsonObject("enums");
        JsonObject values = enums == null ? null : enums.getAsJsonObject(table);
        if (values == null) {
            return Map.of();
        }
        Map<String, Integer> out = new LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> entry : values.entrySet()) {
            if (entry.getValue().isJsonPrimitive()) {
                out.put(entry.getKey(), entry.getValue().getAsInt());
            }
        }
        return out;
    }

    /**
     * The hook sites of a native event ({@code events.<name>}): the functions the client calls to raise that
     * {@code osrs.Events} id, which an in-process hook detours to be told of the raise. Most events have one site;
     * a few are raised by both a generic and a dedicated wrapper and list both.
     *
     * @param name the event's name in {@code enums.events}, e.g. {@code "ON_NPC_LOAD"}
     * @return the sites, in RVA order; empty if the mapping has none for that event
     */
    public List<EventHook> eventHooks(String name) {
        JsonObject events = root.getAsJsonObject("events");
        JsonElement sites = events == null ? null : events.get(name);
        if (sites == null || !sites.isJsonArray()) {
            return List.of();
        }
        List<EventHook> out = new ArrayList<>();
        for (JsonElement site : sites.getAsJsonArray()) {
            JsonObject o = site.getAsJsonObject();
            out.add(new EventHook(parse(o, "fn", "events." + name + ".fn"),
                    o.has("idArg") ? o.get("idArg").getAsInt() : -1,
                    o.has("id") ? o.get("id").getAsInt() : -1,
                    o.get("args").getAsInt()));
        }
        return List.copyOf(out);
    }

    /**
     * Whether the mapping lists hook sites for a native event. Older mappings have no {@code events} section.
     *
     * @param name the event's name in {@code enums.events}
     * @return true if {@link #eventHooks} would return at least one site
     */
    public boolean hasEventHooks(String name) {
        return !eventHooks(name).isEmpty();
    }

    /**
     * One function the client calls to raise a native event, as the hook DLL needs it: detour {@code fn}, forward
     * {@code args} integer register arguments, and read the event id either from argument {@code idArg} or as the
     * fixed {@code id}.
     *
     * @param fn    the raiser's RVA
     * @param idArg index of the argument register (0 = RCX) carrying the event id, or -1 when the id is fixed
     * @param id    the event id this raiser always fires, or -1 when it comes from {@code idArg}
     * @param args  how many of RCX, RDX, R8, R9 the raiser takes
     */
    public record EventHook(long fn, int idArg, int id, int args) {

        /**
         * Whether the raiser is specific to one event.
         *
         * @return true if {@link #id()} is the event id, false if the id arrives in argument {@link #idArg()}
         */
        public boolean idFixed() {
            return idArg < 0;
        }
    }

    /** A container layout value, e.g. {@code "string.heapFlagByte"} or {@code "hash_map.node.value"}. */
    public int container(String key) {
        String[] parts = split(key);
        return (int) parse(obj(obj(root, "containers"), parts[0]), parts[1], key);
    }

    private static String[] split(String key) {
        int dot = key.indexOf('.');
        if (dot < 0) {
            throw new IllegalArgumentException("Expected a dotted key, got: " + key);
        }
        return new String[]{key.substring(0, dot), key.substring(dot + 1)};
    }

    private static JsonObject obj(JsonObject parent, String name) {
        JsonObject child = parent.getAsJsonObject(name);
        if (child == null) {
            throw new MissingMappingException(name);
        }
        return child;
    }

    private static String string(JsonObject parent, String name) {
        JsonElement value = parent.get(name);
        if (value == null || !value.isJsonPrimitive()) {
            throw new MissingMappingException(name);
        }
        return value.getAsString();
    }

    private static long parse(JsonObject parent, String name, String key) {
        String hexOrDec = string(parent, name);
        try {
            return Long.decode(hexOrDec);
        } catch (NumberFormatException e) {
            throw new MissingMappingException(key + " (unparsable value '" + hexOrDec + "')");
        }
    }

    /** Thrown when a requested key is absent from the mapping. */
    public static final class MissingMappingException extends RuntimeException {
        public MissingMappingException(String key) {
            super("Mapping has no entry for: " + key);
        }
    }
}
