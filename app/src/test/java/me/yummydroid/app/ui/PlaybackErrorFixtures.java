package me.yummydroid.app.ui;

import androidx.media3.datasource.HttpDataSource;
import java.util.Collections;

final class PlaybackErrorFixtures {
    static HttpDataSource.InvalidResponseCodeException httpError(int code) {
        return new HttpDataSource.InvalidResponseCodeException(
                code, "test", null, Collections.emptyMap(), null, new byte[0]);
    }
}
