package dev.obdexp.drive;

import android.app.Activity;
import android.os.Bundle;
import android.view.Gravity;
import android.view.WindowManager;

/**
 * An invisible 1-pixel screen that is open only while the floating mic listens. Android lets an app use the
 * microphone only while one of its screens is in front, so this keeps that true without covering Google Maps
 * (touches go straight through to Maps). It closes itself when listening ends.
 */
public class VoiceActivity extends Activity {
    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        WindowManager.LayoutParams lp = getWindow().getAttributes();
        lp.width = 1;
        lp.height = 1;
        lp.gravity = Gravity.TOP | Gravity.START;
        getWindow().setAttributes(lp);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL);
    }

    @Override
    protected void onResume() {
        super.onResume();
        NavPanel.get(this).listenFrom(this);
    }

    @Override
    protected void onPause() {
        super.onPause();
        overridePendingTransition(0, 0);
        if (isFinishing()) NavPanel.get(this).closedBy(this);     // Back pressed while listening
    }
}
