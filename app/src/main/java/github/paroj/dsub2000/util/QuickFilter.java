/*
 This file is part of Subsonic.

 Subsonic is free software: you can redistribute it and/or modify
 it under the terms of the GNU General Public License as published by
 the Free Software Foundation, either version 3 of the License, or
 (at your option) any later version.

 Subsonic is distributed in the hope that it will be useful,
 but WITHOUT ANY WARRANTY; without even the implied warranty of
 MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 GNU General Public License for more details.

 You should have received a copy of the GNU General Public License
 along with Subsonic.  If not, see <http://www.gnu.org/licenses/>.
 */

package github.paroj.dsub2000.util;

import android.text.Editable;
import android.text.TextWatcher;
import android.view.View;
import android.widget.EditText;

import androidx.recyclerview.widget.RecyclerView;

import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

import github.paroj.dsub2000.R;
import github.paroj.dsub2000.adapter.SectionAdapter;

/**
 * Filter-as-you-type over the entries of the list currently shown.
 *
 * Matching is forgiving on purpose, for folder names such as
 * "arrau,claudio-beethoven_-_piano_sonatas": case and accents are ignored,
 * '_', '-', ',' and '.' count as spaces, and every word typed must occur
 * somewhere in the name ("beethoven arrau" matches the example).
 */
public final class QuickFilter {
	private static final Pattern MARKS = Pattern.compile("\\p{M}+");
	private static final Pattern SEPARATORS = Pattern.compile("[\\s_,.\\-]+");

	private QuickFilter() {}

	public static String normalize(String s) {
		if(s == null) {
			return "";
		}
		String n = Normalizer.normalize(s, Normalizer.Form.NFD);
		n = MARKS.matcher(n).replaceAll("");
		n = SEPARATORS.matcher(n.toLowerCase(Locale.ROOT)).replaceAll(" ");
		return n.trim();
	}

	/** @param tokens the normalized query split on spaces, non-empty */
	public static boolean matches(String text, String[] tokens) {
		String n = normalize(text);
		for(String token: tokens) {
			if(!n.contains(token)) {
				return false;
			}
		}
		return true;
	}

	/** Show the filter field of a list fragment and filter its recycler's adapter. */
	public static void enable(View rootView) {
		final EditText field = rootView.findViewById(R.id.fragment_filter);
		final RecyclerView recyclerView = rootView.findViewById(R.id.fragment_recycler);
		if(field == null || recyclerView == null) {
			return;
		}
		field.setVisibility(View.VISIBLE);
		field.addTextChangedListener(new TextWatcher() {
			@Override
			public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

			@Override
			public void onTextChanged(CharSequence s, int start, int before, int count) {}

			@Override
			public void afterTextChanged(Editable s) {
				apply(recyclerView, s.toString());
				recyclerView.scrollToPosition(0);
			}
		});
	}

	/** Re-apply the field's query after the fragment set a new adapter. */
	public static void reapply(View rootView) {
		if(rootView == null) {
			return;
		}
		EditText field = rootView.findViewById(R.id.fragment_filter);
		RecyclerView recyclerView = rootView.findViewById(R.id.fragment_recycler);
		if(field != null && recyclerView != null && field.getVisibility() == View.VISIBLE) {
			apply(recyclerView, field.getText().toString());
		}
	}

	private static void apply(RecyclerView recyclerView, String query) {
		RecyclerView.Adapter adapter = recyclerView.getAdapter();
		if(adapter instanceof SectionAdapter) {
			((SectionAdapter) adapter).setFilter(query);
		}
	}
}
