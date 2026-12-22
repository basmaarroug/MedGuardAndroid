package com.medguard.ai;

import android.content.Intent;
import android.os.Bundle;
import android.view.MenuItem;
import androidx.appcompat.app.AppCompatActivity;
import androidx.navigation.NavController;
import androidx.navigation.NavOptions;
import androidx.navigation.fragment.NavHostFragment;
import androidx.navigation.ui.AppBarConfiguration;
import androidx.navigation.ui.NavigationUI;
import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.bottomnavigation.BottomNavigationView;
import com.medguard.ai.auth.AuthRepository;
import com.medguard.ai.auth.LoginActivity;

/**
 * Activité hôte de navigation MedGuard AI (NavHostFragment + Material 3 BottomNavigationView).
 */
public class MainActivity extends AppCompatActivity {

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // NOTE PROTOTYPE : La vérification de session repose uniquement sur AuthRepository local
        // (EncryptedSharedPreferences + PBKDF2). Pour une mise en production, remplacer cette
        // logique locale par une véritable authentification côté serveur (OAuth2 / JWT sur HTTPS).
        AuthRepository authRepository = new AuthRepository(this);
        if (!authRepository.isLoggedIn()) {
            Intent loginIntent = new Intent(this, LoginActivity.class);
            loginIntent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
            startActivity(loginIntent);
            finish();
            return;
        }

        setContentView(R.layout.activity_main);

        MaterialToolbar toolbar = findViewById(R.id.toolbar);
        BottomNavigationView bottomNav = findViewById(R.id.bottom_navigation);

        NavHostFragment navHostFragment = (NavHostFragment) getSupportFragmentManager()
                .findFragmentById(R.id.nav_host_fragment);

        if (navHostFragment != null) {
            NavController navController = navHostFragment.getNavController();
            AppBarConfiguration appBarConfiguration = new AppBarConfiguration.Builder(
                    R.id.homeFragment,
                    R.id.medsFragment,
                    R.id.alertsFragment,
                    R.id.scheduleFragment,
                    R.id.profileFragment
            ).build();

            NavigationUI.setupWithNavController(toolbar, navController, appBarConfiguration);

            NavOptions navOptions = new NavOptions.Builder()
                    .setLaunchSingleTop(true)
                    .setRestoreState(true)
                    .setEnterAnim(R.anim.fragment_fade_enter)
                    .setExitAnim(R.anim.fragment_fade_exit)
                    .setPopEnterAnim(R.anim.fragment_fade_enter)
                    .setPopExitAnim(R.anim.fragment_fade_exit)
                    .setPopUpTo(navController.getGraph().getStartDestinationId(), false, true)
                    .build();

            bottomNav.setOnItemSelectedListener(item -> {
                if (navController.getCurrentDestination() != null
                        && navController.getCurrentDestination().getId() == item.getItemId()) {
                    return true;
                }
                navController.navigate(item.getItemId(), null, navOptions);
                return true;
            });

            navController.addOnDestinationChangedListener((controller, destination, arguments) -> {
                MenuItem menuItem = bottomNav.getMenu().findItem(destination.getId());
                if (menuItem != null) {
                    menuItem.setChecked(true);
                }
            });
        }
    }
}
