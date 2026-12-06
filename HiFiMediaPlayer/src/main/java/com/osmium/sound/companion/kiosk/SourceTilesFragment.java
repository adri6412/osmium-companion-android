/*
 * Copyright (c) 2026 Osmium Sound
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.osmium.sound.companion.kiosk;

import android.os.Bundle;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import org.json.JSONObject;

import com.osmium.sound.companion.R;
import com.osmium.sound.companion.appliance.ApplianceHttpClient;
import com.osmium.sound.companion.framework.BaseActivity;
import com.osmium.sound.companion.itemlist.IServiceItemListCallback;
import com.osmium.sound.companion.model.Action;
import com.osmium.sound.companion.model.JiveItem;
import com.osmium.sound.companion.service.ISqueezeService;
import com.osmium.sound.companion.service.event.HandshakeComplete;

/**
 * The Music tab's root: a grid of source tiles, mirroring the Qt kiosk
 * ({@code native-ui-qt/qml/Browser.qml} {@code sourceTiles}). The App tab has been folded in here as
 * the Qt kiosk did: the streaming services the server exposes become tiles alongside the local
 * library.
 *
 * <p>Fixed tiles: Favourites, Local library (which opens the nine library categories in
 * {@link HomeTilesFragment} one level down), and Radio. Between library and Radio sit the streaming
 * services discovered from the LMS {@code apps} command — Qobuz, Tidal, Spotify and Deezer — matched
 * on the app name (case-insensitively, with the server's alternate names: Tidal/Wimp, Spotify/Spotty),
 * in that fixed order, each drilling into {@code <app> items}. A Recommended tile appears after the
 * local library when the appliance reports the feature enabled (see {@link RecommendedFragment}); CD
 * sources are still planned for the Discover follow-up.
 */
public class SourceTilesFragment extends Fragment implements IServiceItemListCallback<JiveItem> {

    /** A source tile: an icon, a label and what tapping it does. */
    private static final class Tile {
        @DrawableRes final int icon;
        final CharSequence label;
        final Runnable onClick;

        Tile(@DrawableRes int icon, CharSequence label, Runnable onClick) {
            this.icon = icon;
            this.label = label;
            this.onClick = onClick;
        }
    }

    /** A streaming service we know how to badge, and the app names the server may expose it under. */
    private enum KnownService {
        QOBUZ(R.drawable.qobuz, "qobuz"),
        TIDAL(R.drawable.tidal, "tidal", "wimp"),
        SPOTIFY(R.drawable.spotify, "spotify", "spotty"),
        DEEZER(R.drawable.deezer, "deezer");

        @DrawableRes final int icon;
        final String[] keywords;

        KnownService(@DrawableRes int icon, String... keywords) {
            this.icon = icon;
            this.keywords = keywords;
        }

        static KnownService match(String appName) {
            if (appName == null) return null;
            String lower = appName.toLowerCase(Locale.ROOT);
            for (KnownService service : values()) {
                for (String keyword : service.keywords) {
                    if (lower.contains(keyword)) return service;
                }
            }
            return null;
        }
    }

    /** Response loop names the {@code apps} command answers with when {@code item_loop} is empty. */
    private static final String[] APPS_LOOPS = {"appss_loop", "apps_loop"};

    private final List<Tile> serviceTiles = new ArrayList<>();
    private RecyclerView grid;
    private TileAdapter adapter;
    private boolean appsRequested;
    /** Whether the appliance reports the Recommended feature available and enabled. */
    private boolean recEnabled;

    @NonNull
    private BaseActivity host() {
        return (BaseActivity) requireActivity();
    }

    @Nullable
    private ISqueezeService service() {
        return host().getService();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        grid = (RecyclerView) inflater.inflate(R.layout.kiosk_home, container, false);
        grid.setLayoutManager(new GridLayoutManager(requireContext(), 3));
        adapter = new TileAdapter();
        grid.setAdapter(adapter);
        return grid;
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        // The shell's sticky handshake event replays here if already connected, loading the services;
        // a later connect fires the same observer and refreshes them.
        host().repository().observe(getViewLifecycleOwner(), (HandshakeComplete event) -> loadApps());
        if (service() != null && service().isConnected()) {
            loadApps();
        }
        loadRecommendSettings();
    }

