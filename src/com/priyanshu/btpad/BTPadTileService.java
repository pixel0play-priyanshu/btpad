package com.priyanshu.btpad;

import android.content.ComponentName;
import android.content.Context;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/**
 * Quick Settings tile: tap = reconnect last host / disconnect.
 * Falls back to opening the app when no last host is known.
 * Pattern: Linkpad QS tile (MIT, pattern).
 */
public class BTPadTileService extends TileService {

    static void requestUpdate(Context c) {
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                TileService.requestListeningState(c,
                    new ComponentName(c, BTPadTileService.class));
            } catch (Exception ignored) {}
        }
    }

    @Override public void onStartListening() {
        super.onStartListening();
        refresh();
    }

    @Override public void onClick() {
        super.onClick();
        HidService svc = HidService.instance;
        Prefs prefs = new Prefs(this);
        if (svc != null && svc.connected != null) {
            HidService.start(this, HidService.ACTION_DISCONNECT);
        } else if (!prefs.lastHostMac.isEmpty()) {
            HidService.start(this, HidService.ACTION_RECONNECT);
        } else {
            // No host known: open the app to pair.
            android.content.Intent i = new android.content.Intent(this, MainActivity.class)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            if (Build.VERSION.SDK_INT >= 34) {
                android.app.PendingIntent pi = android.app.PendingIntent.getActivity(
                    this, 0, i, android.app.PendingIntent.FLAG_IMMUTABLE);
                startActivityAndCollapse(pi);
            } else {
                startActivityAndCollapse(i);
            }
        }
        refresh();
    }

    private void refresh() {
        Tile tile = getQsTile();
        if (tile == null) return;
        HidService svc = HidService.instance;
        Prefs prefs = new Prefs(this);
        tile.setLabel("BTPad");
        if (svc != null && svc.connected != null) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29)
                tile.setSubtitle(svc.safeName(svc.connected));
        } else if (svc != null && svc.connecting != null) {
            tile.setState(Tile.STATE_ACTIVE);
            if (Build.VERSION.SDK_INT >= 29) tile.setSubtitle("Connecting…");
        } else {
            tile.setState(Tile.STATE_INACTIVE);
            if (Build.VERSION.SDK_INT >= 29)
                tile.setSubtitle(prefs.lastHostName.isEmpty()
                    ? "Tap to set up" : "Reconnect " + prefs.lastHostName);
        }
        tile.updateTile();
    }
}
