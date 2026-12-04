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

import android.content.SharedPreferences;
import android.os.Bundle;
import android.text.Html;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.DrawableRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;

import com.google.android.material.card.MaterialCardView;
import com.google.android.material.chip.Chip;
import com.google.android.material.chip.ChipGroup;
import com.google.android.material.materialswitch.MaterialSwitch;

import com.osmium.sound.companion.HiFiMediaPlayer;
import com.osmium.sound.companion.R;
import com.osmium.sound.companion.framework.BaseActivity;
import com.osmium.sound.companion.itemlist.IServiceItemListCallback;
import com.osmium.sound.companion.model.Action;
import com.osmium.sound.companion.model.CurrentTrack;
import com.osmium.sound.companion.model.JiveItem;
import com.osmium.sound.companion.model.PlayerState;
import com.osmium.sound.companion.model.SlimCommand;
import com.osmium.sound.companion.service.ISqueezeService;
import com.osmium.sound.companion.service.event.HandshakeComplete;
import com.osmium.sound.companion.service.event.MusicChanged;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * The Discover tab, mirroring the Qt kiosk {@code DiscoverTab.qml}: endless mixes with a genre
 * filter and saved presets, Don't Stop The Music, similar artists and a biography for the
 * now-playing artist. Each section hides itself until the plugin that feeds it answers, exactly as
 * the Qt tab does.
 *
 * <p>Player-specific commands ({@code randomplay}, {@code randomplaychoosegenre},
 * {@code randomplaygenreselectall}, setting {@code playerpref}) go through
 * {@link ISqueezeService#action(Action.JsonAction)}, which targets the active player. List queries
 * ({@code randomplaygenrelist}, {@code musicartistinfo}, {@code artists}) use
 * {@link ISqueezeService#requestItems}, and the one player-specific query — the Don't Stop The Music
 * probe — uses {@link ISqueezeService#playerRequest}. Genre presets persist in SharedPreferences
 * (the Qt kiosk keeps them in a JSON file).
 */
public class DiscoverFragment extends Fragment {

    private static final String PRESET_KEY = "kiosk_discover_genre_presets";
    private static final int MAX_PRESETS = 8;
    private static final int MAX_PRESET_GENRES = 16;

    private static final String DSTM_PREF = "plugin.dontstopthemusic:provider";

    /** A genre and whether it is currently included in the random mix. */
    private static final class Genre {
        final String name;
        boolean included;

        Genre(String name, boolean included) {
            this.name = name;
            this.included = included;
        }
    }

    // Views
    private TextView filterLabel;
    private MaterialCardView genrePanel;
    private TextView genresStatus;
    private View genresBody;
    private ChipGroup presetGroup;
    private View presetDeleteRow;
    private TextView presetDeleteText;
    private TextView presetDeleteConfirm;
    private ChipGroup genreGroup;
    private EditText presetName;
    private TextView mixMsg;
    private MaterialCardView dstmCard;
    private TextView dstmSubtitle;
    private MaterialSwitch dstmSwitch;
    private View similarSection;
    private TextView similarHeader;
    private ChipGroup similarGroup;
    private MaterialCardView bioCard;
    private TextView bioTitle;
    private TextView bioBody;
    private TextView bioToggle;
    private TextView hint;

    // State
    private final List<Genre> genres = new ArrayList<>();
    private final List<JSONObject> presets = new ArrayList<>();
    private int genState = 0; // 0 never 1 loading 2 ready 3 error
    private boolean panelOpen;
    private boolean updatingGenreChips;
    private int presetDel = -1;

    private boolean dstmProbed;
    private String dstmProvider = "";
    private String dstmLast = "";

    private String contextArtist;
    private boolean bioExpanded;

    @NonNull
    private BaseActivity host() {
        return (BaseActivity) requireActivity();
    }

    private MainActivity shell() {
        return (MainActivity) requireActivity();
    }

    @Nullable
    private ISqueezeService service() {
        return host().getService();
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container,
                             @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.kiosk_discover, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);

        filterLabel = v.findViewById(R.id.discover_filter_label);
        genrePanel = v.findViewById(R.id.discover_genre_panel);
        genresStatus = v.findViewById(R.id.discover_genres_status);
        genresBody = v.findViewById(R.id.discover_genres_body);
        presetGroup = v.findViewById(R.id.discover_preset_group);
        presetDeleteRow = v.findViewById(R.id.discover_preset_delete_row);
        presetDeleteText = v.findViewById(R.id.discover_preset_delete_text);
        presetDeleteConfirm = v.findViewById(R.id.discover_preset_delete_confirm);
        genreGroup = v.findViewById(R.id.discover_genre_group);
        presetName = v.findViewById(R.id.discover_preset_name);
        mixMsg = v.findViewById(R.id.discover_mix_msg);
        dstmCard = v.findViewById(R.id.discover_dstm_card);
        dstmSubtitle = v.findViewById(R.id.discover_dstm_subtitle);
        dstmSwitch = v.findViewById(R.id.discover_dstm_switch);
        similarSection = v.findViewById(R.id.discover_similar_section);
        similarHeader = v.findViewById(R.id.discover_similar_header);
        similarGroup = v.findViewById(R.id.discover_similar_group);
        bioCard = v.findViewById(R.id.discover_bio_card);
        bioTitle = v.findViewById(R.id.discover_bio_title);
        bioBody = v.findViewById(R.id.discover_bio_body);
        bioToggle = v.findViewById(R.id.discover_bio_toggle);
        hint = v.findViewById(R.id.discover_hint);

        bindMix(v.findViewById(R.id.discover_mix_tracks), R.drawable.shuffle,
                R.string.kiosk_discover_mix_tracks, "tracks");
        bindMix(v.findViewById(R.id.discover_mix_albums), R.drawable.icon_album,
                R.string.kiosk_discover_mix_albums, "albums");
        bindMix(v.findViewById(R.id.discover_mix_artists), R.drawable.person,
                R.string.kiosk_discover_mix_artists, "contributors");

        filterLabel.setOnClickListener(x -> togglePanel());
        v.findViewById(R.id.discover_select_all).setOnClickListener(x -> selectAllGenres(true));
        v.findViewById(R.id.discover_select_none).setOnClickListener(x -> selectAllGenres(false));
        v.findViewById(R.id.discover_preset_save).setOnClickListener(x -> saveCurrentAsPreset());
        presetDeleteConfirm.setOnClickListener(x -> deleteSelectedPreset());
        bioCard.setOnClickListener(x -> toggleBio());

        dstmSwitch.setOnClickListener(x -> toggleDstm());

        loadPresets();
        updateFilterLabel();

        host().repository().observe(getViewLifecycleOwner(), (HandshakeComplete e) -> onConnected());
        host().repository().observe(getViewLifecycleOwner(), (MusicChanged e) -> refreshContext());

        onConnected();
    }

    private void onConnected() {
        ISqueezeService s = service();
        if (s == null || !s.isConnected()) return;
        probeDstm();
        refreshContext();
    }

    // --- Endless mixes --------------------------------------------------------------------------

    private void bindMix(View card, @DrawableRes int icon, int labelRes, String mode) {
        ((ImageView) card.findViewById(R.id.mix_icon)).setImageResource(icon);
        ((TextView) card.findViewById(R.id.mix_label)).setText(labelRes);
        card.setOnClickListener(x -> {
            if (!send("randomplay", mode)) return;
            mixMsg.setText(R.string.kiosk_discover_mix_started);
            mixMsg.setVisibility(View.VISIBLE);
        });
    }

    private void togglePanel() {
        panelOpen = !panelOpen;
        genrePanel.setVisibility(panelOpen ? View.VISIBLE : View.GONE);
        if (panelOpen && genState == 0) loadGenres();
    }

    private void loadGenres() {
        genState = 1;
        genresStatus.setVisibility(View.VISIBLE);
        genresStatus.setText(R.string.kiosk_discover_genres_loading);
        genresBody.setVisibility(View.GONE);
        ISqueezeService s = service();
        if (s == null) {
            genState = 3;
            genresStatus.setText(R.string.kiosk_discover_genres_error);
            return;
        }
        s.requestItems(new SlimCommand().cmd("randomplaygenrelist"), new RawCallback() {
            @Override
            void onData(Map<String, Object> p) {
                List<Genre> out = new ArrayList<>();
                for (Map<String, Object> row : rows(p.get("item_loop"))) {
                    // The real randomplaygenrelist rows carry `text` + `checkbox`; the first two
                    // entries ("Select all"/"Select none") have no checkbox and are dropped.
                    Object cb = row.get("checkbox");
                    String text = str(row.get("text"));
                    if (cb == null || text == null || text.isEmpty()) continue;
                    out.add(new Genre(text, "1".equals(str(cb))));
                }
                genres.clear();
                genres.addAll(out);
                genState = genres.isEmpty() ? 3 : 2;
                renderGenres();
            }

            @Override
            void onError() {
                genState = 3;
                if (isAdded()) {
                    genresStatus.setVisibility(View.VISIBLE);
                    genresStatus.setText(R.string.kiosk_discover_genres_error);
                    genresBody.setVisibility(View.GONE);
                }
            }
        });
    }

    private void renderGenres() {
        if (genState != 2) {
            genresStatus.setVisibility(View.VISIBLE);
            genresStatus.setText(genState == 3
                    ? R.string.kiosk_discover_genres_error : R.string.kiosk_discover_genres_loading);
            genresBody.setVisibility(View.GONE);
            updateFilterLabel();
            return;
        }
        genresStatus.setVisibility(View.GONE);
        genresBody.setVisibility(View.VISIBLE);

        updatingGenreChips = true;
        genreGroup.removeAllViews();
        for (int i = 0; i < genres.size(); i++) {
            Genre g = genres.get(i);
            Chip chip = new Chip(requireContext());
            chip.setText(g.name);
            chip.setCheckable(true);
            chip.setChecked(g.included);
            final int index = i;
            chip.setOnCheckedChangeListener((btn, checked) -> {
                if (updatingGenreChips) return;
                setGenre(index, checked);
            });
            genreGroup.addView(chip);
        }
        updatingGenreChips = false;
        renderPresets();
        updateFilterLabel();
    }

    private void setGenre(int index, boolean on) {
        if (index < 0 || index >= genres.size()) return;
        genres.get(index).included = on;
        send("randomplaychoosegenre", genres.get(index).name, on ? "1" : "0");
        updateFilterLabel();
    }

    private void selectAllGenres(boolean on) {
        if (genState != 2) return;
        send("randomplaygenreselectall", on ? "1" : "0");
        for (Genre g : genres) g.included = on;
        syncGenreChips();
        updateFilterLabel();
    }

    private void syncGenreChips() {
        updatingGenreChips = true;
        for (int i = 0; i < genreGroup.getChildCount() && i < genres.size(); i++) {
            View child = genreGroup.getChildAt(i);
            if (child instanceof Chip) ((Chip) child).setChecked(genres.get(i).included);
        }
        updatingGenreChips = false;
    }

    private int includedCount() {
        int n = 0;
        for (Genre g : genres) if (g.included) n++;
        return n;
    }

    private void updateFilterLabel() {
        boolean filtered = genState == 2 && includedCount() < genres.size();
        filterLabel.setText(filtered
                ? getString(R.string.kiosk_discover_genres_count, includedCount(), genres.size())
                : getString(R.string.kiosk_discover_genres_all));
    }

    // --- Genre presets --------------------------------------------------------------------------

    private SharedPreferences prefs() {
        return HiFiMediaPlayer.getPreferences().getSharedPreferences();
    }

    private void loadPresets() {
        presets.clear();
        try {
            JSONArray arr = new JSONArray(prefs().getString(PRESET_KEY, "[]"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o != null && !o.optString("name").isEmpty()) presets.add(o);
            }
        } catch (Exception ignored) {
            // A malformed store is treated as "no presets", like the Qt kiosk.
        }
    }

    private void savePresets() {
        JSONArray arr = new JSONArray();
        for (JSONObject o : presets) arr.put(o);
        prefs().edit().putString(PRESET_KEY, arr.toString()).apply();
    }

    private void renderPresets() {
        presetGroup.removeAllViews();
        for (int i = 0; i < presets.size(); i++) {
            JSONObject preset = presets.get(i);
            Chip chip = new Chip(requireContext());
            chip.setText(preset.optString("name"));
            chip.setCloseIconVisible(true);
            final int index = i;
            chip.setOnClickListener(x -> applyPreset(index));
            chip.setOnCloseIconClickListener(x -> {
                presetDel = index;
                renderPresetDelete();
            });
            presetGroup.addView(chip);
        }
        renderPresetDelete();
    }

    private void renderPresetDelete() {
        if (presetDel < 0 || presetDel >= presets.size()) {
            presetDeleteRow.setVisibility(View.GONE);
            return;
        }
        presetDeleteRow.setVisibility(View.VISIBLE);
        presetDeleteText.setText(getString(R.string.kiosk_discover_preset_delete_confirm,
                presets.get(presetDel).optString("name")));
    }

    private void deleteSelectedPreset() {
        if (presetDel < 0 || presetDel >= presets.size()) return;
        presets.remove(presetDel);
        presetDel = -1;
        savePresets();
        renderPresets();
    }

    private void applyPreset(int index) {
        if (index < 0 || index >= presets.size() || genState != 2) return;
        JSONArray names = presets.get(index).optJSONArray("genres");
        if (names == null) return;
        List<String> wanted = new ArrayList<>();
        for (int i = 0; i < names.length(); i++) wanted.add(names.optString(i));

        send("randomplaygenreselectall", "0");
        for (String name : wanted) send("randomplaychoosegenre", name, "1");
        for (Genre g : genres) g.included = wanted.contains(g.name);
        syncGenreChips();
        updateFilterLabel();
    }

    private void saveCurrentAsPreset() {
        String name = presetName.getText() == null ? "" : presetName.getText().toString().trim();
        if (name.isEmpty() || presets.size() >= MAX_PRESETS || genState != 2) return;
        List<String> included = new ArrayList<>();
        for (Genre g : genres) {
            if (g.included && included.size() < MAX_PRESET_GENRES) included.add(g.name);
        }
        if (included.isEmpty()) return;
        try {
            JSONObject preset = new JSONObject();
            preset.put("name", name);
            preset.put("genres", new JSONArray(included));
            presets.add(preset);
            savePresets();
            renderPresets();
        } catch (Exception ignored) {
        }
        presetName.setText("");
    }

    // --- Don't Stop The Music -------------------------------------------------------------------

    private void probeDstm() {
        if (dstmProbed) return;
        ISqueezeService s = service();
        if (s == null) return;
        dstmProbed = true;
        s.playerRequest(new SlimCommand().cmd("playerpref", DSTM_PREF, "?"), new RawCallback() {
            @Override
            void onData(Map<String, Object> p) {
                Object value = p.containsKey("_p2") ? p.get("_p2")
                        : (p.containsKey("value") ? p.get("value") : p.get("_value"));
                String v = str(value);
                if (v == null || v.equals("?")) return; // no such pref -> plugin not configured
                dstmProvider = v;
                dstmCard.setVisibility(View.VISIBLE);
                renderDstm();
            }

            @Override
            void onError() {
                // Leave the card hidden, as the Qt tab does when the probe fails.
            }
        });
    }

    private void renderDstm() {
        boolean on = !dstmProvider.isEmpty();
        dstmSubtitle.setText(on
                ? getString(R.string.kiosk_discover_dstm_on, dstmProvider)
                : getString(R.string.kiosk_discover_dstm_off));
        dstmSwitch.setChecked(on);
    }

    private void toggleDstm() {
        if (!dstmProvider.isEmpty()) {
            dstmLast = dstmProvider;
            send("playerpref", DSTM_PREF, "");
            dstmProvider = "";
        } else if (!dstmLast.isEmpty()) {
            send("playerpref", DSTM_PREF, dstmLast);
            dstmProvider = dstmLast;
        }
        renderDstm();
    }

    // --- Similar artists + biography ------------------------------------------------------------

    private void refreshContext() {
        String artist = currentArtist();
        if (TextUtils.equals(artist, contextArtist)) return;
        contextArtist = artist;
        bioExpanded = false;

        similarSection.setVisibility(View.GONE);
        similarGroup.removeAllViews();
        bioCard.setVisibility(View.GONE);
        hint.setVisibility(View.VISIBLE);

        if (artist == null) return;
        ISqueezeService s = service();
        if (s == null || !s.isConnected()) return;

        final String forArtist = artist;
        s.requestItems(new SlimCommand().cmd("musicartistinfo", "similarartists", "artist:" + artist),
                new RawCallback() {
                    @Override
                    void onData(Map<String, Object> p) {
                        if (!forArtist.equals(contextArtist)) return;
                        List<Map<String, Object>> loop = rows(p.get("similarartists_loop"));
                        if (loop.isEmpty()) loop = rows(p.get("item_loop"));
                        List<String> names = new ArrayList<>();
                        for (Map<String, Object> row : loop) {
                            String nm = str(row.get("name"));
                            if (nm == null) nm = str(row.get("artist"));
                            if (nm != null && names.size() < 12) names.add(nm);
                        }
                        if (names.isEmpty()) return;
                        resolveSimilar(forArtist, names);
                    }

                    @Override
                    void onError() {
                    }
                });

        s.requestItems(new SlimCommand().cmd("musicartistinfo", "biography", "artist:" + artist),
                new RawCallback() {
                    @Override
                    void onData(Map<String, Object> p) {
                        if (!forArtist.equals(contextArtist)) return;
                        String b = str(p.get("biography"));
                        if (b == null) b = str(p.get("biography_text"));
                        if (b == null) {
                            List<Map<String, Object>> loop = rows(p.get("item_loop"));
                            if (!loop.isEmpty()) b = str(loop.get(0).get("name"));
                        }
                        b = stripHtml(b);
                        if (b == null || b.isEmpty()) return;
                        bioTitle.setText(getString(R.string.kiosk_discover_bio, forArtist));
                        bioBody.setText(b);
                        bioExpanded = false;
                        bioBody.setMaxLines(3);
                        bioToggle.setText("+");
                        bioCard.setVisibility(View.VISIBLE);
                        hint.setVisibility(View.GONE);
                    }

                    @Override
                    void onError() {
                    }
                });
    }

    /** Matches similar-artist names to library artist ids so in-library ones open their page. */
    private void resolveSimilar(String forArtist, List<String> names) {
        ISqueezeService s = service();
        if (s == null) {
            showSimilar(forArtist, names, null);
            return;
        }
        s.requestItems(new SlimCommand().cmd("artists"), new RawCallback() {
            @Override
            void onData(Map<String, Object> p) {
                if (!forArtist.equals(contextArtist)) return;
                Map<String, String> byName = new java.util.HashMap<>();
                for (Map<String, Object> row : rows(p.get("artists_loop"))) {
                    String name = str(row.get("artist"));
                    String id = str(row.get("id"));
                    if (name != null && id != null) byName.put(name.toLowerCase(Locale.ROOT), id);
                }
                showSimilar(forArtist, names, byName);
            }

            @Override
            void onError() {
                showSimilar(forArtist, names, null);
            }
        });
    }

    private void showSimilar(String forArtist, List<String> names, @Nullable Map<String, String> ids) {
        if (!isAdded() || !forArtist.equals(contextArtist)) return;
        similarGroup.removeAllViews();
        for (String name : names) {
            String id = ids == null ? null : ids.get(name.toLowerCase(Locale.ROOT));
            Chip chip = new Chip(requireContext());
            chip.setText(name);
            if (id != null) {
                chip.setOnClickListener(x -> openArtist(id, name));
            } else {
                chip.setClickable(false);
                chip.setAlpha(0.6f);
            }
            similarGroup.addView(chip);
        }
        similarHeader.setText(getString(R.string.kiosk_discover_similar_to, forArtist).toUpperCase(Locale.getDefault()));
        similarSection.setVisibility(View.VISIBLE);
        hint.setVisibility(View.GONE);
    }

    private void openArtist(String artistId, String name) {
        Map<String, Object> record = new java.util.HashMap<>();
        record.put("name", name);
        JiveItem parent = new JiveItem(record);

        Action.JsonAction json = new Action.JsonAction();
        json.cmd(new String[]{"albums"});
        json.param("artist_id", artistId);
        json.param("menu", "1");
        json.players = new String[0];
        Action action = new Action();
        action.action = json;
        shell().pushBrowse(parent, action);
    }

    private void toggleBio() {
        bioExpanded = !bioExpanded;
        bioBody.setMaxLines(bioExpanded ? Integer.MAX_VALUE : 3);
        bioToggle.setText(bioExpanded ? "−" : "+");
    }

    @Nullable
    private String currentArtist() {
        ISqueezeService s = service();
        if (s == null) return null;
        PlayerState state = s.getActivePlayerState();
        if (state == null) return null;
        CurrentTrack track = state.getCurrentTrack();
        if (track == null || track.songInfo == null) return null;
        String artist = track.songInfo.getArtist();
        return (artist == null || artist.isEmpty()) ? null : artist;
    }

    // --- Helpers --------------------------------------------------------------------------------

    /** Sends a player-specific fire-and-forget command to the active player. */
    private boolean send(String... cmd) {
        ISqueezeService s = service();
        if (s == null || !s.isConnected()) return false;
        Action.JsonAction json = new Action.JsonAction();
        json.cmd(cmd);
        s.action(json);
        return true;
    }

    /** Turns a response loop ({@code Object[]} or {@code List}) into a list of record maps. */
    @SuppressWarnings("unchecked")
    private static List<Map<String, Object>> rows(Object loop) {
        List<Map<String, Object>> out = new ArrayList<>();
        if (loop instanceof Object[]) {
            for (Object o : (Object[]) loop) if (o instanceof Map) out.add((Map<String, Object>) o);
        } else if (loop instanceof List<?>) {
            for (Object o : (List<?>) loop) if (o instanceof Map) out.add((Map<String, Object>) o);
        }
        return out;
    }

    @Nullable
    private static String str(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    @Nullable
    private static String stripHtml(@Nullable String s) {
        if (s == null) return null;
        return Html.fromHtml(s, Html.FROM_HTML_MODE_LEGACY).toString().trim();
    }

    /**
     * A raw-response callback: it reads the full response record ({@code parameters}) and ignores the
     * typed item list. Delivered on the CometD background thread, it hops to the UI thread and bails
     * if the fragment has detached.
     */
    private abstract class RawCallback implements IServiceItemListCallback<JiveItem> {
        abstract void onData(Map<String, Object> parameters);

        void onError() {
        }

        @Override
        public void onItemsReceived(int count, int start, Map<String, Object> parameters,
                                    List<JiveItem> items, Class<JiveItem> dataType) {
            final Map<String, Object> p = parameters;
            host().runOnUiThread(() -> {
                if (!isAdded()) return;
                if (p == null) {
                    onError();
                } else {
                    onData(p);
                }
            });
        }

        @Override
        public Object getClient() {
            return DiscoverFragment.this;
        }
    }
}
