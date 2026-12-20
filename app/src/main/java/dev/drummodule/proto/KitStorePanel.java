package dev.drummodule.proto;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Kits > Store: the catalogue in KitCatalog, with a download & install button
 * per kit, live progress, and the installed state. Downloads run side by side
 * and carry on in the background (KitDownloads); the cards just show them.
 */
final class KitStorePanel {
    interface Host {
        File kitsDir();
        String loadedKitPath();
        void kitsChanged();
        void loadAndPlay(File sfz);
        void status(String message);
    }

    private final Context ctx;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, Card> cards = new HashMap<>();
    private LinearLayout root;

    private String error; // last error before a download started, shown on the card of errorKit
    private String errorKit;
    private final Map<String, KitDownloads.State> reported = new HashMap<>();
    private final KitDownloads.Listener listener = this::onDownload;

    KitStorePanel(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
        KitDownloads.addListener(listener);
    }

    private void onDownload(KitDownloads.Task t) {
        if (t.shelf != KitDownloads.Shelf.KITS) return;
        Card card = cards.get(t.kit.id);
        if (card == null) return;
        File dir = host.kitsDir();
        if (dir == null || !t.dir.equals(dir)) return;
        if (t.active()) {
            // Progress ticks only move the meter; rebuilding the buttons each
            // time would swallow a tap on Cancel.
            if (reported.put(t.kit.id, t.state) == t.state && card.shownBusy) card.progress(t);
            else card.render();
            return;
        }
        // Report how it ended once (not again on every later refresh).
        if (reported.put(t.kit.id, t.state) == t.state) return;
        if (t.state == KitDownloads.State.FAILED) {
            host.status("Install of " + t.kit.name + " failed: " + t.error);
        } else if (t.state == KitDownloads.State.CANCELLED) {
            host.status("Stopped " + t.kit.name + ". Tap Download again to resume.");
        } else if (t.state == KitDownloads.State.DONE) {
            host.status("Installed " + t.kit.name + " (Kits > Installed)");
        }
        refresh();
        host.kitsChanged();
    }

    /** Applies recipe updates to kits installed by an older build (no download). */
    void upgradeInstalled() {
        File dir = host.kitsDir();
        if (dir == null) return;
        worker.execute(() -> {
            List<String> updated = KitInstaller.upgradeInstalled(dir);
            if (updated.isEmpty()) return;
            ui.post(() -> {
                host.status("Updated note layout of installed kits: " + String.join(", ", updated));
                refresh();
                host.kitsChanged();
            });
        });
    }

    View view() {
        root = Skin.column(ctx, 10);
        root.addView(Skin.hint(ctx, "Free SFZ kits. Use Wi-Fi for the big ones."));
        for (KitCatalog.Kit k : KitCatalog.KITS) {
            Card c = new Card(k);
            cards.put(k.id, c);
            root.addView(c.view);
        }
        TextView more = Skin.hint(ctx, "Tap Source for each kit's full licence terms.");
        android.graphics.drawable.GradientDrawable dash = Skin.rounded(0, Skin.DASH, 1, 8);
        dash.setStroke(Math.max(1, Skin.dp(1)), Skin.DASH, Skin.dpf(4), Skin.dpf(3));
        more.setBackground(dash);
        more.setPadding(Skin.dp(14), Skin.dp(14), Skin.dp(14), Skin.dp(14));
        root.addView(more);
        refresh();
        return root;
    }

    /** Re-reads installed state from disk (after an import, a rescan, or a tab switch). */
    void refresh() {
        for (Card c : cards.values()) c.render();
    }

    /** The screen is going away. Downloads keep running (and finish in the background). */
    void shutdown() {
        KitDownloads.removeListener(listener);
        worker.shutdown();
    }

    // ------------------------------------------------------------------ actions

