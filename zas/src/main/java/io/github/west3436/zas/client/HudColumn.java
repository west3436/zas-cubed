package io.github.west3436.zas.client;

/**
 * Where the atmosphere HUD's rows go on the screen, in GUI pixels (CLIENT-001): the alerts in a
 * column halfway up one edge, and the internals indicator where a full column of alerts doesn't
 * reach it, so that it doesn't move with their number (CLIENT-009).
 *
 * @param left whether it is at the left edge, with the readings to the right of their icons
 * @param iconX the left edge of the icons
 * @param alertsY the top of the first alert
 * @param internalsY the top of the internals indicator
 */
record HudColumn(boolean left, int iconX, int alertsY, int internalsY) {
    static final int ICON = 16;
    static final int ROW = ICON + 2;
    static final int MAX_ALERTS = 4;
    private static final int MARGIN = 2;
    private static final int GAP = 3;

    /**
     * The column on a screen.
     *
     * @param width the screen's width
     * @param height the screen's height
     * @param alerts how many alerts there are
     * @param offset how far down to move it, as far as the indicator and a full column still fit
     */
    static HudColumn on(int width, int height, int alerts, boolean left, int offset) {
        int top = height / 2 - MAX_ALERTS * ROW / 2 - ROW;
        int bottom = height / 2 + MAX_ALERTS * ROW / 2;
        int moved = Math.max(Math.min(offset, height - bottom), Math.min(-top, 0));
        return new HudColumn(
                left, left ? MARGIN : width - MARGIN - ICON, height / 2 - alerts * ROW / 2 + moved, top + moved);
    }

    /** The left edge of a reading of this width beside its icon. */
    int textX(int width) {
        return left ? iconX + ICON + GAP : iconX - GAP - width;
    }
}
