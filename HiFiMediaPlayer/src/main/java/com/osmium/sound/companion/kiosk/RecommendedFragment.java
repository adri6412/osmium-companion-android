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

import android.net.Uri;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.fragment.app.Fragment;
import androidx.recyclerview.widget.GridLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

import com.osmium.sound.companion.R;
import com.osmium.sound.companion.Util;
import com.osmium.sound.companion.appliance.ApplianceHttpClient;
import com.osmium.sound.companion.framework.BaseActivity;
import com.osmium.sound.companion.model.Action;
import com.osmium.sound.companion.service.ISqueezeService;
import com.osmium.sound.companion.util.ImageFetcher;

/**
 * The Recommended screen, mirroring the Qt kiosk {@code LibraryModel.Recommended} view: a grid of
 * suggested albums, each with a play disc and a dismiss/block control, plus a "Refresh now" action.
 *
 * <p>Unlike the other kiosk fragments this one is fed by the appliance HTTP API (not CometD):
 * {@code GET /recommendations} returns the list and a {@code state} explaining an empty one. Those
 * paths live in {@code api_server.py} on the appliance's loopback port and are reached through the
 * {@code sources_server.py} pairing-gated proxy. Playback, however, still goes through the normal
 * player action channel: a local album loads by {@code album_id}, a streaming album by its play URL.
 */
public class RecommendedFragment extends Fragment {

    /** One recommended album as parsed from {@code /recommendations}. */
    private static final class Rec {
        String album = "";
        String artist = "";
        String cover = "";
        String source = "";
        String playKind = "";   // "album_id" (local) | "url" (streaming)
        String playId = "";
        String albumKey = "";

        boolean isLocal() {
            return "album_id".equals(playKind);
        }
    }

    private final List<Rec> items = new ArrayList<>();

    private RecyclerView grid;
    private TextView status;
    private ProgressBar loading;
    private MaterialButton refresh;
    private RecAdapter adapter;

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
        return inflater.inflate(R.layout.kiosk_recommended, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View v, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(v, savedInstanceState);
        grid = v.findViewById(R.id.rec_grid);
        status = v.findViewById(R.id.rec_status);
        loading = v.findViewById(R.id.rec_loading);
        refresh = v.findViewById(R.id.rec_refresh);

        grid.setLayoutManager(new GridLayoutManager(requireContext(), 2));
        adapter = new RecAdapter();
        grid.setAdapter(adapter);

        refresh.setOnClickListener(x -> runRecommend());

        load();
    }

    // --- Loading --------------------------------------------------------------------------------

