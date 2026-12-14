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
 * per kit, live progress, and the installed state. One install runs at a time.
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

    private KitCatalog.Kit busyKit;
    private KitInstaller busyInstaller;
    private String error; // last error, shown on the card of errorKit
    private String errorKit;

    KitStorePanel(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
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
        root.addView(Skin.hint(ctx, "Free kits you can download and install in one tap. Big kits are hundreds of MB: use Wi-Fi."));
        for (KitCatalog.Kit k : KitCatalog.KITS) {
            Card c = new Card(k);
            cards.put(k.id, c);
            root.addView(c.view);
        }
        TextView more = Skin.hint(ctx, "More sources get added as we find them. Each card shows the kit's licence; "
                + "tap Source for the full terms from the author.");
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

    void shutdown() {
        if (busyInstaller != null) busyInstaller.cancel();
        worker.shutdown();
    }

    // ------------------------------------------------------------------ actions

    private void startInstall(KitCatalog.Kit k) {
        if (busyKit != null) return;
        File dir = host.kitsDir();
        if (dir == null) {
            host.status("Kit storage isn't available.");
            return;
        }
        long spare = KitInstaller.spareBytes(dir, k);
        if (spare < 0) {
            showError(k, "Not enough free space: this kit needs about " + mb(k.downloadBytes + k.installBytes)
                    + " while it installs (download plus unpacked), and the phone has "
                    + mb(dir.getUsableSpace()) + " free.");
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
        busyKit = k;
        error = null;
        errorKit = null;
        KitInstaller inst = new KitInstaller(dir);
        busyInstaller = inst;
        Card card = cards.get(k.id);
        card.render();
        card.progress(KitInstaller.Stage.DOWNLOADING, KitInstaller.partFile(dir, k).length(), k.downloadBytes);
        worker.execute(() -> {
            String err = null;
            boolean cancelled = false;
            try {
                inst.install(k, (stage, done, total) -> ui.post(() -> card.progress(stage, done, total)));
            } catch (KitInstaller.CancelledException e) {
                cancelled = true;
            } catch (Exception e) {
                err = e.getMessage() != null ? e.getMessage() : e.toString();
            }
            final String fErr = err;
            final boolean fCancelled = cancelled;
            ui.post(() -> {
                busyKit = null;
                busyInstaller = null;
                if (fErr != null) {
                    error = fErr;
                    errorKit = k.id;
                    host.status("Install of " + k.name + " failed: " + fErr);
                } else if (fCancelled) {
                    host.status("Stopped " + k.name + ". Tap Download again to resume.");
                } else {
                    host.status("Installed " + k.name + ". It's in Kits > Installed.");
                }
                refresh();
                host.kitsChanged();
            });
        });
    }

    private void cancel() {
        if (busyInstaller != null) busyInstaller.cancel();
    }

    private void remove(KitCatalog.Kit k) {
        File dir = host.kitsDir();
        if (dir == null) return;
        String loaded = host.loadedKitPath();
        File inst = KitInstaller.installDir(dir, k);
        if (loaded != null && loaded.startsWith(inst.getAbsolutePath() + File.separator)) {
            showError(k, "This kit is loaded. Load another kit first, then remove it.");
            return;
        }
        new AlertDialog.Builder(ctx)
                .setTitle("Remove " + k.name + "?")
                .setMessage("Deletes the whole download, every kit in it, and its samples. You can download it again later.")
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
            boolean busy = busyKit == kit;
            boolean otherBusy = busyKit != null && !busy;
            long partial = dir == null ? 0 : KitInstaller.partFile(dir, kit).length();

            progressRow.setVisibility(busy ? View.VISIBLE : View.GONE);
            boolean showErr = kit.id.equals(errorKit) && error != null;
            errorText.setVisibility(showErr ? View.VISIBLE : View.GONE);
            if (showErr) errorText.setText(error);

            actions.removeAllViews();
            extra.removeAllViews();
            if (busy) {
                actions.addView(Skin.outline(button("Cancel", v -> cancel())), wrap());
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
                Button rm = Skin.secondary(button("Remove", v -> remove(kit)));
                rm.setEnabled(!otherBusy);
                actions.addView(rm, wrap());
            } else {
                String label = partial > 0 && kit.downloadBytes > 0
                        ? "Resume · " + mb(partial) + " of " + mb(kit.downloadBytes)
                        : "Download & install";
                Button dl = Skin.primary(button(label, v -> startInstall(kit)));
                dl.setEnabled(!otherBusy);
                actions.addView(dl, wrap());
            }
            TextView src = Skin.text(ctx, "Source ›", 13, Skin.semi, Skin.INK);
            src.setMinHeight(Skin.dp(40));
            src.setGravity(android.view.Gravity.CENTER_VERTICAL);
            src.setPadding(Skin.dp(6), 0, Skin.dp(6), 0);
            src.setOnClickListener(v -> openSource(kit));
            actions.addView(src, wrap());
            extra.setVisibility(extra.getChildCount() > 0 ? View.VISIBLE : View.GONE);
        }

        void progress(KitInstaller.Stage s, long done, long total) {
            if (busyKit != kit) return;
            float f = total > 0 ? (float) done / total : 0f;
            switch (s) {
                case DOWNLOADING:
                    stage.setText(total > 0 ? String.format(Locale.ROOT, "Downloading %d%%", Math.round(f * 100))
                            : "Downloading " + mb(done));
                    meter.set(total > 0 ? f : 0.05f);
                    break;
                case VERIFYING:
                    stage.setText(String.format(Locale.ROOT, "Checking %d%%", Math.round(f * 100)));
                    meter.set(f);
                    break;
                case UNPACKING:
                    stage.setText(String.format(Locale.ROOT, "Installing %d%%", Math.round(f * 100)));
                    meter.set(f);
                    break;
                case DONE:
                    stage.setText("Done");
                    meter.set(1f);
                    break;
            }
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
