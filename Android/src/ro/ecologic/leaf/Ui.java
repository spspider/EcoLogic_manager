package ro.ecologic.leaf;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

final class Ui {
    static final int GREEN = 0xff16845b;
    static final int INK = 0xff202d28;
    static final int MUTED = 0xff818b86;
    static final int LINE = 0xffedf1ee;
    private Ui() {}

    static int dp(Context context, int value) {
        return (int) (context.getResources().getDisplayMetrics().density * value + .5f);
    }

    static LinearLayout column(Context context) {
        LinearLayout view = new LinearLayout(context);
        view.setOrientation(LinearLayout.VERTICAL);
        return view;
    }

    static TextView text(Context context, String value, int size, int color) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(size);
        view.setTextColor(color);
        view.setTypeface(Typeface.create("sans-serif", Typeface.NORMAL));
        return view;
    }

    static GradientDrawable background(Context context, int color, int radius) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(context, radius));
        return shape;
    }

    static void touchBackground(View view, int normal, int radius) {
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {android.R.attr.state_pressed},
                background(view.getContext(), 0xffe6f3eb, radius));
        states.addState(new int[0], background(view.getContext(), normal, radius));
        view.setBackgroundDrawable(states);
    }

    static Button primary(Context context, String value) {
        Button button = new Button(context);
        button.setText(value);
        button.setTextSize(16);
        button.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        button.setTextColor(0xffffffff);
        StateListDrawable states = new StateListDrawable();
        states.addState(new int[] {-android.R.attr.state_enabled}, background(context, 0xffa4cbb6, 12));
        states.addState(new int[] {android.R.attr.state_pressed}, background(context, 0xff0c6c47, 12));
        states.addState(new int[0], background(context, GREEN, 12));
        button.setBackgroundDrawable(states);
        button.setPadding(dp(context, 16), 0, dp(context, 16), 0);
        button.setMinHeight(dp(context, 48));
        return button;
    }

    static final class Icon extends View {
        static final int PLUS = 0, MORE = 1, BACK = 2, LEAF = 3, ARROW = 4;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final int type;
        Icon(Context context, int type, String description) {
            super(context);
            this.type = type;
            setContentDescription(description);
            setFocusable(!description.isEmpty());
            if (description.isEmpty()) setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            touchBackground(this, 0xffffffff, 22);
        }
        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.save();
            canvas.translate(getWidth() / 2f, getHeight() / 2f);
            canvas.scale(getResources().getDisplayMetrics().density, getResources().getDisplayMetrics().density);
            paint.setColor(type == PLUS || type == LEAF ? GREEN : INK);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            if (type == PLUS) {
                canvas.drawLine(-8, 0, 8, 0, paint);
                canvas.drawLine(0, -8, 0, 8, paint);
            } else if (type == MORE) {
                paint.setStyle(Paint.Style.FILL);
                for (int y = -6; y <= 6; y += 6) canvas.drawCircle(0, y, 1.5f, paint);
            } else if (type == BACK || type == ARROW) {
                float direction = type == BACK ? -1 : 1;
                canvas.drawLine(-3 * direction, -6, 3 * direction, 0, paint);
                canvas.drawLine(3 * direction, 0, -3 * direction, 6, paint);
            } else {
                paint.setStyle(Paint.Style.FILL);
                paint.setColor(0xfff0f7f2);
                canvas.drawCircle(0, 0, 23, paint);
                paint.setColor(GREEN);
                Path leaf = new Path();
                leaf.moveTo(0, 7);
                leaf.cubicTo(-18, 8, -15, -6, -14, -13);
                leaf.cubicTo(-1, -12, 3, -5, 0, 7);
                leaf.moveTo(1, 3);
                leaf.cubicTo(-3, -9, 8, -16, 16, -14);
                leaf.cubicTo(16, -2, 11, 6, 1, 3);
                canvas.drawPath(leaf, paint);
                paint.setColor(0xffc4e7cd);
                paint.setStyle(Paint.Style.STROKE);
                paint.setStrokeWidth(1);
                canvas.drawLine(-1, 12, 9, -8, paint);
                canvas.drawLine(0, 6, -10, -7, paint);
            }
            canvas.restore();
        }
    }

    static final class Toggle extends CompoundButton {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        Toggle(Context context) { super(context); setButtonDrawable(null); }
        @Override protected void onMeasure(int width, int height) {
            setMeasuredDimension(dp(getContext(), 56), dp(getContext(), 44));
        }
        @Override protected void onDraw(Canvas canvas) {
            float scale = getResources().getDisplayMetrics().density;
            canvas.save();
            canvas.scale(scale, scale);
            paint.setColor(isChecked() ? GREEN : 0xffe0e6e2);
            if (!isEnabled()) paint.setAlpha(110);
            canvas.drawRoundRect(new RectF(3, 7, 53, 37), 15, 15, paint);
            paint.setColor(0xffffffff);
            canvas.drawCircle(isChecked() ? 38 : 18, 22, 12, paint);
            canvas.restore();
        }
        @Override public void setChecked(boolean value) { super.setChecked(value); invalidate(); }
    }

    static final class PullScroll extends ScrollView {
        private final float threshold;
        private float startX, startY;
        private boolean eligible, pulling;
        private Runnable refresh;
        PullScroll(Context context) {
            super(context);
            threshold = dp(context, 72);
            setFillViewport(true);
            setVerticalScrollBarEnabled(false);
        }
        void onRefresh(Runnable refresh) { this.refresh = refresh; }
        @Override public boolean onInterceptTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_DOWN) {
                startX = event.getX();
                startY = event.getY();
                eligible = refresh != null && getScrollY() == 0;
                pulling = false;
            } else if (event.getActionMasked() == MotionEvent.ACTION_MOVE && eligible) {
                float dy = event.getY() - startY;
                if (dy > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 2
                        && dy > Math.abs(event.getX() - startX)) {
                    pulling = true;
                    return true;
                }
            }
            return super.onInterceptTouchEvent(event);
        }
        @Override public boolean onTouchEvent(MotionEvent event) {
            if (event.getActionMasked() == MotionEvent.ACTION_MOVE && eligible) {
                float dy = event.getY() - startY;
                if (dy > ViewConfiguration.get(getContext()).getScaledTouchSlop() * 2
                        && dy > Math.abs(event.getX() - startX)) pulling = true;
            }
            if (eligible && pulling) {
                if (event.getActionMasked() == MotionEvent.ACTION_UP) {
                    pulling = false;
                    if (event.getY() - startY >= threshold && refresh != null) refresh.run();
                    return true;
                }
                if (event.getActionMasked() == MotionEvent.ACTION_CANCEL) { pulling = false; return true; }
                return true;
            }
            return super.onTouchEvent(event);
        }
    }
}
