package com.medguard.ai.auth;

import android.content.Context;
import android.content.SharedPreferences;
import android.util.Base64;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.security.crypto.EncryptedSharedPreferences;
import androidx.security.crypto.MasterKey;
import com.medguard.ai.R;
import java.io.IOException;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.security.spec.InvalidKeySpecException;
import java.util.Locale;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/**
 * Gestionnaire d'authentification locale pour le prototype MedGuard AI.
 *
 * <p>AVERTISSEMENT PROTOTYPE : Cette implémentation stocke les comptes et la session
 * localement sur l'appareil (via EncryptedSharedPreferences + PBKDF2 salé) car le backend
 * hackathon ne possède pas de service d'authentification. En production, une authentification
 * serveur réelle (OAuth2 / JWT sur HTTPS avec gestion des jetons et révocation) est requise.
 */
public final class AuthRepository {

    private static final String PREFS_FILE = "medguard_auth_encrypted_prefs";
    private static final String KEY_PREFIX_ACCOUNT = "account_";
    private static final String KEY_PREFIX_NAME = "name_";
    private static final String KEY_SESSION_ACTIVE = "session_active";
    private static final String KEY_SESSION_EMAIL = "session_email";
    private static final String KEY_SESSION_NAME = "session_name";
    private static final String KEY_SESSION_GUEST = "session_guest";

    private static final String PBKDF2_ALGORITHM = "PBKDF2WithHmacSHA256";
    private static final int SALT_BYTES = 16;
    private static final int HASH_BITS = 256;
    private static final int PBKDF2_ITERATIONS = 65536;

    private final Context appContext;
    private final SharedPreferences prefs;

    public static final class AuthResult {
        public final boolean success;
        @Nullable
        public final String errorMessage;

        private AuthResult(boolean success, @Nullable String errorMessage) {
            this.success = success;
            this.errorMessage = errorMessage;
        }

        public static AuthResult ok() {
            return new AuthResult(true, null);
        }

        public static AuthResult error(@NonNull String message) {
            return new AuthResult(false, message);
        }
    }

    public AuthRepository(@NonNull Context context) {
        this.appContext = context.getApplicationContext();
        this.prefs = createEncryptedPrefs(this.appContext);
    }

    private static SharedPreferences createEncryptedPrefs(Context appContext) {
        try {
            MasterKey masterKey = new MasterKey.Builder(appContext)
                    .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                    .build();
            return EncryptedSharedPreferences.create(
                    appContext,
                    PREFS_FILE,
                    masterKey,
                    EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                    EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM
            );
        } catch (GeneralSecurityException | IOException e) {
            throw new IllegalStateException(
                    "EncryptedSharedPreferences init failure",
                    e
            );
        }
    }

    public boolean isLoggedIn() {
        return prefs.getBoolean(KEY_SESSION_ACTIVE, false);
    }

    public boolean isGuest() {
        return prefs.getBoolean(KEY_SESSION_GUEST, false);
    }

    @Nullable
    public String getCurrentEmail() {
        return prefs.getString(KEY_SESSION_EMAIL, null);
    }

    /** Stable local namespace for all data belonging to the active account. */
    @NonNull
    public String getCurrentUserId() {
        if (isGuest()) return "guest";
        String email = getCurrentEmail();
        return email == null || email.trim().isEmpty()
                ? "signed_out"
                : normalizeEmail(email);
    }

    @NonNull
    public String getCurrentDisplayName() {
        if (isGuest()) {
            return appContext.getString(R.string.user_guest_name);
        }
        String name = prefs.getString(KEY_SESSION_NAME, null);
        if (name != null && !name.trim().isEmpty()) {
            return name;
        }
        String email = getCurrentEmail();
        return email != null ? email : appContext.getString(R.string.user_default_name);
    }

    @Nullable
    public String getFirstName() {
        if (isGuest()) {
            return null;
        }
        String display = getCurrentDisplayName().trim();
        if (display.isEmpty()) {
            return null;
        }
        String[] tokens = display.split("[\\s._\\-@]+");
        for (String token : tokens) {
            if (!token.isEmpty()) {
                return token.substring(0, 1).toUpperCase(Locale.FRENCH)
                        + (token.length() > 1 ? token.substring(1) : "");
            }
        }
        return null;
    }

