package dev.drummodule.proto;

import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * The "Spaces" store on the FX tab: download or remove the impulse-response
 * packs in IrCatalog. Works like the kit store (same installer), one pack at a
 * time.
 */
final class IrStorePanel {
    interface Host {
        /** A pack was installed or removed (pack = the one that changed). */
        void spacesChanged(KitCatalog.Kit pack, boolean installed);
    }

    private final Context ctx;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final Map<String, Card> cards = new HashMap<>();

    private KitCatalog.Kit busyPack;
    private KitInstaller busyInstaller;
    private String error, errorPack;

    IrStorePanel(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    View view() {
        LinearLayout root = Skin.column(ctx, 10);
        for (KitCatalog.Kit k : IrCatalog.PACKS) {
            Card c = new Card(k);
            cards.put(k.id, c);
            root.addView(c.view);
        }
        refresh();
        return root;
    }

    void refresh() {
        for (Card c : cards.values()) c.render();
    }

    void shutdown() {
        if (busyInstaller != null) busyInstaller.cancel();
        worker.shutdown();
    }

    private void startInstall(KitCatalog.Kit k) {
        File dir = IrCatalog.dir;
        if (busyPack != null) return;
        if (dir == null) {
            toast("Storage isn't available.");
            return;
        }
        if (KitInstaller.spareBytes(dir, k) < 0) {
            showError(k, "Not enough free space: this pack needs about "
                    + KitStorePanel.mb(k.downloadBytes + k.installBytes) + " while it installs.");
            return;
        }
        busyPack = k;
        error = null;
        errorPack = null;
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
                busyPack = null;
                busyInstaller = null;
                if (fErr != null) {
                    error = fErr;
                    errorPack = k.id;
                } else if (fCancelled) {
                    toast("Stopped. Tap Download again to resume.");
                }
                refresh();
                if (fErr == null && !fCancelled) host.spacesChanged(k, true);
            });
        });
    }

    private void remove(KitCatalog.Kit k) {
        File dir = IrCatalog.dir;
        if (dir == null) return;
        new AlertDialog.Builder(ctx)
                .setTitle("Remove " + k.name + "?")
                .setMessage("Deletes these spaces from the phone. Kits that use one go back to the built-in reverb. "
                        + "You can download them again later.")
                .setPositiveButton("Remove", (d, w) -> worker.execute(() -> {
                    KitInstaller.uninstall(dir, k);
                    ui.post(() -> {
                        refresh();
                        host.spacesChanged(k, false);
                    });
                }))
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void showError(KitCatalog.Kit k, String msg) {
        error = msg;
        errorPack = k.id;
        cards.get(k.id).render();
    }

    private void openSource(KitCatalog.Kit k) {
        try {
            ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(k.homepage)));
        } catch (Exception e) {
            toast("No browser to open " + k.homepage);
        }
    }

    private void toast(String s) {
        Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show();
    }

    private final class Card {
        final KitCatalog.Kit pack;
        final LinearLayout view, progressRow, actions;
        final Skin.Meter meter;
        final TextView stage, errorText;

        Card(KitCatalog.Kit k) {
            pack = k;
            view = Skin.column(ctx, 6);
            view.setBackground(Skin.rounded(0, Skin.RULE, 1, 8));
            view.setPadding(Skin.dp(12), Skin.dp(12), Skin.dp(12), Skin.dp(12));
            LinearLayout head = Skin.row(ctx, 8);
            head.addView(Skin.heading(ctx, k.name, 15), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            head.addView(Skin.text(ctx, k.entries.size() + " spaces · " + KitStorePanel.sizeText(k), 11, Skin.regular, Skin.MUTED));
            view.addView(head);
            TextView desc = Skin.text(ctx, k.desc, 13, Skin.regular, Skin.BODY2);
            desc.setLineSpacing(0, 1.2f);
            view.addView(desc);
            view.addView(Skin.hint(ctx, k.source + " · " + k.author + " · " + k.licence));

            progressRow = Skin.row(ctx, 10);
            meter = new Skin.Meter(ctx);
            meter.setContentDescription("Download progress");
            progressRow.addView(meter, new LinearLayout.LayoutParams(0, Skin.dp(8), 1));
            stage = Skin.text(ctx, "", 12, Skin.regular, Skin.INK);
            stage.setGravity(Gravity.END);
            progressRow.addView(stage, new LinearLayout.LayoutParams(Skin.dp(130), ViewGroup.LayoutParams.WRAP_CONTENT));
            view.addView(progressRow);
            errorText = Skin.text(ctx, "", 12, Skin.regular, Skin.SIGNAL);
            view.addView(errorText);
            actions = Skin.row(ctx, 8);
            view.addView(actions);
        }

        void render() {
            File dir = IrCatalog.dir;
            boolean installed = dir != null && KitInstaller.isInstalled(dir, pack);
            boolean busy = busyPack == pack;
            boolean otherBusy = busyPack != null && !busy;
            long partial = dir == null ? 0 : KitInstaller.partFile(dir, pack).length();
            progressRow.setVisibility(busy ? View.VISIBLE : View.GONE);
            boolean showErr = pack.id.equals(errorPack) && error != null;
            errorText.setVisibility(showErr ? View.VISIBLE : View.GONE);
            if (showErr) errorText.setText(error);

            actions.removeAllViews();
            if (busy) {
                actions.addView(Skin.outline(button("Cancel", v -> busyInstaller.cancel())), wrap());
            } else if (installed) {
                actions.addView(Skin.text(ctx, "Installed", 13, Skin.semi, Skin.INK), wrap());
                Button rm = Skin.secondary(button("Remove", v -> remove(pack)));
                rm.setEnabled(!otherBusy);
                actions.addView(rm, wrap());
            } else {
                String label = partial > 0 && pack.downloadBytes > 0
                        ? "Resume · " + KitStorePanel.mb(partial) + " of " + KitStorePanel.mb(pack.downloadBytes)
                        : "Download";
                Button dl = Skin.primary(button(label, v -> startInstall(pack)));
                dl.setEnabled(!otherBusy);
                actions.addView(dl, wrap());
            }
            TextView src = Skin.text(ctx, "Source ›", 13, Skin.semi, Skin.INK);
            src.setMinHeight(Skin.dp(40));
            src.setGravity(Gravity.CENTER_VERTICAL);
            src.setPadding(Skin.dp(6), 0, Skin.dp(6), 0);
            src.setOnClickListener(v -> openSource(pack));
            actions.addView(src, wrap());
            for (int i = 0; i < actions.getChildCount(); i++) {
                View c = actions.getChildAt(i);
                if (c instanceof TextView && !(c instanceof Button)) ((TextView) c).setGravity(Gravity.CENTER_VERTICAL);
            }
        }

        void progress(KitInstaller.Stage s, long done, long total) {
            if (busyPack != pack) return;
            float f = total > 0 ? (float) done / total : 0f;
            switch (s) {
                case DOWNLOADING:
                    stage.setText(total > 0 ? String.format(Locale.ROOT, "Downloading %d%%", Math.round(f * 100))
                            : "Downloading " + KitStorePanel.mb(done));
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
}
