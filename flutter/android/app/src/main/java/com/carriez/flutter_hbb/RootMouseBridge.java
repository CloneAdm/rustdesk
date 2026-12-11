package com.carriez.flutter_hbb;

import android.hardware.input.InputManager;
import android.net.LocalServerSocket;
import android.net.LocalSocket;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.MotionEvent;
import androidx.annotation.Keep;
import java.io.DataInputStream;
import java.io.EOFException;
import java.lang.reflect.Method;

/** Root process for the W2 test build. Accepts mouse packets from the installed test app UID. */
@Keep
public final class RootMouseBridge {
    static final String SOCKET = "rustdesk-w2-test-mouse";
    static final int MEDIA_PLAY_PAUSE = -1;
    static final int PLAYER_SPACE = -2;
    private final InputManager manager;
    private final Method inject;
    private int x;
    private int y;
    private long down;

    private RootMouseBridge() throws Exception {
        manager = (InputManager) InputManager.class.getMethod("getInstance").invoke(null);
        inject = InputManager.class.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
    }

    private void event(int action, int buttons, int actionButton, float scrollX, float scrollY)
            throws Exception {
        long now = SystemClock.uptimeMillis();
        MotionEvent.PointerProperties pointer = new MotionEvent.PointerProperties();
        pointer.id = 0;
        pointer.toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords coords = new MotionEvent.PointerCoords();
        coords.x = x;
        coords.y = y;
        coords.pressure = buttons == 0 ? 0f : 1f;
        coords.setAxisValue(MotionEvent.AXIS_HSCROLL, scrollX);
        coords.setAxisValue(MotionEvent.AXIS_VSCROLL, scrollY);
        MotionEvent event = MotionEvent.obtain(down == 0 ? now : down, now, action, 1,
                new MotionEvent.PointerProperties[]{pointer}, new MotionEvent.PointerCoords[]{coords},
                0, buttons, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            if (actionButton != 0) {
                MotionEvent.class.getMethod("setActionButton", int.class).invoke(event, actionButton);
            }
            if (!Boolean.TRUE.equals(inject.invoke(manager, event, 0))) {
                throw new IllegalStateException("Mouse injection rejected: " + action);
            }
        } finally {
            event.recycle();
        }
    }

    private void release() throws Exception {
        if (down == 0) return;
        try {
            event(MotionEvent.ACTION_BUTTON_RELEASE, 0, MotionEvent.BUTTON_PRIMARY, 0, 0);
            event(MotionEvent.ACTION_UP, 0, 0, 0, 0);
        } finally {
            down = 0;
        }
    }

    private void packet(int mask, int px, int py) throws Exception {
        if (mask == MEDIA_PLAY_PAUSE || mask == PLAYER_SPACE) {
            int keyCode = mask == PLAYER_SPACE ? KeyEvent.KEYCODE_SPACE : KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE;
            long now = SystemClock.uptimeMillis();
            for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
                KeyEvent event = new KeyEvent(now, now, action, keyCode,
                        0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_KEYBOARD);
                if (!Boolean.TRUE.equals(inject.invoke(manager, event, 0))) {
                    throw new IllegalStateException("Play/pause injection rejected");
                }
            }
            return;
        }
        int type = mask & 7;
        if (type == 3 || type == 4) {
            if (mask == 523331) py = -1;
            if (mask == 963) py = 1;
            event(MotionEvent.ACTION_SCROLL, down == 0 ? 0 : MotionEvent.BUTTON_PRIMARY,
                    0, Integer.signum(px), Integer.signum(py));
            return;
        }
        x = Math.max(0, Math.min(px, 1919));
        y = Math.max(0, Math.min(py, 1079));
        switch (type) {
            case 0:
                event(down == 0 ? MotionEvent.ACTION_HOVER_MOVE : MotionEvent.ACTION_MOVE,
                        down == 0 ? 0 : MotionEvent.BUTTON_PRIMARY, 0, 0, 0);
                break;
            case 1:
                if (down != 0) break;
                down = SystemClock.uptimeMillis();
                event(MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, 0, 0, 0);
                event(MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_PRIMARY,
                        MotionEvent.BUTTON_PRIMARY, 0, 0);
                break;
            case 2:
                release();
                break;
            default:
                break;
        }
    }

    public static void main(String[] args) throws Exception {
        RootMouseBridge bridge = new RootMouseBridge();
        int allowedUid = Integer.parseInt(args[0]);
        if (allowedUid < 10000) throw new IllegalArgumentException("Expected test app UID");
        try (LocalServerSocket server = new LocalServerSocket(SOCKET)) {
            while (true) {
                try (LocalSocket client = server.accept()) {
                    if (client.getPeerCredentials().getUid() != allowedUid) continue;
                    DataInputStream input = new DataInputStream(client.getInputStream());
                    try {
                        while (true) bridge.packet(input.readInt(), input.readInt(), input.readInt());
                    } catch (EOFException disconnected) {
                        bridge.release();
                    }
                } catch (Exception failed) {
                    android.util.Log.e("RustDeskRootMouse", "Input bridge client failed", failed);
                    bridge.release();
                }
            }
        }
    }
}