    private void startInstall(KitCatalog.Kit k) {
        File dir = host.kitsDir();
        if (dir == null) {
            host.status("Kit storage isn't available.");
            return;
        }
        if (KitDownloads.isActive(dir, k)) return;
        long spare = KitInstaller.spareBytes(dir, k) - KitDownloads.reservedBytes(dir, k);
        if (spare < 0) {
            showError(k, "Not enough space: needs about " + mb(k.downloadBytes + k.installBytes)
                    + " to install, " + mb(dir.getUsableSpace()) + " free.");
            return;
        }
        ConnectivityManager cm = (ConnectivityManager) ctx.getSystemService(Context.CONNECTIVITY_SERVICE);
        boolean metered = cm != null && cm.isActiveNetworkMetered();
        if (metered && k.displayBytes() > (50L << 20)) {
            new AlertDialog.Builder(ctx)
                    .setTitle("Download on mobile data?")
                    .setMessage(k.name + " is " + sizeText(k) + ". You're on a metered connection.")
                    .setPositiveButton("Download", (d, w) -> run(k, dir))
                    .setNegativeButton("Cancel", null)
                    .show();
            return;
        }
        run(k, dir);
    }

    private void run(KitCatalog.Kit k, File dir) {
        error = null;
        errorKit = null;
        KitDownloads.clear(dir, k);
        reported.remove(k.id);
        KitDownloads.start(ctx, k, dir, KitDownloads.Shelf.KITS);
        cards.get(k.id).render();
    }

    private void cancel(KitCatalog.Kit k) {
        KitDownloads.Task t = KitDownloads.get(host.kitsDir(), k);
        if (t != null && t.active()) KitDownloads.cancel(ctx, t);
    }

