package ro.ecologic.leaf;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.os.Handler;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.SeekBar;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Locale;

final class Dashboard extends LinearLayout {
    interface Commands { void write(int index, int value); }
    private final Commands commands;
    private final Handler handler = new Handler();
    private final JSONObject config;
    private final int count;
    private final int[] types, defaults;
    private final double[] values;
    private final boolean[] available, pending, held;
    private final View[] controls;
    private final TextView[] readings;
    private final History[] histories;
    private boolean applying;
    private boolean touchClick;
    private boolean sliding;

    Dashboard(Context context, JSONObject config, Commands commands) throws JSONException {
        super(context);
        this.config = config;
        this.commands = commands;
        setOrientation(VERTICAL);
        JSONArray widgets = config.getJSONArray("widget");
        JSONArray names = config.getJSONArray("descr");
        count = config.optInt("numberChosed", widgets.length());
        if (count < 0 || count >= 127 || count > widgets.length() || count > names.length()) {
            throw new JSONException("Incomplete device controls.");
        }
        types = new int[count];
        defaults = new int[count];
        values = new double[count];
        available = new boolean[count];
        pending = new boolean[count];
        held = new boolean[count];
        controls = new View[count];
        readings = new TextView[count];
        histories = new History[count];
        JSONArray defaultValues = config.optJSONArray("defaultVal");
        for (int i = 0; i < count; i++) {
            types[i] = Protocol.widgetType(widgets.getString(i));
            defaults[i] = defaultValues == null ? 0 : defaultValues.optInt(i);
            addControl(i, names.getString(i));
        }
    }

