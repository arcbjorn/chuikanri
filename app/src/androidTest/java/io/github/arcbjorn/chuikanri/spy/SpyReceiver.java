package io.github.arcbjorn.chuikanri.spy;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** Answers whether the spy can read a word on the screen right now. */
public class SpyReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        SpyService spy = SpyService.running;
        setResultData(spy == null ? "off" : spy.sees(intent.getStringExtra("word")) ? "visible" : "hidden");
    }
}
