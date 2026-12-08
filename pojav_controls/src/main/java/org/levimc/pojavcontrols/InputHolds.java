package org.levimc.pojavcontrols;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;

final class InputHolds {
    interface Sink { void send(int code, boolean down); }

    private static final long MIN_PRESS_MS = 60;
    private final PointerGesture.Scheduler scheduler;
    private final Sink sink;
    private final Map<Integer, Press> presses = new HashMap<>();

    InputHolds(PointerGesture.Scheduler scheduler, Sink sink) {
        this.scheduler = scheduler;
        this.sink = sink;
    }

    private final class Press {
        final int code;
        final long started;
        int count = 1;
        final Runnable release = () -> finish(this);

        Press(int code) {
            this.code = code;
            started = scheduler.now();
        }
    }

    void send(int code, boolean down) {
        Press press = presses.get(code);
        if (down) {
            if (press != null && press.count > 0) {
                press.count++;
                return;
            }
            if (press != null) finish(press);
            presses.put(code, new Press(code));
            sink.send(code, true);
        } else if (press != null && press.count > 0 && --press.count == 0) {
            long remaining = MIN_PRESS_MS - (scheduler.now() - press.started);
            if (remaining <= 0) finish(press);
            else scheduler.post(press.release, remaining);
        }
    }

    void releaseAll() {
        for (Press press : new ArrayList<>(presses.values())) finish(press);
    }

    private void finish(Press press) {
        if (presses.get(press.code) != press) return;
        presses.remove(press.code);
        scheduler.cancel(press.release);
        sink.send(press.code, false);
    }
}
