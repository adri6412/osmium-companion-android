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

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.net.Uri;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.Nullable;
import androidx.annotation.StringRes;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.tabs.TabLayout;

import org.json.JSONObject;

import com.osmium.sound.companion.HiFiMediaPlayer;
import com.osmium.sound.companion.NowPlayingFragment;
import com.osmium.sound.companion.Preferences;
import com.osmium.sound.companion.R;
import com.osmium.sound.companion.SettingsActivity;
import com.osmium.sound.companion.appliance.ApplianceHttpClient;
import com.osmium.sound.companion.framework.BaseActivity;
import com.osmium.sound.companion.itemlist.CurrentPlaylistActivity;
import com.osmium.sound.companion.itemlist.HomeMenuFragment;
import com.osmium.sound.companion.itemlist.JiveItemListFragment;
import com.osmium.sound.companion.itemlist.ServerItemsFragment;
import com.osmium.sound.companion.model.Action;
import com.osmium.sound.companion.model.JiveItem;

/**
 * The app's kiosk-style shell: a header bar with a power button, a tab bar (Music / Discover /
 * Settings), the active section in the middle, and a persistent mini player at the bottom (the
 * {@code now_playing_fragment} in {@link R.layout#activity_main_kiosk}, which expands into the full
 * Now Playing on tap). It mirrors native-ui-qt's MainScreen + Browser + MiniPlayer.
 *
 * <p>The Music tab is the source grid ({@link SourceTilesFragment}): the local library (which opens
 * the nine library categories in {@link HomeTilesFragment} one level down), Radio, and the streaming
 * services the server exposes, mirroring the Qt kiosk after it folded the old Apps tab into Music.
 * Drilling into a source pushes a {@link JiveItemListFragment} into the same container
 * ({@link #pushBrowse}), with a breadcrumb strip replacing the old per-level toolbars. Discover
 * ({@link DiscoverFragment}) mirrors the Qt kiosk's Discover tab. Settings opens the existing settings
 * screens.
 *
 * <p>The header power button (shown only when paired to an Osmium appliance) offers Reboot / Shutdown
 * through the appliance {@code /api/system/*} routes, the same ones {@code SystemAdminActivity} uses.
 */
public class MainActivity extends BaseActivity implements JiveItemNavigator {

    private static final int TAB_MUSIC = 0;
    private static final int TAB_DISCOVER = 1;
    private static final int TAB_SETTINGS = 2;

    private TabLayout tabs;
    private HorizontalScrollView breadcrumbScroll;
    private LinearLayout breadcrumb;
    /** Gold search shortcut, shown only while the Music section is active. */
    private FloatingActionButton searchFab;
    /** Reboot/shutdown shortcut, shown only when paired to an Osmium appliance. */
    private ImageButton powerButton;
    /** The last music-section tab (Music or Discover) the user chose; Settings never becomes it. */
    private int activeTab = TAB_MUSIC;
    /** Guards programmatic tab selection so it does not re-trigger a launch. */
    private boolean switchingTab;

