package me.yummydroid.app.ui;

import android.content.Context;
import java.security.NoSuchAlgorithmException;
import javax.crypto.KeyGenerator;
import javax.crypto.SecretKey;
import me.yummydroid.app.data.AuthStorage;
import me.yummydroid.app.data.AuthTokenCipher;

/** Robolectric has no Android Keystore. Keep the fixture key and preferences isolated from the app. */
final class GuiAuditSession {
    static AuthStorage create(Context context) throws NoSuchAlgorithmException {
        SecretKey key = KeyGenerator.getInstance("AES").generateKey();
        return new AuthStorage(context.getSharedPreferences("gui-audit-session", Context.MODE_PRIVATE),
                new AuthTokenCipher(createIfMissing -> key));
    }
}