    /**
     * Asks the appliance whether the Recommended feature is available and enabled; the tile is shown
     * only then. Reaches api_server via the sources_server proxy, so it quietly fails (tile stays
     * hidden) when the phone is paired to a plain LMS rather than an Osmium appliance.
     */
    private void loadRecommendSettings() {
        ApplianceHttpClient.recommendSettings(new ApplianceHttpClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject body) {
                boolean enabled = body.optBoolean("available", true) && body.optBoolean("enabled", false);
                if (!isAdded() || enabled == recEnabled) return;
                recEnabled = enabled;
                if (adapter != null) adapter.rebuild();
            }

            @Override
            public void onFailure(String message) {
                // Not an Osmium appliance, or recommend not reachable: leave the tile hidden.
            }
        });
    }

    /** Requests the server's app list once connected, to discover streaming-service tiles. */
    private void loadApps() {
        if (appsRequested) return;
        ISqueezeService service = service();
        if (service == null || !service.isConnected()) return;
        appsRequested = true;
        service.pluginItems(0, "apps", this);
    }

    // --- IServiceItemListCallback<JiveItem> -----------------------------------------------------

    @Override
    public void onItemsReceived(int count, int start, Map<String, Object> parameters,
                                List<JiveItem> items, Class<JiveItem> dataType) {
        // Delivered on the CometD background thread; hop to the UI thread and bail if detached.
        if (!isAdded()) return;
        Map<KnownService, Tile> found = new LinkedHashMap<>();
        collectFromAlternateLoop(parameters, found);
        if (found.isEmpty()) {
            collectFromItemLoop(items, found);
        }
        host().runOnUiThread(() -> applyServices(found));
    }

    @Override
    public Object getClient() {
        return this;
    }

    /** Reads the {@code appss_loop}/{@code apps_loop} rows (name + plugin cmd), the documented shape. */
    private void collectFromAlternateLoop(Map<String, Object> parameters, Map<KnownService, Tile> found) {
        if (parameters == null) return;
        List<?> loop = null;
        for (String name : APPS_LOOPS) {
            Object value = parameters.get(name);
            if (value instanceof List<?> list && !list.isEmpty()) {
                loop = list;
                break;
            }
        }
        if (loop == null) return;
        for (Object entry : loop) {
            if (!(entry instanceof Map<?, ?> rowMap)) continue;
            String name = asString(rowMap.get("name"));
            String cmd = asString(rowMap.get("cmd"));
            if (cmd == null || cmd.isEmpty()) continue;
            addService(found, name, browseAction(new String[]{cmd, "items"}));
        }
    }

    /** Fallback: a server that honoured {@code menu:1} answers with item_loop rows carrying go actions. */
    private void collectFromItemLoop(List<JiveItem> items, Map<KnownService, Tile> found) {
        if (items == null) return;
        for (JiveItem item : items) {
            if (item == null) continue;
            String name = item.getName();
            Action action = item.goAction;
            if (action == null && item.getId() != null && !item.getId().isEmpty()) {
                action = browseAction(new String[]{item.getId(), "items"});
            }
            if (action == null) continue;
            addService(found, name, action);
        }
    }

    /** Records the first app matching a known service, badged with our icon, keyed to keep order. */
    private void addService(Map<KnownService, Tile> found, String appName, Action action) {
        KnownService service = KnownService.match(appName);
        if (service == null || found.containsKey(service)) return;
        CharSequence label = (appName != null && !appName.isEmpty()) ? appName : service.name();
        found.put(service, new Tile(service.icon, label, () -> openBrowse(label, action)));
    }

    /** Rebuilds the service tiles in the fixed Qobuz/Tidal/Spotify/Deezer order and refreshes the grid. */
    private void applyServices(Map<KnownService, Tile> found) {
        if (!isAdded()) return;
        serviceTiles.clear();
        for (KnownService service : KnownService.values()) {
            Tile tile = found.get(service);
            if (tile != null) serviceTiles.add(tile);
        }
        if (adapter != null) adapter.rebuild();
    }

    // --- Tiles ----------------------------------------------------------------------------------

    /** The current tile list: Favourites, Local library, [services], Radio. */
    private List<Tile> buildTiles() {
        List<Tile> tiles = new ArrayList<>();
        tiles.add(new Tile(R.drawable.favorites, getString(R.string.kiosk_tile_favorites),
                () -> openBrowse(getString(R.string.kiosk_tile_favorites),
                        browseAction(new String[]{"favorites", "items"}))));
        tiles.add(new Tile(R.drawable.library_music, getString(R.string.kiosk_source_library),
                () -> shell().openLibraryHome()));
        if (recEnabled) {
            tiles.add(new Tile(R.drawable.recommend, getString(R.string.kiosk_tile_recommended),
                    () -> shell().openRecommended()));
        }
        tiles.addAll(serviceTiles);
        tiles.add(new Tile(R.drawable.internet_radio, getString(R.string.kiosk_tab_radio),
                () -> shell().openRadios()));
        return tiles;
    }

    private MainActivity shell() {
        return (MainActivity) requireActivity();
    }

    /** Drills into a browse listing inside the shell (favourites and the streaming services). */
    private void openBrowse(CharSequence title, Action action) {
        Map<String, Object> record = new HashMap<>();
        record.put("name", title != null ? title.toString() : "");
        JiveItem parent = new JiveItem(record);
        shell().pushBrowse(parent, action);
    }

    /** A forged browse action ({@code <cmd…> menu:1}), mirroring {@code ServerItemsFragment.browseAction}. */
    private static Action browseAction(String[] cmd) {
        Action.JsonAction json = new Action.JsonAction();
        json.cmd(cmd);
        json.param("menu", "1");
        // Forged actions must carry a (possibly empty) players array: Action.isPlayerSpecific() reads
        // players.length with no null guard, so a null here NPEs the active-player observer.
        json.players = new String[0];
        Action action = new Action();
        action.action = json;
        return action;
    }

    private static String asString(Object value) {
        return value != null ? String.valueOf(value) : null;
    }

    private final class TileAdapter extends RecyclerView.Adapter<TileAdapter.TileHolder> {

        private List<Tile> tiles = buildTiles();

        void rebuild() {
            tiles = buildTiles();
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public TileHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.kiosk_home_tile, parent, false);
            return new TileHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull TileHolder holder, int position) {
            Tile tile = tiles.get(position);
            holder.icon.setImageResource(tile.icon);
            holder.label.setText(tile.label);
            holder.itemView.setOnClickListener(v -> tile.onClick.run());
        }

        @Override
        public int getItemCount() {
            return tiles.size();
        }

        final class TileHolder extends RecyclerView.ViewHolder {
            final ImageView icon;
            final TextView label;

            TileHolder(@NonNull View itemView) {
                super(itemView);
                icon = itemView.findViewById(R.id.tile_icon);
                label = itemView.findViewById(R.id.tile_label);
            }
        }
    }
}
