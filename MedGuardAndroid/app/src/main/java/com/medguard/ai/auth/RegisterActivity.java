package com.medguard.ai.auth;

import android.content.Intent;
import android.os.Bundle;
import android.util.Patterns;
import androidx.appcompat.app.AppCompatActivity;
import com.google.android.material.snackbar.Snackbar;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;
import com.medguard.ai.MainActivity;
import com.medguard.ai.R;

/**
 * Écran de création de compte local chiffré (PBKDF2 salé + EncryptedSharedPreferences).
 */
public class RegisterActivity extends AppCompatActivity {

    private AuthRepository authRepository;
    private TextInputEditText etName;
    private TextInputLayout tilEmail;
    private TextInputLayout tilPassword;
    private TextInputLayout tilConfirmPassword;
    private TextInputEditText etEmail;
    private TextInputEditText etPassword;
    private TextInputEditText etConfirmPassword;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_register);

        authRepository = new AuthRepository(this);

        etName = findViewById(R.id.etName);
        tilEmail = findViewById(R.id.tilEmail);
        tilPassword = findViewById(R.id.tilPassword);
        tilConfirmPassword = findViewById(R.id.tilConfirmPassword);
        etEmail = findViewById(R.id.etEmail);
        etPassword = findViewById(R.id.etPassword);
        etConfirmPassword = findViewById(R.id.etConfirmPassword);

        findViewById(R.id.btnRegister).setOnClickListener(v -> attemptRegister());
        findViewById(R.id.btnBackToLogin).setOnClickListener(v -> finish());
        findViewById(R.id.btnGuest).setOnClickListener(v -> {
            authRepository.continueAsGuest();
            navigateToMain();
        });
    }

    private void attemptRegister() {
        tilEmail.setError(null);
        tilPassword.setError(null);
        tilConfirmPassword.setError(null);

        String name = etName.getText() != null ? etName.getText().toString().trim() : "";
        String email = etEmail.getText() != null ? etEmail.getText().toString().trim() : "";
        String password = etPassword.getText() != null ? etPassword.getText().toString() : "";
        String confirm = etConfirmPassword.getText() != null ? etConfirmPassword.getText().toString() : "";

        boolean valid = true;
        if (email.isEmpty()) {
            tilEmail.setError(getString(R.string.error_email_empty));
            valid = false;
        } else if (!Patterns.EMAIL_ADDRESS.matcher(email).matches()) {
            tilEmail.setError(getString(R.string.error_email_invalid));
            valid = false;
        }

        if (password.isEmpty()) {
            tilPassword.setError(getString(R.string.error_password_empty));
            valid = false;
        } else if (password.length() < 6) {
            tilPassword.setError(getString(R.string.error_password_short));
            valid = false;
        }

        if (confirm.isEmpty()) {
            tilConfirmPassword.setError(getString(R.string.error_confirm_password_empty));
            valid = false;
        } else if (!password.equals(confirm)) {
            tilConfirmPassword.setError(getString(R.string.error_passwords_mismatch));
            valid = false;
        }

        if (!valid) {
            return;
        }

        AuthRepository.AuthResult result = authRepository.register(name, email, password);
        if (result.success) {
            navigateToMain();
        } else {
            String message = result.errorMessage != null
                    ? result.errorMessage
                    : getString(R.string.error_register_generic);
            tilEmail.setError(message);
            Snackbar.make(findViewById(android.R.id.content), message, Snackbar.LENGTH_LONG).show();
        }
    }

    private void navigateToMain() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        startActivity(intent);
        finish();
    }
}
