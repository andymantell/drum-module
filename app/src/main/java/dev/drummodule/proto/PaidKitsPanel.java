package dev.drummodule.proto;

import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * Kits > Paid: links to paid kits that ship with an SFZ file. The app can't
 * download or host them (their licences forbid sharing), so each card only
 * opens the shop page. After buying, the kit is imported like any other
 * folder (Kits > Import). See docs/kit-store.md, "Paid kits".
 */
final class PaidKitsPanel {

    static final class PaidKit {
        final String name, shop, price, pack, desc, url;

        PaidKit(String name, String shop, String price, String pack, String desc, String url) {
            this.name = name;
            this.shop = shop;
            this.price = price;
            this.pack = pack;
            this.desc = desc;
            this.url = url;
        }
    }

    /** Checked 2026-12-14 on drum-drops.com. The SFZ patch is only in the All Samples Pack. */
    static final PaidKit[] KITS = {
        new PaidKit("Tony Allen Afrobeat Kit", "Drumdrops", "£30", "All Samples Pack",
                "Pearl Masters: 22\" kick, 12\" and 13\" rack toms, 16\" floor tom, two snares, "
                        + "16\" crash, 20\" ride, 14\" hi-hats. Up to 28 velocities; separate close, "
                        + "room and overhead mics with 5 round robins.",
                "https://www.drum-drops.com/products/tony-allen-afrobeat-kit"),
        new PaidKit("Vintage Funk Kit", "Drumdrops", "£30", "All Samples Pack",
                "Jan Kincaid's Sonor Hi-Lite with vintage cymbals and percussion. Up to 24 velocities; "
                        + "separate close, room and overhead mics with 5 round robins.",
                "https://www.drum-drops.com/products/vintage-funk-kit"),
        new PaidKit("Memphis Soul Kit", "Drumdrops", "£30", "All Samples Pack",
                "1960s Gretsch Round Badge in a small dry room, four vintage snares, ride with and "
                        + "without a chain, plus percussion. Separate mics with 5 round robins.",
                "https://www.drum-drops.com/products/memphis-soul-kit"),
        new PaidKit("Vintage Disco Kit", "Drumdrops", "£30", "All Samples Pack",
                "Damped, low-tuned late-70s kit with 15\" hi-hats, cowbells and a clap. Up to 24 "
                        + "velocities; separate mics with 3 round robins.",
                "https://www.drum-drops.com/products/vintage-disco-kit"),
    };

    private final Context ctx;
    private final KitStorePanel.Host host;

    PaidKitsPanel(Context ctx, KitStorePanel.Host host) {
        this.ctx = ctx;
        this.host = host;
    }

    View view() {
        LinearLayout root = Skin.column(ctx, 10);
        root.addView(Skin.hint(ctx, "Paid kits that come with an SFZ file. Buy them on the shop's site, "
                + "unzip the download, then add the folder from Import. Their note mapping hasn't been "
                + "checked in this app yet, so pads may need Setup > Pad mapping."));
        for (PaidKit k : KITS) root.addView(card(k));
        return root;
    }

    private View card(PaidKit k) {
        LinearLayout view = Skin.card(ctx);

        LinearLayout head = Skin.row(ctx, 8);
        head.addView(Skin.heading(ctx, k.name, 16),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        head.addView(Skin.text(ctx, k.price, 13, Skin.semi, Skin.INK));
        view.addView(head);

        TextView desc = Skin.text(ctx, k.desc, 13, Skin.regular, Skin.BODY2);
        desc.setLineSpacing(0, 1.2f);
        view.addView(desc);
        view.addView(Skin.hint(ctx, k.shop + " · buy the " + k.pack + " (it has the SFZ) · mapping not checked"));

        LinearLayout actions = Skin.row(ctx, 8);
        Button buy = new Button(ctx);
        buy.setText("Buy on " + k.shop + " ›");
        buy.setOnClickListener(v -> open(k.url));
        actions.addView(Skin.primary(buy), new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        view.addView(actions);
        return view;
    }

    private void open(String url) {
        try {
            ctx.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
        } catch (Exception e) {
            host.status("No browser to open " + url);
        }
    }
}