    /**
     * Android 13+ keeps notifications off until the user grants POST_NOTIFICATIONS.
     * Without it the download-complete and media-playback notifications are
     * silently dropped; DownloadStatusReceiver already checks the grant before
     * posting, so a denial degrades gracefully.
     */
    private final ActivityResultLauncher<String> notificationPermissionLauncher =
            registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {});

    /**
     * Brings the kiosk shell to the front, reusing the running instance. This is the app's home: the
     * connect flow and every "go home" action land here. The old server-menu home activity it
     * replaced has been removed; node browse now runs inside this shell through
     * {@link com.osmium.sound.companion.itemlist.HomeMenuFragment}.
     */
    public static void show(Context context) {
        Intent intent = new Intent(context, MainActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (!(context instanceof Activity)) {
            intent = intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        context.startActivity(intent);
    }

    private void maybeRequestNotificationPermission() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return;
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS);
        }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main_kiosk);

        maybeRequestNotificationPermission();

        breadcrumbScroll = findViewById(R.id.kiosk_breadcrumb_scroll);
        breadcrumb = findViewById(R.id.kiosk_breadcrumb);

        powerButton = findViewById(R.id.kiosk_power_button);
        powerButton.setOnClickListener(v -> showPowerMenu());
        updatePowerButton();

        tabs = findViewById(R.id.kiosk_tabs);
        tabs.addTab(tabs.newTab().setIcon(R.drawable.library_music).setText(R.string.kiosk_tab_music));
        tabs.addTab(tabs.newTab().setIcon(R.drawable.compass).setText(R.string.kiosk_tab_discover));
        tabs.addTab(tabs.newTab().setIcon(R.drawable.settings).setText(R.string.kiosk_tab_settings));

        tabs.addOnTabSelectedListener(new TabLayout.OnTabSelectedListener() {
            @Override
            public void onTabSelected(TabLayout.Tab tab) {
                if (switchingTab) return;
                onTab(tab.getPosition());
            }

            @Override
            public void onTabUnselected(TabLayout.Tab tab) {
            }

            @Override
            public void onTabReselected(TabLayout.Tab tab) {
                // Re-tapping the active section returns it to its root; Settings only launches.
                if (!switchingTab && tab.getPosition() != TAB_SETTINGS) showTabRoot(tab.getPosition());
            }
        });

        searchFab = findViewById(R.id.kiosk_search_fab);
        searchFab.setOnClickListener(v -> launchSearch());

        getSupportFragmentManager().addOnBackStackChangedListener(this::rebuildBreadcrumb);

        if (savedInstanceState == null) showMusic();
        rebuildBreadcrumb();
        updateSearchFab();
    }

    /** The search FAB belongs to the Music section only; Discover and Settings hide it. */
    private void updateSearchFab() {
        if (searchFab != null) searchFab.setVisibility(activeTab == TAB_MUSIC ? View.VISIBLE : View.GONE);
    }

    /**
     * Opens search through the persistent mini player, which already resolves the server's
     * global / My-Music search item (the same one the classic top-bar magnifier uses).
     */
    private void launchSearch() {
        Fragment miniPlayer = getSupportFragmentManager().findFragmentById(R.id.now_playing_fragment);
        if (miniPlayer instanceof NowPlayingFragment np && np.launchTopBarSearch()) return;
        Toast.makeText(this, R.string.kiosk_search, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onResume() {
        super.onResume();
        // Coming back from the launched Settings screen: the shell rests on the Music home.
        if (tabs != null && tabs.getSelectedTabPosition() == TAB_SETTINGS) {
            activeTab = TAB_MUSIC;
            selectMusicTab();
            showMusic();
        }
        updateSearchFab();
        updatePowerButton();
    }

    private void onTab(int position) {
        switch (position) {
            case TAB_MUSIC, TAB_DISCOVER -> {
                activeTab = position;
                showTabRoot(position);
                updateSearchFab();
            }
            case TAB_SETTINGS -> startActivity(new Intent(this, SettingsActivity.class));
        }
    }

    /** Shows the root of a music-section tab, dropping any pushed levels. */
    private void showTabRoot(int tab) {
        switch (tab) {
            case TAB_DISCOVER -> showDiscover();
            default -> showMusic();
        }
    }

    /** Resets the Music tab to its source grid, dropping any pushed browse levels. */
    private void showMusic() {
        resetBackStack();
        getSupportFragmentManager().beginTransaction()
                .replace(R.id.kiosk_content, new SourceTilesFragment())
                .commit();
    }

    /** Resets the Discover tab to its root, dropping any pushed levels. */
    private void showDiscover() {
        resetBackStack();
        getSupportFragmentManager().beginTransaction()
                .replace(R.id.kiosk_content, new DiscoverFragment())
                .commit();
    }

    /** Opens the nine library categories one level below the Music source grid. */
    public void openLibraryHome() {
        pushContent(new HomeTilesFragment(), getString(R.string.kiosk_source_library));
    }

    /** Opens the Radio listing (a source tile in the Music tab), filled from the LMS {@code radios}. */
    public void openRadios() {
        pushContent(ServerItemsFragment.newInstance("radios", getString(R.string.kiosk_tab_radio)),
                getString(R.string.kiosk_tab_radio));
    }

    /** Opens the Recommended listing (a source tile in the Music tab), served by the appliance API. */
    public void openRecommended() {
        pushContent(new RecommendedFragment(), getString(R.string.kiosk_tile_recommended));
    }

    /** Pushes a fragment into the content container with the breadcrumb animation (mirrors pushBrowse). */
    private void pushContent(Fragment fragment, String title) {
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.kiosk_page_enter, R.anim.kiosk_page_exit,
                        R.anim.kiosk_page_enter, R.anim.kiosk_page_exit)
                .replace(R.id.kiosk_content, fragment)
                .addToBackStack(title)
                .commit();
    }

    // --- Appliance power button ------------------------------------------------------------------

    /** Shows the power button only when paired to an Osmium appliance (same gate as the Now Playing menu). */
    private void updatePowerButton() {
        if (powerButton == null) return;
        Preferences prefs = HiFiMediaPlayer.getPreferences();
        String token = prefs.getAppliancePairToken();
        boolean paired = prefs.isOsmiumAppliance() && token != null && !token.isEmpty();
        powerButton.setVisibility(paired ? View.VISIBLE : View.GONE);
    }

    /** Reboot / Shutdown chooser, each confirmed before the appliance call. */
    private void showPowerMenu() {
        CharSequence[] options = {
                getString(R.string.settings_reboot_button),
                getString(R.string.settings_shutdown_button)};
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.kiosk_power_title)
                .setItems(options, (dialog, which) -> {
                    if (which == 0) confirmReboot();
                    else confirmShutdown();
                })
                .show();
    }

    private void confirmReboot() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.settings_reboot_button)
                .setMessage(R.string.settings_reboot_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_reboot_button,
                        (d, w) -> postSystem("/api/system/reboot", R.string.appliance_rebooting))
                .show();
    }

    private void confirmShutdown() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.appliance_shutdown_title)
                .setMessage(R.string.settings_shutdown_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.settings_shutdown_button,
                        (d, w) -> postSystem("/api/system/shutdown", R.string.appliance_shutdown_started))
                .show();
    }

    /** Posts an appliance system command and reports the result; callbacks arrive on the main thread. */
    private void postSystem(String path, @StringRes int successMessage) {
        ApplianceHttpClient.postJson(path, null, new ApplianceHttpClient.JsonCallback() {
            @Override
            public void onSuccess(JSONObject body) {
                if (isFinishing() || isDestroyed()) return;
                String message = body.optString("message", "");
                if (message.isEmpty()) message = getString(successMessage);
                Toast.makeText(MainActivity.this, message, Toast.LENGTH_LONG).show();
            }

            @Override
            public void onFailure(String message) {
                if (isFinishing() || isDestroyed()) return;
                Toast.makeText(MainActivity.this,
                        getString(R.string.settings_system_admin_failed) + ": " + message,
                        Toast.LENGTH_LONG).show();
            }
        });
    }

    private void resetBackStack() {
        FragmentManager fm = getSupportFragmentManager();
        if (fm.getBackStackEntryCount() > 0) {
            fm.popBackStack(fm.getBackStackEntryAt(0).getId(), FragmentManager.POP_BACK_STACK_INCLUSIVE);
        }
    }

    private void selectMusicTab() {
        switchingTab = true;
        TabLayout.Tab music = tabs.getTabAt(TAB_MUSIC);
        if (music != null) music.select();
        switchingTab = false;
    }

    // --- JiveItemNavigator -----------------------------------------------------------------------

    @Override
    public void pushBrowse(JiveItem parent, @Nullable Action action) {
        JiveItemListFragment fragment = JiveItemListFragment.newInstance(parent, action);
        String title = (parent != null && parent.getName() != null) ? parent.getName() : "";
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.kiosk_page_enter, R.anim.kiosk_page_exit,
                        R.anim.kiosk_page_enter, R.anim.kiosk_page_exit)
                .replace(R.id.kiosk_content, fragment)
                .addToBackStack(title)
                .commit();
    }

    @Override
    public void pushHomeMenu(JiveItem node) {
        HomeMenuFragment fragment = HomeMenuFragment.newInstance(node);
        String title = (node != null && node.getName() != null) ? node.getName() : "";
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.kiosk_page_enter, R.anim.kiosk_page_exit,
                        R.anim.kiosk_page_enter, R.anim.kiosk_page_exit)
                .replace(R.id.kiosk_content, fragment)
                .addToBackStack(title)
                .commit();
    }

    @Override
    public void pushAlbum(JiveItem album) {
        AlbumPageFragment fragment = AlbumPageFragment.newInstance(album);
        String title = (album != null && album.getName() != null) ? album.getName() : "";
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.kiosk_page_enter, R.anim.kiosk_page_exit,
                        R.anim.kiosk_page_enter, R.anim.kiosk_page_exit)
                .replace(R.id.kiosk_content, fragment)
                .addToBackStack(title)
                .commit();
    }

    /** Opens the bespoke album page from explicit fields (used by the Recommended screen). */
    public void pushAlbumDetail(String albumId, String title, String artist, @Nullable Uri cover) {
        AlbumPageFragment fragment = AlbumPageFragment.newInstance(albumId, title, artist, cover);
        getSupportFragmentManager().beginTransaction()
                .setCustomAnimations(R.anim.kiosk_page_enter, R.anim.kiosk_page_exit,
                        R.anim.kiosk_page_enter, R.anim.kiosk_page_exit)
                .replace(R.id.kiosk_content, fragment)
                .addToBackStack(title != null ? title : "")
                .commit();
    }

    // --- Breadcrumb ------------------------------------------------------------------------------

    private void rebuildBreadcrumb() {
        if (breadcrumb == null) return;
        FragmentManager fm = getSupportFragmentManager();
        int levels = fm.getBackStackEntryCount();
        breadcrumb.removeAllViews();

        if (levels == 0) {
            breadcrumbScroll.setVisibility(View.GONE);
            return;
        }
        breadcrumbScroll.setVisibility(View.VISIBLE);

        // The active tab's root is always the first crumb; tapping it drops every pushed level.
        int rootLabel = switch (activeTab) {
            case TAB_DISCOVER -> R.string.kiosk_tab_discover;
            default -> R.string.kiosk_tab_music;
        };
        addCrumb(getString(rootLabel), false, v -> showTabRoot(activeTab));
        for (int i = 0; i < levels; i++) {
            final FragmentManager.BackStackEntry entry = fm.getBackStackEntryAt(i);
            addSeparator();
            addCrumb(String.valueOf(entry.getName()), i == levels - 1,
                    v -> fm.popBackStack(entry.getId(), 0));
        }
        breadcrumbScroll.post(() -> breadcrumbScroll.fullScroll(View.FOCUS_RIGHT));
    }

    private void addCrumb(CharSequence label, boolean current, View.OnClickListener onClick) {
        TextView view = new TextView(this);
        view.setText(label);
        view.setMaxLines(1);
        view.setTextColor(getColor(current ? R.color.osmium_gold : R.color.osmium_silver));
        view.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        view.setPadding(dp(4), dp(2), dp(4), dp(2));
        view.setGravity(Gravity.CENTER_VERTICAL);
        if (!current) {
            TypedValue outValue = new TypedValue();
            getTheme().resolveAttribute(android.R.attr.selectableItemBackground, outValue, true);
            view.setBackgroundResource(outValue.resourceId);
            view.setOnClickListener(onClick);
        }
        breadcrumb.addView(view);
    }

    private void addSeparator() {
        TextView sep = new TextView(this);
        sep.setText("›");
        sep.setTextColor(getColor(R.color.osmium_silver));
        sep.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
        sep.setPadding(dp(2), dp(2), dp(2), dp(2));
        breadcrumb.addView(sep);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    // --- Navigation after an action (nextWindow), ported from JiveItemListActivity ---------------

    @Override
    public void action(JiveItem item, Action action, int alreadyPopped) {
        if (getService() == null) return;
        if (action != null) getService().action(item, action);

        Action.JsonAction jAction = (action != null && action.action != null) ? action.action : null;
        Action.NextWindow nextWindow = (jAction != null ? jAction.nextWindow : item.nextWindow);
        navigateNextWindow(nextWindow, alreadyPopped);
    }

    @Override
    public void action(JiveItem item, Action.JsonAction action, int alreadyPopped) {
        if (getService() == null) return;
        getService().action(action);
        navigateNextWindow(action.nextWindow, alreadyPopped);
    }

    private void navigateNextWindow(Action.NextWindow nextWindow, int alreadyPopped) {
        while (alreadyPopped > 0 && nextWindow != null) {
            nextWindow = popNextWindow(nextWindow);
            alreadyPopped--;
        }
        if (nextWindow == null) return;

        FragmentManager fm = getSupportFragmentManager();
        switch (nextWindow.nextWindow) {
            case nowPlaying -> {
                // Always available via the mini player; nothing to navigate.
            }
            case playlist -> CurrentPlaylistActivity.show(this);
            case home -> showTabRoot(activeTab);
            case parent, parentNoRefresh, windowId -> fm.popBackStack();
            case grandparent -> {
                fm.popBackStack();
                fm.popBackStack();
            }
            case refresh, refreshOrigin -> refreshCurrentBrowse();
        }
    }

    private Action.NextWindow popNextWindow(Action.NextWindow nextWindow) {
        return switch (nextWindow.nextWindow) {
            case parent, parentNoRefresh -> null;
            case grandparent -> new Action.NextWindow(Action.NextWindowEnum.parentNoRefresh);
            case refreshOrigin -> new Action.NextWindow(Action.NextWindowEnum.refresh);
            default -> nextWindow;
        };
    }

    private void refreshCurrentBrowse() {
        Fragment current = getSupportFragmentManager().findFragmentById(R.id.kiosk_content);
        if (current instanceof JiveItemListFragment browse) {
            browse.clearAndReOrderItems();
        }
    }
}
