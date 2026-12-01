package github.paroj.dsub2000.view;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.AttributeSet;

import com.google.android.material.slider.Slider;

import java.util.Collections;
import java.util.List;

/**
 * Position slider that also shows which parts of a track are downloaded, as a thin line under
 * the track. Nothing extra is drawn once the whole track is available.
 */
public class AvailabilitySlider extends Slider {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float lineHeight;
    private final float gap;
    private List<long[]> ranges = Collections.emptyList();
    private long durationMs;

    public AvailabilitySlider(Context context) {
        this(context, null);
    }

    public AvailabilitySlider(Context context, AttributeSet attrs) {
        this(context, attrs, com.google.android.material.R.attr.sliderStyle);
    }

    public AvailabilitySlider(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;
        lineHeight = 2 * density;
        gap = 3 * density;
        paint.setStrokeCap(Paint.Cap.ROUND);
        paint.setStrokeWidth(lineHeight);
    }

    /**
     * @param ranges available time ranges in ms, sorted and merged
     * @param durationMs track length; 0 hides the indicator
     */
    public void setAvailableRanges(List<long[]> ranges, long durationMs) {
        if (durationMs == this.durationMs && sameRanges(ranges, this.ranges)) return;
        this.ranges = ranges;
        this.durationMs = durationMs;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (durationMs <= 0 || ranges.isEmpty() || coversAll()) return;
        float side = getTrackSidePadding();
        float width = getWidth() - 2 * side;
        if (width <= 0) return;
        ColorStateList tint = getTrackActiveTintList();
        paint.setColor(tint.getColorForState(getDrawableState(), tint.getDefaultColor()));
        paint.setAlpha(isEnabled() ? 160 : 80);
        float y = getHeight() / 2f + getTrackHeight() / 2f + gap + lineHeight / 2;
        for (long[] range : ranges) {
            float start = side + width * Math.max(0, range[0]) / durationMs;
            float end = side + width * Math.min(durationMs, range[1]) / durationMs;
            if (getLayoutDirection() == LAYOUT_DIRECTION_RTL) {
                float mirroredStart = getWidth() - end;
                end = getWidth() - start;
                start = mirroredStart;
            }
            canvas.drawLine(start, y, Math.max(start + 1, end), y, paint);
        }
    }

    private boolean coversAll() {
        long[] first = ranges.get(0);
        return ranges.size() == 1 && first[0] <= 500 && first[1] >= durationMs - 500;
    }

    private static boolean sameRanges(List<long[]> a, List<long[]> b) {
        if (a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            if (a.get(i)[0] != b.get(i)[0] || a.get(i)[1] != b.get(i)[1]) return false;
        }
        return true;
    }
}
