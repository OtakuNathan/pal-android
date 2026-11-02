package dev.pal.android.helper;
import android.view.Surface;
interface IPalShell {
 int createDisplay(in Surface surface, int width, int height, int dpi);
 void releaseDisplay();
 boolean gesture(int displayId, int x1, int y1, int x2, int y2, long duration);
 boolean key(int displayId, int code);
 void launch(int displayId, String packageName, String component);
 void shutdown();
 int topTask(int displayId);
 void moveTask(int taskId, int displayId);
 boolean wake(int displayId);
}
