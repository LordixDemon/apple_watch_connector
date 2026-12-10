package dev.applewatchandroid.bridge;

import android.app.Activity;
import android.os.Bundle;
import android.widget.ScrollView;
import android.widget.TextView;

/** Android's permission-usage entry point. */
public final class HealthPrivacyActivity extends Activity {
    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        setTitle(R.string.health_privacy_title);
        var text = new TextView(this);
        int padding = Math.round(24 * getResources().getDisplayMetrics().density);
        text.setPadding(padding, padding, padding, padding);
        text.setTextSize(18);
        text.setText(R.string.health_privacy_body);
        var scroll = new ScrollView(this);
        scroll.addView(text);
        setContentView(scroll);
    }
}
