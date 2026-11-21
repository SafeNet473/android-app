package org.safenet.relay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Restarts the relay after a phone reboot or app update if it was running. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context ctx, Intent intent) {
        String a = intent.getAction();
        if ((Intent.ACTION_BOOT_COMPLETED.equals(a) || Intent.ACTION_MY_PACKAGE_REPLACED.equals(a))
                && new Settings(ctx).running()) {
            try {
                RelayService.start(ctx);
            } catch (RuntimeException e) {
                android.util.Log.e("SafeNetRelay", "restart after boot refused: " + e);
            }
        }
    }
}