    @NonNull
    public String getInitials() {
        if (isGuest()) {
            return "IN";
        }
        String display = getCurrentDisplayName().trim();
        if (display.isEmpty()) {
            return "MG";
        }
        String[] tokens = display.split("[\\s._\\-@]+");
        StringBuilder sb = new StringBuilder();
        for (String token : tokens) {
            if (!token.isEmpty()) {
                sb.append(Character.toUpperCase(token.charAt(0)));
                if (sb.length() == 2) {
                    break;
                }
            }
        }
        if (sb.length() == 1 && display.length() > 1 && Character.isLetterOrDigit(display.charAt(1))) {
            sb.append(Character.toUpperCase(display.charAt(1)));
        }
        return sb.length() > 0 ? sb.toString() : "MG";
    }

    @NonNull
    public AuthResult register(@Nullable String displayName, @NonNull String rawEmail, @NonNull String password) {
        String email = normalizeEmail(rawEmail);
        String accountKey = KEY_PREFIX_ACCOUNT + email;
        if (prefs.contains(accountKey)) {
            return AuthResult.error(appContext.getString(R.string.error_account_exists));
        }

        byte[] salt = generateSalt();
        byte[] hash = hashPassword(password.toCharArray(), salt);
        String storedRecord = Base64.encodeToString(salt, Base64.NO_WRAP)
                + ":"
                + Base64.encodeToString(hash, Base64.NO_WRAP);

        String cleanName = displayName != null && !displayName.trim().isEmpty()
                ? displayName.trim()
                : extractDefaultName(email);

        prefs.edit()
                .putString(accountKey, storedRecord)
                .putString(KEY_PREFIX_NAME + email, cleanName)
                .putBoolean(KEY_SESSION_ACTIVE, true)
                .putBoolean(KEY_SESSION_GUEST, false)
                .putString(KEY_SESSION_EMAIL, email)
                .putString(KEY_SESSION_NAME, cleanName)
                .apply();

        return AuthResult.ok();
    }

    @NonNull
    public AuthResult login(@NonNull String rawEmail, @NonNull String password) {
        String email = normalizeEmail(rawEmail);
        String storedRecord = prefs.getString(KEY_PREFIX_ACCOUNT + email, null);
        if (storedRecord == null || !storedRecord.contains(":")) {
            return AuthResult.error(appContext.getString(R.string.error_account_not_found));
        }

        String[] parts = storedRecord.split(":", 2);
        byte[] salt = Base64.decode(parts[0], Base64.NO_WRAP);
        byte[] expectedHash = Base64.decode(parts[1], Base64.NO_WRAP);
        byte[] actualHash = hashPassword(password.toCharArray(), salt);

        if (!MessageDigest.isEqual(expectedHash, actualHash)) {
            return AuthResult.error(appContext.getString(R.string.error_wrong_password));
        }

        String storedName = prefs.getString(KEY_PREFIX_NAME + email, extractDefaultName(email));
        prefs.edit()
                .putBoolean(KEY_SESSION_ACTIVE, true)
                .putBoolean(KEY_SESSION_GUEST, false)
                .putString(KEY_SESSION_EMAIL, email)
                .putString(KEY_SESSION_NAME, storedName)
                .apply();

        return AuthResult.ok();
    }

    public void continueAsGuest() {
        prefs.edit()
                .putBoolean(KEY_SESSION_ACTIVE, true)
                .putBoolean(KEY_SESSION_GUEST, true)
                .remove(KEY_SESSION_EMAIL)
                .putString(KEY_SESSION_NAME, appContext.getString(R.string.user_guest_name))
                .apply();
    }

    public void logout() {
        prefs.edit()
                .putBoolean(KEY_SESSION_ACTIVE, false)
                .putBoolean(KEY_SESSION_GUEST, false)
                .remove(KEY_SESSION_EMAIL)
                .remove(KEY_SESSION_NAME)
                .apply();
    }

    private static String normalizeEmail(String email) {
        return email.trim().toLowerCase(Locale.ROOT);
    }

    private static String extractDefaultName(String email) {
        int at = email.indexOf('@');
        return at > 0 ? email.substring(0, at) : email;
    }

    private static byte[] generateSalt() {
        byte[] salt = new byte[SALT_BYTES];
        new SecureRandom().nextBytes(salt);
        return salt;
    }

    private static byte[] hashPassword(char[] password, byte[] salt) {
        PBEKeySpec spec = new PBEKeySpec(password, salt, PBKDF2_ITERATIONS, HASH_BITS);
        try {
            SecretKeyFactory factory = SecretKeyFactory.getInstance(PBKDF2_ALGORITHM);
            return factory.generateSecret(spec).getEncoded();
        } catch (NoSuchAlgorithmException | InvalidKeySpecException e) {
            throw new IllegalStateException("PBKDF2 hashing error", e);
        } finally {
            spec.clearPassword();
        }
    }
}
