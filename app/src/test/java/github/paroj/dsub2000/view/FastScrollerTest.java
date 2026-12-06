package github.paroj.dsub2000.view;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import android.app.Activity;
import android.content.Context;
import android.os.SystemClock;
import android.view.LayoutInflater;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.annotation.NonNull;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowLooper;

import java.util.concurrent.TimeUnit;

import github.paroj.dsub2000.R;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class FastScrollerTest {

	private Context context;
	private FrameLayout container;
	private RecyclerView recyclerView;
	private LinearLayoutManager layoutManager;
	private FastScroller fastScroller;
	private View handle;

	@Before
	public void setUp() {
		Activity activity = Robolectric.buildActivity(Activity.class).setup().get();
		activity.setTheme(R.style.Theme_DSub2000_Light);
		context = activity;

		container = new FrameLayout(context);
		recyclerView = new RecyclerView(context);
		layoutManager = new LinearLayoutManager(context);
		recyclerView.setLayoutManager(layoutManager);
		recyclerView.setAdapter(new DummyAdapter(60));
		container.addView(recyclerView, new FrameLayout.LayoutParams(400, 600));

		fastScroller = new FastScroller(context);
		container.addView(fastScroller, new FrameLayout.LayoutParams(120, 600));

		activity.setContentView(container);
		layoutContainer();

		fastScroller.attachRecyclerView(recyclerView);
		handle = fastScroller.findViewById(R.id.fastscroller_handle);
	}

	private void layoutContainer() {
		int widthSpec = View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY);
		int heightSpec = View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY);
		container.measure(widthSpec, heightSpec);
		container.layout(0, 0, 400, 600);
	}

	@Test
	public void hiddenInitiallyAndIgnoresTouches() {
		assertEquals(View.INVISIBLE, fastScroller.getVisibility());
		assertFalse(dispatch(MotionEvent.ACTION_DOWN, handle.getX(), handle.getY()));
	}

	@Test
	public void ignoresTapsAwayFromHandleVerticallyOrHorizontally() {
		recyclerView.scrollBy(0, 50);
		assertEquals(View.VISIBLE, fastScroller.getVisibility());

		int positionBefore = layoutManager.findFirstVisibleItemPosition();

		// Tap along the right edge far below the handle: must not intercept or jump.
		assertFalse(dispatch(MotionEvent.ACTION_DOWN, handle.getX(), 550f));
		assertEquals(positionBefore, layoutManager.findFirstVisibleItemPosition());

		// Tap at the handle's Y, but well to the left of the handle's touch slop.
		assertFalse(dispatch(MotionEvent.ACTION_DOWN, handle.getX() - 40f, handle.getY() + handle.getHeight() / 2f));
		assertEquals(positionBefore, layoutManager.findFirstVisibleItemPosition());
	}

	@Test
	public void draggingHandleScrollsAndStaysVisibleUntilReleased() {
		recyclerView.scrollBy(0, 50);
		assertEquals(View.VISIBLE, fastScroller.getVisibility());

		float handleX = handle.getX() + handle.getWidth() / 2f;
		float handleY = handle.getY() + handle.getHeight() / 2f;

		assertTrue(dispatch(MotionEvent.ACTION_DOWN, handleX, handleY));
		assertTrue(dispatch(MotionEvent.ACTION_MOVE, handleX, 450f));
		layoutContainer();
		assertTrue("Dragging handle should scroll RecyclerView",
			layoutManager.findFirstVisibleItemPosition() > 10);

		// Even past the idle hide delay, an active drag keeps the handle visible.
		ShadowLooper.idleMainLooper(FastScroller.HANDLE_HIDE_DELAY_MS + 500, TimeUnit.MILLISECONDS);
		assertEquals(View.VISIBLE, fastScroller.getVisibility());

		assertTrue(dispatch(MotionEvent.ACTION_UP, handleX, 450f));

		// After releasing, the handle auto-hides once the idle delay + fade complete.
		ShadowLooper.idleMainLooper(FastScroller.HANDLE_HIDE_DELAY_MS + 500, TimeUnit.MILLISECONDS);
		assertEquals(View.INVISIBLE, fastScroller.getVisibility());
	}

	@Test
	public void autoHidesAfterScrollIdleAndReappearsOnScroll() {
		recyclerView.scrollBy(0, 50);
		assertEquals(View.VISIBLE, fastScroller.getVisibility());

		float handleX = handle.getX() + handle.getWidth() / 2f;
		float handleY = handle.getY() + handle.getHeight() / 2f;

		ShadowLooper.idleMainLooper(FastScroller.HANDLE_HIDE_DELAY_MS + 500, TimeUnit.MILLISECONDS);
		assertEquals(View.INVISIBLE, fastScroller.getVisibility());

		// Once hidden, even a tap at the handle's old position must pass through.
		assertFalse(dispatch(MotionEvent.ACTION_DOWN, handleX, handleY));

		// Scrolling again shows the handle again.
		recyclerView.scrollBy(0, 50);
		assertEquals(View.VISIBLE, fastScroller.getVisibility());
	}

	@Test
	public void artBearingListRowsMatchSongTrailingPadding() {
		LayoutInflater inflater = LayoutInflater.from(context);
		int expected = inflater.inflate(R.layout.song_list_item, null).getPaddingRight();
		assertTrue("Expected non-zero trailing padding on song_list_item", expected > 0);

		int[] layouts = {
			R.layout.album_list_item,
			R.layout.artist_list_item,
			R.layout.basic_art_item,
			R.layout.user_list_item
		};
		for(int layout : layouts) {
			View row = inflater.inflate(layout, null);
			assertEquals("Trailing padding mismatch for layout " + context.getResources().getResourceEntryName(layout),
				expected, row.getPaddingRight());
		}
	}

	private boolean dispatch(int action, float x, float y) {
		long now = SystemClock.uptimeMillis();
		MotionEvent event = MotionEvent.obtain(now, now, action, x, y, 0);
		try {
			return fastScroller.onTouchEvent(event);
		} finally {
			event.recycle();
		}
	}

	private static class DummyAdapter extends RecyclerView.Adapter<RecyclerView.ViewHolder> {
		private final int count;

		DummyAdapter(int count) {
			this.count = count;
		}

		@NonNull
		@Override
		public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
			View view = new View(parent.getContext());
			view.setLayoutParams(new RecyclerView.LayoutParams(
				ViewGroup.LayoutParams.MATCH_PARENT, 60));
			return new RecyclerView.ViewHolder(view) {};
		}

		@Override
		public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder, int position) {
		}

		@Override
		public int getItemCount() {
			return count;
		}
	}
}
