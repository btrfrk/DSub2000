/*
  This file is part of Subsonic.
	Subsonic is free software: you can redistribute it and/or modify
	it under the terms of the GNU General Public License as published by
	the Free Software Foundation, either version 3 of the License, or
	(at your option) any later version.
	Subsonic is distributed in the hope that it will be useful,
	but WITHOUT ANY WARRANTY; without even the implied warranty of
	MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See the
	GNU General Public License for more details.
	You should have received a copy of the GNU General Public License
	along with Subsonic. If not, see <http://www.gnu.org/licenses/>.
*/

package github.paroj.dsub2000.view;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.util.TypedValue;
import android.view.View;

import androidx.recyclerview.widget.RecyclerView;

import github.paroj.dsub2000.R;
import github.paroj.dsub2000.adapter.SectionAdapter;
import github.paroj.dsub2000.util.DrawableTint;

/**
 * Hairline between consecutive list rows. Only full width rows get one, so
 * grid cells are left alone, and it never touches a section header. It is
 * drawn inside the row's own bounds, so row heights do not change.
 */
public class ListDividerDecoration extends RecyclerView.ItemDecoration {
	private static final int INSET_DP = 16;

	private final Paint paint = new Paint();
	private final int thickness;
	private final int inset;

	public ListDividerDecoration(Context context) {
		paint.setColor(DrawableTint.getColorRes(context, R.attr.colorOutlineVariant));
		thickness = Math.max(1, dp(context, 1));
		inset = dp(context, INSET_DP);
	}

	private static int dp(Context context, int value) {
		return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value, context.getResources().getDisplayMetrics());
	}

	@Override
	public void onDraw(Canvas canvas, RecyclerView parent, RecyclerView.State state) {
		RecyclerView.Adapter adapter = parent.getAdapter();
		if(adapter == null) {
			return;
		}

		int fullWidth = parent.getWidth() - parent.getPaddingLeft() - parent.getPaddingRight();
		int itemCount = adapter.getItemCount();
		int baseAlpha = paint.getAlpha();

		for(int i = 0; i < parent.getChildCount(); i++) {
			View child = parent.getChildAt(i);
			if(child.getWidth() < fullWidth) {
				continue;
			}

			int position = parent.getChildAdapterPosition(child);
			if(position == RecyclerView.NO_POSITION || position >= itemCount - 1) {
				continue;
			}
			if(adapter.getItemViewType(position) == SectionAdapter.VIEW_TYPE_HEADER
					|| adapter.getItemViewType(position + 1) == SectionAdapter.VIEW_TYPE_HEADER) {
				continue;
			}

			float bottom = child.getBottom() + child.getTranslationY();
			paint.setAlpha((int) (baseAlpha * child.getAlpha()));
			canvas.drawRect(child.getLeft() + inset, bottom - thickness, child.getRight() - inset, bottom, paint);
		}
		paint.setAlpha(baseAlpha);
	}
}