    private void load() {
        loading.setVisibility(View.VISIBLE);
        status.setVisibility(View.GONE);
        grid.setVisibility(View.GONE);
        ApplianceHttpClient.recommendations(new ApplianceHttpClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject body) {
                if (!isAdded()) return;
                render(body);
            }

            @Override
            public void onFailure(String message) {
                if (!isAdded()) return;
                loading.setVisibility(View.GONE);
                grid.setVisibility(View.GONE);
                showStatus(getString(R.string.kiosk_recommended_error, message));
            }
        });
    }

    private void render(JSONObject body) {
        loading.setVisibility(View.GONE);
        items.clear();
        JSONArray loop = body.optJSONArray("items");
        if (loop != null) {
            for (int i = 0; i < loop.length(); i++) {
                JSONObject o = loop.optJSONObject(i);
                if (o == null) continue;
                Rec r = new Rec();
                r.album = o.optString("album");
                r.artist = o.optString("artist");
                r.cover = o.optString("cover");
                r.source = o.optString("source");
                r.playKind = o.optString("play_kind");
                r.playId = o.optString("play_id");
                r.albumKey = o.optString("album_key");
                items.add(r);
            }
        }

        if (!items.isEmpty()) {
            status.setVisibility(View.GONE);
            grid.setVisibility(View.VISIBLE);
            adapter.notifyDataSetChanged();
            return;
        }

        // No cards: explain why, mirroring the Qt kiosk's recEmptyText.
        grid.setVisibility(View.GONE);
        String state = body.optString("state", "empty");
        switch (state) {
            case "disabled":
                showStatus(getString(R.string.kiosk_recommended_empty_disabled));
                break;
            case "few_plays":
                showStatus(getString(R.string.kiosk_recommended_empty_few_plays,
                        body.optInt("plays"), body.optInt("needed")));
                break;
            case "never_run":
                showStatus(getString(R.string.kiosk_recommended_empty_never_run));
                break;
            default:
                showStatus(getString(R.string.kiosk_recommended_empty));
                break;
        }
    }

    private void showStatus(String text) {
        status.setText(text);
        status.setVisibility(View.VISIBLE);
    }

    private void runRecommend() {
        refresh.setEnabled(false);
        Toast.makeText(host(), R.string.kiosk_recommended_running, Toast.LENGTH_SHORT).show();
        ApplianceHttpClient.recommendRun(new ApplianceHttpClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject body) {
                if (!isAdded()) return;
                refresh.setEnabled(true);
                load();
            }

            @Override
            public void onFailure(String message) {
                if (!isAdded()) return;
                refresh.setEnabled(true);
                Toast.makeText(host(),
                        getString(R.string.kiosk_recommended_error, message), Toast.LENGTH_LONG).show();
            }
        });
    }

    // --- Playback + actions ---------------------------------------------------------------------

    /** Opens the bespoke album page for a local album; plays a streaming album straight away. */
    private void onCardTap(Rec r) {
        if (r.isLocal()) {
            Uri cover = TextUtils.isEmpty(r.cover) ? null : coverUri(r);
            shell().pushAlbumDetail(r.playId, r.album, r.artist, cover);
        } else {
            playStreaming(r);
        }
    }

    private void play(Rec r) {
        if (r.isLocal()) {
            playLocal(r);
        } else {
            playStreaming(r);
        }
    }

    /** Local album: {@code playlistcontrol cmd:load album_id:<id>}, like {@code AlbumPageFragment}. */
    private void playLocal(Rec r) {
        ISqueezeService s = service();
        if (s == null || TextUtils.isEmpty(r.playId)) return;
        Action.JsonAction a = new Action.JsonAction();
        a.cmd("playlistcontrol");
        a.param("cmd", "load");
        a.param("album_id", r.playId);
        s.action(a);
        Toast.makeText(host(), R.string.kiosk_recommended_playing, Toast.LENGTH_SHORT).show();
    }

    /** Streaming album: forged {@code playlist play <url> <title>}, mirroring the Qt kiosk's recPlay. */
    private void playStreaming(Rec r) {
        ISqueezeService s = service();
        if (s == null || TextUtils.isEmpty(r.playId)) return;
        Action.JsonAction json = new Action.JsonAction();
        json.cmd("playlist", "play", r.playId, r.album);
        // Forged actions must carry a (possibly empty) players array: Action.isPlayerSpecific() reads
        // players.length with no null guard (see SourceTilesFragment.browseAction).
        json.players = new String[0];
        s.action(json);
        Toast.makeText(host(), R.string.kiosk_recommended_playing, Toast.LENGTH_SHORT).show();
    }

    /** Confirms, then blocks the artist on the appliance and drops its cards from the list. */
    private void confirmBlock(Rec r) {
        new MaterialAlertDialogBuilder(host())
                .setTitle(R.string.kiosk_recommended_block)
                .setMessage(getString(R.string.kiosk_recommended_block_confirm, r.artist))
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.kiosk_recommended_block, (d, w) -> blockArtist(r))
                .show();
    }

    private void blockArtist(Rec r) {
        ApplianceHttpClient.recommendBlockArtist(r.artist, r.albumKey,
                new ApplianceHttpClient.JsonCallback() {
                    @Override
                    public void onSuccess(JSONObject body) {
                        if (!isAdded()) return;
                        load();
                    }

                    @Override
                    public void onFailure(String message) {
                        if (!isAdded()) return;
                        Toast.makeText(host(),
                                getString(R.string.kiosk_recommended_error, message),
                                Toast.LENGTH_LONG).show();
                    }
                });
    }

    /** Resolves a row's {@code cover} (a local artwork id or a streaming/plugin URL) to a load URL. */
    private Uri coverUri(Rec r) {
        String prefix = service() != null ? service().getUrlPrefix() : "";
        return Util.getImageUrl(prefix, r.cover);
    }

    // --- Grid -----------------------------------------------------------------------------------

    private final class RecAdapter extends RecyclerView.Adapter<RecAdapter.RecHolder> {

        @NonNull
        @Override
        public RecHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            View view = LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.kiosk_recommended_card, parent, false);
            return new RecHolder(view);
        }

        @Override
        public void onBindViewHolder(@NonNull RecHolder holder, int position) {
            holder.bind(items.get(position));
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        final class RecHolder extends RecyclerView.ViewHolder {
            final ImageView cover;
            final ImageView playBtn;
            final ImageButton blockBtn;
            final TextView title;
            final TextView artist;

            RecHolder(@NonNull View itemView) {
                super(itemView);
                cover = itemView.findViewById(R.id.rec_cover);
                playBtn = itemView.findViewById(R.id.rec_play);
                blockBtn = itemView.findViewById(R.id.rec_block);
                title = itemView.findViewById(R.id.rec_title);
                artist = itemView.findViewById(R.id.rec_artist);
            }

            void bind(Rec r) {
                title.setText(r.album);
                artist.setText(r.artist);
                if (TextUtils.isEmpty(r.cover)) {
                    cover.setImageResource(R.drawable.ml_albums);
                } else {
                    ImageFetcher.getInstance(host()).loadImage(coverUri(r), cover);
                }
                itemView.setOnClickListener(x -> onCardTap(r));
                playBtn.setOnClickListener(x -> play(r));
                blockBtn.setOnClickListener(x -> confirmBlock(r));
            }
        }
    }
}