    private void addControl(final int index, String name) {
        Context context = getContext();
        LinearLayout tile = Ui.column(context);
        tile.setPadding(Ui.dp(context, 4), Ui.dp(context, 20), Ui.dp(context, 4), Ui.dp(context, 20));
        LinearLayout row = new LinearLayout(context);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(context, name, 16, Ui.INK);
        row.addView(title, new LinearLayout.LayoutParams(0, -2, 1));
        tile.addView(row);
        readings[index] = Ui.text(context, "--", 26, Ui.GREEN);
        readings[index].setTag("reading:" + index);
        if (types[index] == 1) {
            final Ui.Toggle toggle = new Ui.Toggle(context);
            toggle.setContentDescription(name);
            toggle.setEnabled(false);
            toggle.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View view) {
                    if (applying || !available[index] || pending[index]) return;
                    pending[index] = true;
                    toggle.setEnabled(false);
                    commands.write(index, values[index] >= 1 ? 0 : 1);
                }
            });
            row.addView(toggle);
            controls[index] = toggle;
        } else if (types[index] == 2) {
            final Button button = Ui.primary(context, name);
            button.setEnabled(false);
            title.setVisibility(GONE);
            tile.addView(button, new LinearLayout.LayoutParams(-1, Ui.dp(context, 48)));
            button.setOnTouchListener(new OnTouchListener() {
                @Override public boolean onTouch(View view, MotionEvent event) {
                    if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                        press(index);
                        return true;
                    }
                    if (event.getActionMasked() == MotionEvent.ACTION_UP || event.getActionMasked() == MotionEvent.ACTION_CANCEL) {
                        release(index);
                        if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                            touchClick = true;
                            view.performClick();
                            touchClick = false;
                        }
                        return true;
                    }
                    return true;
                }
            });
            button.setOnClickListener(new OnClickListener() {
                @Override public void onClick(View view) {
                    if (touchClick) return;
                    press(index);
                    handler.postDelayed(new Runnable() {
                        @Override public void run() { release(index); }
                    }, 200);
                }
            });
            controls[index] = button;
        } else {
            tile.addView(readings[index]);
            if (types[index] == 3) {
                SeekBar slider = new SeekBar(context);
                slider.setMax(1024);
                slider.setEnabled(false);
                slider.setContentDescription(name);
                final boolean[] cancelled = {false};
                slider.setOnTouchListener(new OnTouchListener() {
                    @Override public boolean onTouch(View view, MotionEvent event) {
                        cancelled[0] = event.getActionMasked() == MotionEvent.ACTION_CANCEL;
                        return false;
                    }
                });
                slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
                    @Override public void onProgressChanged(SeekBar bar, int value, boolean user) {
                        if (user) readings[index].setText(String.valueOf(value));
                    }
                    @Override public void onStartTrackingTouch(SeekBar bar) { sliding = true; }
                    @Override public void onStopTrackingTouch(SeekBar bar) {
                        sliding = false;
                        if (cancelled[0]) { render(index); return; }
                        if (!available[index] || pending[index]) return;
                        pending[index] = true;
                        bar.setEnabled(false);
                        commands.write(index, bar.getProgress());
                    }
                });
                tile.addView(slider, new LinearLayout.LayoutParams(-1, Ui.dp(context, 44)));
                controls[index] = slider;
            } else if (types[index] == 4) {
                ProgressBar progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
                progress.setMax(1000);
                tile.addView(progress, new LinearLayout.LayoutParams(-1, Ui.dp(context, 14)));
                controls[index] = progress;
            } else if (types[index] == 5 || types[index] == 7) {
                histories[index] = new History(context);
                tile.addView(histories[index], new LinearLayout.LayoutParams(-1, Ui.dp(context, 130)));
            }
        }
        if (controls[index] != null) controls[index].setTag("control:" + index);
        addView(tile, new LinearLayout.LayoutParams(-1, -2));
        View divider = new View(context);
        divider.setBackgroundColor(Ui.LINE);
        addView(divider, new LinearLayout.LayoutParams(-1, Ui.dp(context, 1)));
    }

    void update(JSONArray states) {
        applying = true;
        try {
            for (int i = 0; i < count; i++) {
                double value = states.optDouble(i, Double.NaN);
                available[i] = !Double.isNaN(value) && !Double.isInfinite(value);
                pending[i] = false;
                if (available[i]) values[i] = value;
                render(i);
                if (available[i] && histories[i] != null) histories[i].append(value);
            }
        } finally { applying = false; }
    }

    void confirmed(int index, double value) {
        if (index < 0 || index >= count || Double.isNaN(value) || Double.isInfinite(value)) {
            throw new IllegalArgumentException("Invalid device command response.");
        }
        values[index] = value;
        available[index] = true;
        pending[index] = false;
        applying = true;
        try { render(index); } finally { applying = false; }
    }

    void failed(int index) {
        pending[index] = false;
        render(index);
    }

    private void render(int index) {
        readings[index].setText(available[index] ? number(values[index]) : "--");
        View control = controls[index];
        if (control == null) return;
        control.setEnabled(available[index] && !pending[index]);
        if (control instanceof Ui.Toggle) {
            ((Ui.Toggle) control).setChecked(available[index]
                    && ((values[index] >= 1) != (defaults[index] != 0)));
        } else if (control instanceof SeekBar) {
            ((SeekBar) control).setProgress((int) Math.max(0, Math.min(1024, values[index])));
        } else if (control instanceof ProgressBar) {
            double min = 0, max = 1024;
            JSONArray pins = config.optJSONArray("pin");
            if (pins != null && pins.optInt(index) == 17) {
                double divider = config.optDouble("aDiv", 1);
                min = config.optDouble("aSusbt", 0);
                max = 1024 / (divider == 0 ? 1 : divider) - min;
            }
            ((ProgressBar) control).setProgress(available[index] && max > min
                    ? (int) Math.max(0, Math.min(1000, (values[index] - min) * 1000 / (max - min))) : 0);
        }
    }

    private void press(final int index) {
        if (held[index] || !available[index]) return;
        held[index] = true;
        controls[index].setPressed(true);
        commands.write(index, defaults[index] ^ 1);
        handler.postDelayed(new Runnable() {
            @Override public void run() { release(index); }
        }, 10000);
    }

    private void release(int index) {
        if (!held[index]) return;
        held[index] = false;
        controls[index].setPressed(false);
        commands.write(index, defaults[index]);
    }

    boolean holding() {
        if (sliding) return true;
        for (boolean pressed : held) if (pressed) return true;
        return false;
    }

    void releaseAll() {
        sliding = false;
        for (int i = 0; i < count; i++) release(i);
        handler.removeCallbacksAndMessages(null);
    }

    private static String number(double value) {
        return value == Math.rint(value) ? String.format(Locale.US, "%.0f", value)
                : String.format(Locale.US, "%.2f", value);
    }

    private static final class History extends View {
        private final ArrayList<Double> samples = new ArrayList<Double>();
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        History(Context context) { super(context); setContentDescription("Live history"); }
        void append(double value) {
            samples.add(value);
            if (samples.size() > 100) samples.remove(0);
            invalidate();
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float width = getWidth(), height = getHeight() - 12;
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1);
            paint.setColor(Ui.LINE);
            for (int i = 1; i < 4; i++) canvas.drawLine(0, height * i / 4, width, height * i / 4, paint);
            if (samples.isEmpty()) return;
            double min = java.util.Collections.min(samples), max = java.util.Collections.max(samples);
            double span = Math.max(.1, max - min);
            Path line = new Path();
            for (int i = 0; i < samples.size(); i++) {
                float x = samples.size() == 1 ? width / 2 : width * i / (samples.size() - 1);
                float y = (float) (height - 8 - (samples.get(i) - min + span * .1) * (height - 16) / (span * 1.2));
                if (i == 0) line.moveTo(x, y); else line.lineTo(x, y);
                if (samples.size() == 1) {
                    paint.setColor(Ui.GREEN);
                    canvas.drawCircle(x, y, Ui.dp(getContext(), 2), paint);
                }
            }
            paint.setStrokeWidth(Ui.dp(getContext(), 2));
            paint.setColor(Ui.GREEN);
            canvas.drawPath(line, paint);
        }
    }
}
