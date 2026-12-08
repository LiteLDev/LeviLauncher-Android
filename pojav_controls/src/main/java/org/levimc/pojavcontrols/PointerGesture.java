package org.levimc.pojavcontrols;

final class PointerGesture {
    static final int GAME = 0, MENU = 1, CURSOR = 2;
    static final int PRIMARY = 1, SECONDARY = 2;

    interface Sink {
        void pointer(float x, float y);
        void look(float dx, float dy);
        void cursor(float dx, float dy);
        void button(int button, boolean down);
    }

    interface Scheduler {
        long now();
        void post(Runnable task, long delay);
        void cancel(Runnable task);
    }

    private final Sink sink;
    private final Scheduler scheduler;
    private final float slop;
    private final Runnable hold = this::startHold;
    private int pointer = -1;
    private int mode;
    private float downX, downY, lastX, lastY;
    private long downAt;
    private boolean moved, pressed;

    PointerGesture(Sink sink, Scheduler scheduler, float slop) {
        this.sink = sink;
        this.scheduler = scheduler;
        this.slop = slop;
    }

    int pointer() { return pointer; }

    void down(int id, float x, float y, int nextMode) {
        if (pointer != -1) return;
        pointer = id;
        mode = nextMode;
        downX = lastX = x;
        downY = lastY = y;
        downAt = scheduler.now();
        moved = pressed = false;
        if (mode == MENU) {
            sink.pointer(x, y);
            startHold();
        } else {
            scheduler.post(hold, 350);
        }
    }

    void move(int id, float x, float y) {
        if (pointer != id) return;
        float dx = x - lastX, dy = y - lastY;
        lastX = x;
        lastY = y;
        float ax = x - downX, ay = y - downY;
        if (!moved && ax * ax + ay * ay > slop * slop) {
            moved = true;
            scheduler.cancel(hold);
        }
        if (mode == MENU) sink.pointer(x, y);
        else if (mode == CURSOR) sink.cursor(dx, dy);
        else if (moved || pressed) sink.look(dx, dy);
    }

    void up(int id, float x, float y) {
        if (pointer != id) return;
        if (x != lastX || y != lastY) move(id, x, y);
        scheduler.cancel(hold);
        if (pressed) sink.button(PRIMARY, false);
        else if (!moved && scheduler.now() - downAt < 350) {
            int button = mode == GAME ? SECONDARY : PRIMARY;
            sink.button(button, true);
            sink.button(button, false);
        }
        reset();
    }

    void cancel() {
        scheduler.cancel(hold);
        if (pressed) sink.button(PRIMARY, false);
        reset();
    }

    private void startHold() {
        if (pointer == -1 || moved || pressed) return;
        pressed = true;
        sink.button(PRIMARY, true);
    }

    private void reset() {
        pointer = -1;
        pressed = moved = false;
    }
}
