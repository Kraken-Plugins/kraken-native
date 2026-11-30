package com.kraken.client.plugins.grounditems;

import com.kraken.api.Client;
import com.kraken.api.actor.Player;
import com.kraken.api.coords.LocalPoint;
import com.kraken.api.coords.WorldPoint;
import com.kraken.api.draw.Anchor;
import com.kraken.api.draw.DrawFont;
import com.kraken.api.draw.DrawItem;
import com.kraken.api.gameval.ItemID;
import com.kraken.api.gameval.VarbitID;
import com.kraken.api.scene.WorldView;
import com.kraken.client.plugins.grounditems.config.ItemHighlightMode;
import com.kraken.client.plugins.grounditems.config.OwnershipFilterMode;
import com.kraken.client.plugins.grounditems.config.PriceDisplayMode;
import com.kraken.client.ui.overlay.TileMark;
import com.kraken.client.util.QuantityFormatter;

import java.awt.Color;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Works out what Ground Items draws on the scene: each shown item's name, quantity and prices over its tile, the
 * lines of one tile stacked upwards, and the tiles outlined if the setting is on. Runs on the client thread, like the
 * plugin's state.
 *
 * <p>The client's item piles hold no despawn times, so no timers are drawn.
 */
final class GroundItemsDrawing {

    /**
     * How far from the local player items are drawn, in local units.
     */
    static final int MAX_DISTANCE = 2500;

    /**
     * How far above the ground the text goes, in local units, so it doesn't cover the items.
     */
    static final int OFFSET_Z = 20;

    /**
     * The gap between the lines of one tile, in the client's pixels.
     */
    static final int STRING_GAP = 15;

    private static final Color TILE_FILL = new Color(0, 0, 0, 50);
    private static final float TILE_STROKE = 2f;

    private final Client client;
    private final GroundItemsPlugin plugin;
    private final GroundItemsConfig config;
    private final StringBuilder itemStringBuilder = new StringBuilder();

    /**
     * How many lines each tile has so far in the pass being built.
     */
    private final Map<WorldPoint, Integer> offsetMap = new HashMap<>();

    /**
     * What to draw.
     *
     * @param tiles the tiles to outline
     * @param texts the items' lines
     */
    record Drawn(List<TileMark> tiles, List<DrawItem> texts) {

        /**
         * Nothing.
         */
        static final Drawn NONE = new Drawn(List.of(), List.of());
    }

    /**
     * The drawing of a plugin's items.
     *
     * @param client the game
     * @param plugin the plugin, holding the items
     * @param config the settings
     */
    GroundItemsDrawing(Client client, GroundItemsPlugin plugin, GroundItemsConfig config) {
        this.client = client;
        this.plugin = plugin;
        this.config = config;
    }

    /**
     * What the items on the ground call for now.
     *
     * @param font the font the lines are drawn in
     * @return the tiles and the lines
     */
    Drawn build(DrawFont font) {
        ItemHighlightMode highlightMode = config.itemHighlightMode();
        boolean hotkey = plugin.isHotKeyPressed();
        boolean noText = (highlightMode == ItemHighlightMode.MENU || highlightMode == ItemHighlightMode.NONE
                || plugin.isHideAll()) && !hotkey;
        boolean highlightTiles = config.highlightTiles();
        if (noText && !highlightTiles) {
            return Drawn.NONE;
        }
        Player player = client.getLocalPlayer();
        LocalPoint localLocation = player == null ? null : player.getLocalLocation();
        GroundItemRules rules = plugin.getRules();
        WorldView view = client.getTopLevelWorldView();
        if (localLocation == null || rules == null || view == null) {
            return Drawn.NONE;
        }
        offsetMap.clear();
        DrawItem.Text.Effect effect = config.textOutline() ? DrawItem.Text.Effect.OUTLINE
                : DrawItem.Text.Effect.SHADOW;
        OwnershipFilterMode ownershipFilterMode = config.ownershipFilterMode();
        int accountType = client.getVarbitValue(VarbitID.IRONMAN);
        Set<TileMark> tiles = new LinkedHashSet<>();
        List<DrawItem> texts = new ArrayList<>();

        for (GroundItem item : plugin.groundItems()) {
            LocalPoint groundPoint = LocalPoint.fromWorld(view, item.getLocation());
            if (groundPoint == null || localLocation.distanceTo(groundPoint) > MAX_DISTANCE
                    || !GroundItemRules.shouldDisplayItem(ownershipFilterMode, item.getOwnership(), accountType)) {
                continue;
            }
            rules.updateItemColor(item);
            if (!item.highlighted && !hotkey && (item.hidden || config.showHighlightedOnly())) {
                continue;
            }
            Color color = item.color;
            if (highlightTiles) {
                tiles.add(new TileMark(item.getLocation(), color, TILE_FILL, TILE_STROKE));
            }
            if (noText) {
                continue;
            }
            int offset = offsetMap.compute(item.getLocation(), (k, v) -> v != null ? v + 1 : 0);
            item.setOffset(offset);
            texts.add(new DrawItem.Text(Anchor.tile(item.getLocation()).lift(OFFSET_Z), itemText(item), font, color,
                    effect, DrawItem.Text.Align.CENTER, 0, -STRING_GAP * offset));
        }
        return new Drawn(List.copyOf(tiles), texts);
    }

    /**
     * An item's line: its name, its quantity if more than one, and its prices as the settings choose (none for
     * coins).
     *
     * @param item the item
     * @return the text
     */
    private String itemText(GroundItem item) {
        itemStringBuilder.setLength(0);
        itemStringBuilder.append(item.getName());
        if (item.getQuantity() > 1) {
            itemStringBuilder.append(" (").append(QuantityFormatter.quantityToStackSize(item.getQuantity()))
                    .append(')');
        }
        if (item.getId() != ItemID.COINS) {
            PriceDisplayMode displayMode = config.priceDisplayMode();
            if (displayMode == PriceDisplayMode.BOTH) {
                if (item.getGePrice() > 0) {
                    itemStringBuilder.append(" (GE: ").append(QuantityFormatter.quantityToStackSize(item.getGePrice()))
                            .append(" gp)");
                }
                if (item.getHaPrice() > 0) {
                    itemStringBuilder.append(" (HA: ").append(QuantityFormatter.quantityToStackSize(item.getHaPrice()))
                            .append(" gp)");
                }
            } else if (displayMode != PriceDisplayMode.OFF) {
                long price = displayMode == PriceDisplayMode.GE ? item.getGePrice() : item.getHaPrice();
                if (price > 0) {
                    itemStringBuilder.append(" (").append(QuantityFormatter.quantityToStackSize(price))
                            .append(" gp)");
                }
            }
        }
        return itemStringBuilder.toString();
    }
}
