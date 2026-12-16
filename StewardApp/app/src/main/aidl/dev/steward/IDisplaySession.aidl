package dev.steward;
import android.view.Surface;
import android.content.ComponentName;

interface IDisplaySession {
    int create(in Surface output) = 1;
    void release() = 2;
    void openOnSession(in ComponentName app, String uri, int displayId) = 3;
    void touchOnSession(int displayId, int x, int y, int toX, int toY) = 4;
    // Reports the creation request only. Android may silently ignore flags.
    boolean usedEnhancedFlags() = 5;
    void backOnSession(int displayId) = 6;
    void destroy() = 16777114;
}
