package com.gathin.tvhome;

import android.app.Activity;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;

/**
 * Left of Home, under the clock: one match at a time (live, coming up, or just finished) with its time
 * or score, changing every 15 seconds. Takes no focus, so the D-pad is unaffected.
 */
final class FootballCard extends LinearLayout {
    private static final long ROTATE_MS = 15_000L;
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("EEE d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter SHORT_DAY = DateTimeFormatter.ofPattern("d MMM", Locale.ENGLISH);
    private static final DateTimeFormatter HOUR = DateTimeFormatter.ofPattern("HH:mm", Locale.ENGLISH);

    private final Handler handler = new Handler(Looper.getMainLooper());
    private final TextView title, line;
    private int index = -1;

    private final Runnable step = new Runnable() {
        @Override
        public void run() {
            refreshIfDue();
            next();
            handler.postDelayed(this, ROTATE_MS);
        }
    };

    static void attach(Activity activity, FrameLayout root) {
        FrameLayout.LayoutParams lp = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT,
                FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.START | Gravity.TOP);
        lp.leftMargin = dp(activity, 55);
        lp.topMargin = Math.round(0.25f * activity.getResources().getDisplayMetrics().heightPixels);
        root.addView(new FootballCard(activity), lp);
    }

    private static int dp(Context c, float v) {
        return Math.round(v * c.getResources().getDisplayMetrics().density);
    }

    private FootballCard(Context ctx) {
        super(ctx);
        setOrientation(VERTICAL);
        setFocusable(false);
        setFocusableInTouchMode(false);
        setVisibility(INVISIBLE);

        title = new OutlineText(ctx);
        title.setTextSize(22);
        title.setTextColor(0xFFFFFFFF);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setMaxWidth(dp(ctx, 255));
        addView(title, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

        line = new OutlineText(ctx);
        line.setTextSize(12);
        line.setTextColor(0xE6FFFFFF);
        line.setLetterSpacing(0.08f);
        line.setSingleLine(true);
        line.setEllipsize(TextUtils.TruncateAt.END);
        line.setMaxWidth(dp(ctx, 255));
        LayoutParams lp = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, 6);
        addView(line, lp);
    }

    @Override
    protected void onAttachedToWindow() {
        super.onAttachedToWindow();
        if (getWindowVisibility() == VISIBLE) start();
    }

    @Override
    protected void onWindowVisibilityChanged(int visibility) {
        super.onWindowVisibilityChanged(visibility);
        if (visibility == VISIBLE) start();
        else handler.removeCallbacks(step);
    }

    @Override
    protected void onDetachedFromWindow() {
        handler.removeCallbacks(step);
        super.onDetachedFromWindow();
    }

    private void start() {
        handler.removeCallbacks(step);
        handler.post(step);
    }

    private void refreshIfDue() {
        if (!Football.claim()) return;
        new Thread(() -> {
            Football.refresh();
            handler.post(() -> {
                if (index < 0) next();   // the first data: show it now rather than at the next tick
            });
        }, "football").start();
    }

    /** Shows the next match; the old one fades out and the new one fades in. */
    private void next() {
        List<Football.Match> list = Football.matches();
        if (list.isEmpty()) {
            setVisibility(INVISIBLE);
            return;
        }
        setVisibility(VISIBLE);
        boolean first = index < 0;
        index = (index + 1) % list.size();
        final Football.Match m = list.get(index);
        if (first) {
            bind(m);
            setAlpha(1f);
            return;
        }
        animate().cancel();
        animate().alpha(0f).setDuration(150).withEndAction(() -> {
            bind(m);
            animate().alpha(1f).setDuration(250).start();
        }).start();
    }

    private void bind(Football.Match m) {
        ZonedDateTime when = Instant.ofEpochMilli(m.startMs).atZone(ZoneId.systemDefault());
        LocalDate today = LocalDate.now();
        LocalDate day = when.toLocalDate();
        if ("in".equals(m.state) || "post".equals(m.state)) {
            title.setText(m.home + "  " + m.homeScore + " \u2013 " + m.awayScore + "  " + m.away);
        } else {
            title.setText(m.home + " v " + m.away);
        }
        if ("in".equals(m.state)) {
            line.setTextColor(0xFFFF6B6B);
            line.setText("LIVE" + (m.detail.isEmpty() ? "" : " " + m.detail) + " \u00B7 " + m.league);
        } else if ("post".equals(m.state)) {
            line.setTextColor(0xE6FFFFFF);
            String when2 = day.equals(today) ? "TODAY" : SHORT_DAY.format(when).toUpperCase(Locale.ENGLISH);
            line.setText("FULL TIME \u00B7 " + when2 + " \u00B7 " + m.league);
        } else {
            line.setTextColor(0xE6FFFFFF);
            String label = day.equals(today) ? "TODAY"
                    : day.equals(today.plusDays(1)) ? "TOMORROW"
                    : DAY.format(when).toUpperCase(Locale.ENGLISH);
            line.setText(label + " \u00B7 " + HOUR.format(when) + " \u00B7 " + m.league);
        }
    }
}