    private void remove(KitCatalog.Kit k) {
        File dir = host.kitsDir();
        if (dir == null) return;
        String loaded = host.loadedKitPath();
        File inst = KitInstaller.installDir(dir, k);
        if (loaded != null && loaded.startsWith(inst.getAbsolutePath() + File.separator)) {
            showError(k, "This kit is loaded. Load another kit first.");
            return;
        }
        new AlertDialog.Builder(ctx)
                .setTitle("Remove " + k.name + "?")
                .setMessage("Deletes every kit in this download and its samples. You can download it again.")
                .setPositiveButton("Remove", (d, w) -> {
                    worker.execute(() -> {
                        KitInstaller.uninstall(dir, k);
                        ui.post(() -> {
                            host.status("Removed " + k.name);
                            refresh();
                            host.kitsChanged();
                        });
                    });
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    /** Puts kits taken off the list with "Remove this one" back (their samples were kept). */
    private void restore(KitCatalog.Kit k) {
        File dir = host.kitsDir();
        if (dir == null) return;
        try {
            KitInstaller.writeManifest(k, KitInstaller.installDir(dir, k));
            host.status("Restored all " + k.name + " kits");
        } catch (java.io.IOException e) {
            host.status("Couldn't restore: " + e.getMessage());
        }
        refresh();
        host.kitsChanged();
    }

    private void load(KitCatalog.Kit k) {
        File dir = host.kitsDir();
        if (dir == null) return;
        File sfz = new File(KitInstaller.installDir(dir, k), k.entries.get(0).path);
        host.loadAndPlay(sfz);
    }

    private void showError(KitCatalog.Kit k, String msg) {
        error = msg;
        errorKit = k.id;
        cards.get(k.id).render();
    }

    private void openSource(KitCatalog.Kit k) {
        try {
            ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(k.homepage)));
        } catch (Exception e) {
            host.status("No browser to open " + k.homepage);
        }
    }

    // ------------------------------------------------------------------ card

    private final class Card {
        final KitCatalog.Kit kit;
        final LinearLayout view;
        final LinearLayout progressRow;
        final Skin.Meter meter;
        final TextView stage;
        final TextView errorText;
        final LinearLayout actions, extra;
        boolean shownBusy;

        Card(KitCatalog.Kit k) {
            kit = k;
            view = Skin.card(ctx);

            LinearLayout head = Skin.row(ctx, 8);
            TextView name = Skin.heading(ctx, k.name, 16);
            head.addView(name, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            head.addView(Skin.text(ctx, "SFZ · " + sizeText(k), 11, Skin.regular, Skin.MUTED));
            view.addView(head);

            TextView desc = Skin.text(ctx, k.desc, 13, Skin.regular, Skin.BODY2);
            desc.setLineSpacing(0, 1.2f);
            view.addView(desc);
            if (!k.hatLabel().isEmpty())
                view.addView(Skin.text(ctx, k.hatLabel(), 13, Skin.semi, Skin.INK));
            view.addView(Skin.hint(ctx, k.source + " · " + k.author + " · " + k.licence));

            progressRow = Skin.row(ctx, 10);
            meter = new Skin.Meter(ctx);
            meter.setContentDescription("Install progress");
            progressRow.addView(meter, new LinearLayout.LayoutParams(0, Skin.dp(8), 1));
            stage = Skin.text(ctx, "", 12, Skin.regular, Skin.INK);
            stage.setGravity(android.view.Gravity.END);
            progressRow.addView(stage, new LinearLayout.LayoutParams(Skin.dp(150), ViewGroup.LayoutParams.WRAP_CONTENT));
            view.addView(progressRow);

            errorText = Skin.text(ctx, "", 12, Skin.regular, Skin.SIGNAL);
            view.addView(errorText);

            actions = Skin.row(ctx, 8);
            view.addView(actions);
            extra = Skin.row(ctx, 8);
            view.addView(extra);
        }

        void render() {
            File dir = host.kitsDir();
            boolean installed = dir != null && KitInstaller.isInstalled(dir, kit);
            KitDownloads.Task task = KitDownloads.get(dir, kit);
            boolean busy = task != null && task.active();
            long partial = dir == null ? 0 : KitInstaller.partFile(dir, kit).length();

            shownBusy = busy;
            progressRow.setVisibility(busy ? View.VISIBLE : View.GONE);
            if (busy) progress(task);
            String err = kit.id.equals(errorKit) ? error : null;
            if (err == null && task != null && task.state == KitDownloads.State.FAILED && !installed) err = task.error;
            errorText.setVisibility(err != null ? View.VISIBLE : View.GONE);
            if (err != null) errorText.setText(err);

            actions.removeAllViews();
            extra.removeAllViews();
            if (busy) {
                actions.addView(Skin.outline(button("Cancel", v -> cancel(kit))), wrap());
            } else if (installed) {
                String loaded = host.loadedKitPath();
                boolean isLoaded = loaded != null && dir != null
                        && loaded.startsWith(KitInstaller.installDir(dir, kit).getAbsolutePath() + File.separator);
                Button load = Skin.outline(button(isLoaded ? "Loaded" : "Installed · Load", v -> load(kit)));
                actions.addView(load, wrap());
                int hidden = kit.entries.size() - KitInstaller.listedCount(dir, kit);
                if (hidden > 0) {
                    extra.addView(Skin.secondary(button("Bring back " + hidden + " removed kit" + (hidden > 1 ? "s" : ""),
                            v -> restore(kit))), wrap());
                }
                actions.addView(Skin.secondary(button("Remove", v -> remove(kit))), wrap());
            } else {
                String label = partial > 0 && kit.downloadBytes > 0
                        ? "Resume · " + mb(partial) + " of " + mb(kit.downloadBytes)
                        : "Download & install";
                actions.addView(Skin.primary(button(label, v -> startInstall(kit))), wrap());
            }
            TextView src = Skin.text(ctx, "Source ›", 13, Skin.semi, Skin.INK);
            src.setMinHeight(Skin.dp(40));
            src.setGravity(android.view.Gravity.CENTER_VERTICAL);
            src.setPadding(Skin.dp(6), 0, Skin.dp(6), 0);
            src.setOnClickListener(v -> openSource(kit));
            actions.addView(src, wrap());
            extra.setVisibility(extra.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }

        void progress(KitDownloads.Task t) {
            stage.setText(t.stageText());
            meter.set(t.fraction());
        }
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setOnClickListener(l);
        return b;
    }

    private static LinearLayout.LayoutParams wrap() {
        return new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
    }

    static String sizeText(KitCatalog.Kit k) {
        if (k.downloadBytes > 0) return mb(k.downloadBytes);
        return "about " + mb(k.installBytes);
    }

    static String mb(long bytes) {
        double m = bytes / (1024.0 * 1024.0);
        if (m >= 1024) return String.format(Locale.ROOT, "%.1f GB", m / 1024.0);
        return String.format(Locale.ROOT, "%d MB", Math.round(m));
    }
}
