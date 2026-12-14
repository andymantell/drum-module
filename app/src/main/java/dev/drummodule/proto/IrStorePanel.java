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
 * packs in IrCatalog. Works like the kit store (same installer and the same
 * background downloads, KitDownloads), several packs at once.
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

    private String error, errorPack;
    private final Map<String, KitDownloads.State> reported = new HashMap<>();
    private final KitDownloads.Listener listener = this::onDownload;

    IrStorePanel(Context ctx, Host host) {
        this.ctx = ctx;
        this.host = host;
        KitDownloads.addListener(listener);
    }

    private void onDownload(KitDownloads.Task t) {
        if (t.shelf != KitDownloads.Shelf.SPACES || IrCatalog.dir == null || !t.dir.equals(IrCatalog.dir)) return;
        Card card = cards.get(t.kit.id);
        if (card == null) return;
        if (t.active()) {
            if (reported.put(t.kit.id, t.state) == t.state && card.shownBusy) card.progress(t);
            else card.render();
            return;
        }
        if (reported.put(t.kit.id, t.state) == t.state) return;
        if (t.state == KitDownloads.State.CANCELLED) toast("Stopped. Tap Download again to resume.");
        refresh();
        if (t.state == KitDownloads.State.DONE) host.spacesChanged(t.kit, true);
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

    /** The screen is going away. Downloads keep running (and finish in the background). */
    void shutdown() {
        KitDownloads.removeListener(listener);
        worker.shutdown();
    }

    private void startInstall(KitCatalog.Kit k) {
        File dir = IrCatalog.dir;
        if (dir == null) {
            toast("Storage isn't available.");
            return;
        }
        if (KitDownloads.isActive(dir, k)) return;
        if (KitInstaller.spareBytes(dir, k) - KitDownloads.reservedBytes(dir, k) < 0) {
            showError(k, "Not enough space: needs about "
                    + KitStorePanel.mb(k.downloadBytes + k.installBytes) + " to install.");
            return;
        }
        error = null;
        errorPack = null;
        KitDownloads.clear(dir, k);
        reported.remove(k.id);
        KitDownloads.start(ctx, k, dir, KitDownloads.Shelf.SPACES);
        cards.get(k.id).render();
    }

    private void cancel(KitCatalog.Kit k) {
        KitDownloads.Task t = KitDownloads.get(IrCatalog.dir, k);
        if (t != null && t.active()) KitDownloads.cancel(ctx, t);
    }

    private void remove(KitCatalog.Kit k) {
        File dir = IrCatalog.dir;
        if (dir == null) return;
        new AlertDialog.Builder(ctx)
                .setTitle("Remove " + k.name + "?")
                .setMessage("Kits using these spaces go back to the built-in reverb. You can download them again.")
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
        boolean shownBusy;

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
            KitDownloads.Task task = KitDownloads.get(dir, pack);
            boolean busy = task != null && task.active();
            long partial = dir == null ? 0 : KitInstaller.partFile(dir, pack).length();
            shownBusy = busy;
            progressRow.setVisibility(busy ? View.VISIBLE : View.GONE);
            if (busy) progress(task);
            String err = pack.id.equals(errorPack) ? error : null;
            if (err == null && task != null && task.state == KitDownloads.State.FAILED && !installed) err = task.error;
            errorText.setVisibility(err != null ? View.VISIBLE : View.GONE);
            if (err != null) errorText.setText(err);

            actions.removeAllViews();
            if (busy) {
                actions.addView(Skin.outline(button("Cancel", v -> cancel(pack))), wrap());
            } else if (installed) {
                actions.addView(Skin.text(ctx, "Installed", 13, Skin.semi, Skin.INK), wrap());
                actions.addView(Skin.secondary(button("Remove", v -> remove(pack))), wrap());
            } else {
                String label = partial > 0 && pack.downloadBytes > 0
                        ? "Resume · " + KitStorePanel.mb(partial) + " of " + KitStorePanel.mb(pack.downloadBytes)
                        : "Download";
                actions.addView(Skin.primary(button(label, v -> startInstall(pack))), wrap());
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
}
