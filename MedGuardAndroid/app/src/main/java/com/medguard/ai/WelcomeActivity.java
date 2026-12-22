package com.medguard.ai;

import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.splashscreen.SplashScreen;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.auth.LoginActivity;

/** Brief branded entry screen that routes to the existing session or sign-in flow. */
public final class WelcomeActivity extends AppCompatActivity {
    private static final long INTRO_DELAY_MS = 1650L;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable routeRunnable = this::routeForward;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        SplashScreen.installSplashScreen(this);
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_welcome);

        AuthRepository auth = new AuthRepository(this);
        TextView greeting = findViewById(R.id.tvWelcomeMessage);
        String firstName = auth.getFirstName();
        greeting.setText(auth.isLoggedIn() && firstName != null
                ? getString(R.string.welcome_back_named, firstName)
                : getString(R.string.welcome_message));

        ImageView logo = findViewById(R.id.ivWelcomeLogo);
        View content = findViewById(R.id.welcomeContent);
        content.setAlpha(0f);
        content.setTranslationY(18f);
        content.animate().alpha(1f).translationY(0f).setDuration(500)
                .setInterpolator(new AccelerateDecelerateInterpolator()).start();
        handler.postDelayed(routeRunnable, INTRO_DELAY_MS);
    }

    private void routeForward() {
        if (isFinishing() || isDestroyed()) return;
        Class<?> destination = new AuthRepository(this).isLoggedIn() ? MainActivity.class : LoginActivity.class;
        Intent intent = new Intent(this, destination);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
        finish();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacks(routeRunnable);
        super.onDestroy();
    }
}
