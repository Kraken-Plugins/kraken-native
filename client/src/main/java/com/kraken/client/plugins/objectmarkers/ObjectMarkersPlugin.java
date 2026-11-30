package com.kraken.client.plugins.objectmarkers;

import com.google.inject.Inject;
import com.google.inject.Provides;
import com.kraken.api.Client;
import com.kraken.api.GameState;
import com.kraken.api.definition.ObjectComposition;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawFont;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.eventbus.Subscribe;
import com.kraken.api.events.ClientTick;
import com.kraken.api.events.DecorativeObjectDespawned;
import com.kraken.api.events.DecorativeObjectSpawned;
import com.kraken.api.events.GameObjectDespawned;
import com.kraken.api.events.GameObjectSpawned;
import com.kraken.api.events.GameStateChanged;
import com.kraken.api.events.GroundObjectDespawned;
import com.kraken.api.events.GroundObjectSpawned;
import com.kraken.api.events.WallObjectDespawned;
import com.kraken.api.events.WallObjectSpawned;
import com.kraken.api.highlight.HighlightCategory;
import com.kraken.api.highlight.HighlightChannel;
import com.kraken.api.highlight.HighlightConfig;
import com.kraken.api.highlight.HighlightTarget;
import com.kraken.api.scene.GameObject;
import com.kraken.api.scene.Scene;
import com.kraken.api.scene.TileObject;
import com.kraken.api.scene.WorldView;
import com.kraken.client.callback.ClientThread;
import com.kraken.client.events.ConfigChanged;
import com.kraken.client.plugins.Plugin;
import com.kraken.client.plugins.PluginDescriptor;
import com.kraken.client.plugins.config.ConfigManager;
import com.kraken.client.ui.overlay.WorldLayer;
import com.kraken.client.ui.overlay.WorldOverlays;
import lombok.Getter;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * The scene example plugin: marks the objects whose names or ids are listed in its settings. Kraken has no right-click
 * menus, so the settings choose the objects instead. The outlines are the game's own highlights, on an object
 * {@link HighlightChannel} the plugin holds while it runs; the names go to a {@link WorldLayer} every client tick. Its
 * state and threading:
 *
 * <ul>
 *   <li>objects are learnt from the spawn events, which also fire for every object of a newly loaded scene, and
 *       forgotten on their despawn events or when the scene starts {@code LOADING};
 *   <li>{@link #marked} is a plain set, because the events and the {@link ClientThread} tasks all run on the client
 *       thread; {@code startUp}, {@code shutDown} and {@code onConfigChanged} run on the EDT and hand their changes
 *       to the client thread.
 * </ul>
 *
 * <p>Started mid-session, it reads the scene once with {@link Scene#getTileObjects()}, since the spawn events only
 * replay the scene when the API attaches or the scene loads. One handler taking {@code TileObjectSpawned} could replace
 * the four spawn handlers; they're spelt out here.
 */
@PluginDescriptor(
        name = "Object Markers",
        description = "Outlines objects whose names or ids you list",
        tags = {"object", "marker", "highlight", "overlay", "example"},
        enabledByDefault = false
)
public class ObjectMarkersPlugin extends Plugin {

    private static final int LOCAL_HALF_TILE = 64;

    @Inject
    private Client client;

    @Inject
    private ObjectMarkersConfig config;

    @Inject
    private WorldOverlays worldOverlays;

    @Inject
    private ClientThread clientThread;

    /**
     * The objects being marked. Client thread only.
     */
    @Getter
    private final Set<TileObject> marked = new HashSet<>();

    /**
     * Whether each object id seen so far is listed, so a scene load decodes each definition once. Client thread only.
     */
    private final Map<Integer, Boolean> listed = new HashMap<>();

    /**
     * Each marked object id's name, for the names drawn on them. Client thread only.
     */
    private final Map<Integer, String> names = new HashMap<>();

    private volatile Targets targets = Targets.NONE;

    /**
     * The game's highlight channel the outlines are drawn on, held from {@code startUp} to {@code shutDown}.
     */
    private volatile HighlightChannel channel;

    /**
     * The names drawn on the scene, held from {@code startUp} to {@code shutDown}.
     */
    private volatile WorldLayer worldLayer;

    @Provides
    ObjectMarkersConfig provideConfig(ConfigManager configManager) {
        return configManager.getConfig(ObjectMarkersConfig.class);
    }

    @Override
    protected void startUp() {
        targets = Targets.parse(config.objects());
        HighlightChannel taken = client.getHighlights().channel(HighlightCategory.LOC);
        taken.configure(style());
        channel = taken;
        worldLayer = worldOverlays.createLayer();
        clientThread.invoke(this::rebuild);
    }

    @Override
    protected void shutDown() {
        WorldLayer layer = worldLayer;
        worldLayer = null;
        if (layer != null) {
            layer.close();
        }
        HighlightChannel held = channel;
        channel = null;
        if (held != null) {
            held.release();
        }
        clientThread.invoke(() -> {
            marked.clear();
            listed.clear();
        });
    }

    @Subscribe
    public void onClientTick(ClientTick event) {
        WorldLayer layer = worldLayer;
        if (layer == null) {
            return;
        }
        WorldView view = client.getTopLevelWorldView();
        if (view == null || marked.isEmpty() || !config.showNames()) {
            layer.clear();
            return;
        }
        int plane = view.getPlane();
        Color colour = new Color(config.colour().getRGB() | 0xff000000, true);
        DrawFont font = layer.font();
        List<DrawItem> items = new ArrayList<>();
        for (TileObject object : marked) {
            String name = object.getPlane() == plane ? nameOf(object) : "";
            if (!name.isEmpty()) {
                items.add(DrawItem.Text.label(centre(object), name, font, colour));
            }
        }
        layer.set(items);
    }

    /**
     * Where a marked object's name goes: the centre of the tiles it covers.
     *
     * @param object the object
     * @return the anchor
     */
    static Anchor centre(TileObject object) {
        int sizeX = 1;
        int sizeY = 1;
        if (object instanceof GameObject game) {
            sizeX = Math.max(1, Math.min(game.sizeX(), DrawItem.TileArea.MAX_SIZE));
            sizeY = Math.max(1, Math.min(game.sizeY(), DrawItem.TileArea.MAX_SIZE));
        }
        WorldPoint southWest = object.getTile().getWorldLocation();
        return Anchor.tile(southWest).offset((sizeX - 1) * LOCAL_HALF_TILE, (sizeY - 1) * LOCAL_HALF_TILE);
    }

    @Subscribe
    public void onGameObjectSpawned(GameObjectSpawned event) {
        consider(event.getGameObject());
    }

    @Subscribe
    public void onGameObjectDespawned(GameObjectDespawned event) {
        forget(event.getGameObject());
    }

    @Subscribe
    public void onWallObjectSpawned(WallObjectSpawned event) {
        consider(event.getWallObject());
    }

    @Subscribe
    public void onWallObjectDespawned(WallObjectDespawned event) {
        forget(event.getWallObject());
    }

    @Subscribe
    public void onDecorativeObjectSpawned(DecorativeObjectSpawned event) {
        consider(event.getDecorativeObject());
    }

    @Subscribe
    public void onDecorativeObjectDespawned(DecorativeObjectDespawned event) {
        forget(event.getDecorativeObject());
    }

    @Subscribe
    public void onGroundObjectSpawned(GroundObjectSpawned event) {
        consider(event.getGroundObject());
    }

    @Subscribe
    public void onGroundObjectDespawned(GroundObjectDespawned event) {
        forget(event.getGroundObject());
    }

    @Subscribe
    public void onGameStateChanged(GameStateChanged event) {
        if (event.getGameState() == GameState.LOADING) {
            marked.clear();
            HighlightChannel held = channel;
            if (held != null) {
                held.clear();
            }
        }
    }

    @Subscribe
    public void onConfigChanged(ConfigChanged event) {
        if (event.getGroup().equals(ObjectMarkersConfig.GROUP)) {
            targets = Targets.parse(config.objects());
            HighlightChannel held = channel;
            if (held != null) {
                held.configure(style());
            }
            clientThread.invoke(this::rebuild);
        }
    }

    /**
     * The game's highlight style from the settings.
     *
     * @return the style
     */
    private HighlightConfig style() {
        return HighlightConfig.DEFAULT
                .withHighlightColour(config.colour())
                // The settings page keeps the width in range; a hand-edited settings file might not
                .withOutlineWidth(Math.max(1, Math.min(config.width(), 16)))
                .withEnableModelOutline(config.outlineModel())
                .withEnableTileOutline(config.outlineTile())
                .withAlwaysOnTop(config.alwaysOnTop());
    }

    /**
     * A marked object's name. Client thread only.
     *
     * @param object the object
     * @return its definition's name, "" if it can't be read
     */
    String nameOf(TileObject object) {
        return names.computeIfAbsent(object.getId(), id -> {
            ObjectComposition composition = client.getObjectDefinition(id);
            return composition == null ? "" : composition.getName();
        });
    }

    /**
     * Marks the scene's listed objects afresh, from one read of the whole scene.
     */
    private void rebuild() {
        marked.clear();
        listed.clear();
        Scene scene = targets.isEmpty() || client.getGameState() != GameState.LOGGED_IN ? null : client.getScene();
        if (scene != null) {
            scene.getTileObjects().forEach(object -> {
                if (listed.computeIfAbsent(object.getId(), this::isListed)) {
                    marked.add(object);
                }
            });
        }
        HighlightChannel held = channel;
        if (held != null) {
            held.set(marked.stream().map(HighlightTarget::loc).toList());
        }
    }

    private void consider(TileObject object) {
        if (listed.computeIfAbsent(object.getId(), this::isListed) && marked.add(object)) {
            HighlightChannel held = channel;
            if (held != null) {
                held.add(HighlightTarget.loc(object));
            }
        }
    }

    private void forget(TileObject object) {
        HighlightChannel held = channel;
        if (marked.remove(object) && held != null) {
            held.remove(HighlightTarget.loc(object));
        }
    }

    /**
     * Whether an object id is in the settings, by id or by its definition's name.
     *
     * @param id the object id
     * @return true to mark objects with this id
     */
    private boolean isListed(int id) {
        Targets now = targets;
        if (now.ids().contains(id)) {
            return true;
        }
        if (now.names().isEmpty()) {
            return false;
        }
        ObjectComposition composition = client.getObjectDefinition(id);
        return composition != null && now.names().contains(composition.getName().toLowerCase(Locale.ROOT));
    }

    /**
     * What the settings list.
     *
     * @param names the names, lower-cased
     * @param ids   the ids
     */
    private record Targets(Set<String> names, Set<Integer> ids) {

        static final Targets NONE = new Targets(Set.of(), Set.of());

        /**
         * Splits the setting into names and ids.
         *
         * @param list comma-separated names and ids
         * @return the names (trimmed, lower-cased) and ids
         */
        static Targets parse(String list) {
            Set<String> names = new HashSet<>();
            Set<Integer> ids = new HashSet<>();
            for (String entry : list.split(",")) {
                String target = entry.trim();
                if (target.isEmpty()) {
                    continue;
                }
                try {
                    ids.add(Integer.parseInt(target));
                } catch (NumberFormatException e) {
                    names.add(target.toLowerCase(Locale.ROOT));
                }
            }
            return new Targets(Set.copyOf(names), Set.copyOf(ids));
        }

        boolean isEmpty() {
            return names.isEmpty() && ids.isEmpty();
        }
    }
}
