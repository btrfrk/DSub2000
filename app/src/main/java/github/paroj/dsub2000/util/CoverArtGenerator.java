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

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/**
 * Deterministic, minimal procedural cover art for entries and folders without artwork.
 *
 * Renders directly onto an Android {@link Canvas} in a 0..100 normalized coordinate space
 * so tiles look crisp both at 40dp list size and full-screen Now Playing scale.
 */
public final class CoverArtGenerator {
	public enum Style {
		PIXEL_GRID("pixel_grid"),
		BAUHAUS("bauhaus"),
		PLAIN("plain");

		public final String key;

		Style(String key) {
			this.key = key;
		}

		public static Style fromKey(String key) {
			if (key != null) {
				for (Style s : values()) {
					if (s.key.equals(key)) {
						return s;
					}
				}
			}
			return PIXEL_GRID;
		}
	}

	public enum Palette {
		RISOGRAPH("risograph", RISOGRAPH_SETS),
		SWISS("swiss", SWISS_SETS),
		NORDIC("nordic", NORDIC_SETS),
		OBSIDIAN("obsidian", OBSIDIAN_SETS);

		public final String key;
		final int[][] sets;

		Palette(String key, int[][] sets) {
			this.key = key;
			this.sets = sets;
		}

		public static Palette fromKey(String key) {
			if (key != null) {
				for (Palette p : values()) {
					if (p.key.equals(key)) {
						return p;
					}
				}
			}
			return RISOGRAPH;
		}
	}

	// Each color set is 5 curated ARGB tones: { bg, c1, c2, c3, accent }
	private static final int[][] RISOGRAPH_SETS = {
		{ 0xFF1C213B, 0xFF5E72D9, 0xFF4EC2B0, 0xFF313B6B, 0xFFF2ECE1 }, // indigo / periwinkle / mint
		{ 0xFF173330, 0xFFE86A54, 0xFFF0B948, 0xFF2B5C56, 0xFFF2ECE1 }, // pine / coral / marigold
		{ 0xFF2D1D26, 0xFFD9668E, 0xFFEBB446, 0xFF5E3349, 0xFFF5EFE6 }, // espresso / rose / marigold
		{ 0xFFEFE9DD, 0xFF3454B8, 0xFFE36552, 0xFF47B5A5, 0xFF1F2438 }, // paper / cobalt / coral / mint
		{ 0xFF291E36, 0xFF9E70D6, 0xFFE8A64A, 0xFF4A3663, 0xFF50C2B5 }, // plum / lilac / amber / teal
		{ 0xFF1A2838, 0xFFE05A47, 0xFFF2C15A, 0xFF355070, 0xFFF4EFE6 }, // navy / vermilion / gold
		{ 0xFF1A3026, 0xFFEB7D63, 0xFF52B8C9, 0xFF345E4A, 0xFFF2ECE1 }, // forest / peach / cyan
		{ 0xFFEDE7DC, 0xFFC9475B, 0xFF2B8C82, 0xFFE3A842, 0xFF222533 }, // paper / crimson / teal / ochre
	};

	private static final int[][] SWISS_SETS = {
		{ 0xFF1D2A3A, 0xFF3B6496, 0xFFE8E1D3, 0xFF7EA4CC, 0xFFD14D38 }, // navy / steel / cream / vermilion
		{ 0xFFEAE3D5, 0xFF1F2329, 0xFF2E5E9E, 0xFFC8BFB0, 0xFFD9A036 }, // cream / ink / cobalt / ochre
		{ 0xFF261E1D, 0xFFC44B37, 0xFFD9A13B, 0xFF63382E, 0xFFEFE8DA }, // umber / vermilion / ochre / cream
		{ 0xFF1F382F, 0xFF386B58, 0xFFE6DFD1, 0xFF78A38F, 0xFFD4693B }, // forest / sage / cream / orange
		{ 0xFF222428, 0xFFD69F38, 0xFF4A5A70, 0xFF383C44, 0xFFC94A38 }, // charcoal / ochre / slate / red
		{ 0xFFECE6D8, 0xFFB83E32, 0xFF2B5947, 0xFFC7BEB0, 0xFF1D2024 }, // cream / crimson / forest / ink
		{ 0xFF212B36, 0xFF336194, 0xFFD46B3B, 0xFF5C758F, 0xFFEBE4D7 }, // slate / cobalt / orange / cream
		{ 0xFF301E26, 0xFFD49D3B, 0xFFE8E1D3, 0xFF633B4C, 0xFF4A78A8 }, // burgundy / ochre / cream / blue
	};

	private static final int[][] NORDIC_SETS = {
		{ 0xFF3A526B, 0xFF7FA7C7, 0xFFEAE4D8, 0xFF5A7A99, 0xFFDBB660 }, // slate / dusty sky / linen / ochre
		{ 0xFF354F42, 0xFF84AD94, 0xFFEBE5DA, 0xFF597D69, 0xFFCC6F52 }, // pine / sage / linen / terracotta
		{ 0xFF6E372B, 0xFFCC6E52, 0xFFE3BE6B, 0xFF9E513E, 0xFFF0EAE0 }, // rust / terracotta / butter / linen
		{ 0xFFE8E2D5, 0xFF384654, 0xFF7C9FB8, 0xFFC9C0B0, 0xFFCC6F52 }, // linen / charcoal / sky / terracotta
		{ 0xFF433A4F, 0xFF9E8EB8, 0xFFD69AA6, 0xFF6B5E7D, 0xFFECE6DC }, // plum / lavender / rose / linen
		{ 0xFF2E4C52, 0xFF73A8A8, 0xFFEAE4D8, 0xFF4E787D, 0xFFD9AE59 }, // petrol / sea glass / linen / ochre
		{ 0xFF424A36, 0xFF93A377, 0xFFECE6DA, 0xFF6B7558, 0xFFC77252 }, // olive / lichen / linen / clay
		{ 0xFFEBE5D8, 0xFF3B546B, 0xFF7FA389, 0xFFC8C0B2, 0xFFD9B057 }, // linen / slate / sage / ochre
	};

	private static final int[][] OBSIDIAN_SETS = {
		{ 0xFF171A21, 0xFF28364A, 0xFF3BC4CC, 0xFF1E4D59, 0xFFD9F0F2 }, // obsidian / slate / cyan
		{ 0xFF1B1A1D, 0xFF36333B, 0xFFF2A93B, 0xFF664C26, 0xFFF06055 }, // charcoal / amber / coral
		{ 0xFF1E171B, 0xFF472530, 0xFFEB5E55, 0xFF7A3746, 0xFFEFECE6 }, // wine / coral / bone
		{ 0xFF161D1A, 0xFF253D34, 0xFF92D462, 0xFF3B6651, 0xFFE8EDE6 }, // forest-black / lime-sage / bone
		{ 0xFF181724, 0xFF322D54, 0xFF9E74EB, 0xFF4F4685, 0xFF4CCAD1 }, // midnight / violet / cyan
		{ 0xFF161D20, 0xFF274247, 0xFFEBB84B, 0xFF4E5936, 0xFFECEAE2 }, // obsidian / teal / gold
		{ 0xFF161B24, 0xFF273A54, 0xFF5CA4E8, 0xFF2E5470, 0xFFF07B4A }, // slate / sky / tangerine
		{ 0xFF1E191C, 0xFF45283B, 0xFFE06398, 0xFF6B3654, 0xFF5CD4C4 }, // charcoal / magenta / mint
	};

	// 10 curated 5x5 systematic-color matrices (indices 0..4 -> bg, c1, c2, c3, accent).
	// Combined with 8 dihedral symmetries (4 rotations x mirror) for high visual variety.
	private static final int[][][] GRID_TEMPLATES = {
		// 0: Diagonal Paul Klee color-drift
		{
			{ 0, 0, 3, 1, 2 },
			{ 0, 3, 1, 1, 2 },
			{ 3, 1, 1, 2, 4 },
			{ 1, 1, 2, 2, 2 },
			{ 1, 2, 2, 0, 0 },
		},
		// 1: Architectural Mondrian cluster blocks
		{
			{ 1, 1, 1, 0, 0 },
			{ 1, 1, 1, 4, 0 },
			{ 3, 3, 2, 2, 2 },
			{ 0, 3, 2, 2, 2 },
			{ 0, 0, 2, 2, 1 },
		},
		// 2: Corner bloom / stepped wave
		{
			{ 4, 2, 1, 3, 0 },
			{ 2, 2, 1, 3, 0 },
			{ 1, 1, 1, 0, 0 },
			{ 3, 3, 0, 0, 3 },
			{ 0, 0, 0, 3, 1 },
		},
		// 3: Woven double-stripe + focal anchor
		{
			{ 0, 1, 0, 2, 2 },
			{ 0, 1, 3, 2, 2 },
			{ 3, 1, 4, 1, 3 },
			{ 2, 2, 3, 1, 0 },
			{ 2, 2, 0, 1, 0 },
		},
		// 4: Asymmetric horizon + vertical counter-band (Klee landscape)
		{
			{ 0, 0, 3, 1, 1 },
			{ 0, 3, 3, 1, 4 },
			{ 2, 2, 2, 1, 1 },
			{ 2, 2, 3, 0, 0 },
			{ 3, 1, 0, 0, 2 },
		},
		// 5: Stepped diagonal chevron
		{
			{ 1, 1, 0, 0, 3 },
			{ 3, 1, 1, 0, 0 },
			{ 2, 3, 4, 1, 0 },
			{ 2, 2, 3, 1, 1 },
			{ 0, 2, 2, 3, 1 },
		},
		// 6: Split-frame courtyard (nested asymmetric L-shapes)
		{
			{ 0, 0, 0, 3, 3 },
			{ 0, 1, 1, 1, 3 },
			{ 0, 1, 4, 2, 2 },
			{ 3, 1, 2, 2, 2 },
			{ 3, 3, 2, 0, 0 },
		},
		// 7: Dual opposing clusters
		{
			{ 1, 1, 3, 0, 0 },
			{ 1, 1, 3, 0, 0 },
			{ 3, 3, 0, 2, 2 },
			{ 0, 4, 2, 2, 2 },
			{ 0, 0, 2, 2, 3 },
		},
		// 8: Offset textile cross-weave
		{
			{ 0, 1, 0, 3, 3 },
			{ 2, 4, 2, 2, 0 },
			{ 0, 1, 0, 1, 0 },
			{ 3, 1, 3, 2, 2 },
			{ 3, 0, 3, 2, 2 },
		},
		// 9: Balanced woven tapestry
		{
			{ 0, 3, 1, 3, 0 },
			{ 3, 1, 2, 1, 3 },
			{ 1, 2, 4, 2, 1 },
			{ 0, 1, 2, 1, 0 },
			{ 0, 0, 1, 0, 0 },
		},
	};

	private static final int BAUHAUS_COUNT = 8;

	private CoverArtGenerator() {
	}

	/**
	 * Generates a deterministic square bitmap for the given seed, style, and palette.
	 */
	public static Bitmap generate(String seed, int size, Style style, Palette palette, int plainColor) {
		int safeSize = Math.max(1, size);
		Bitmap bitmap = Bitmap.createBitmap(safeSize, safeSize, Bitmap.Config.ARGB_8888);
		Canvas canvas = new Canvas(bitmap);
		draw(canvas, safeSize, seed, style, palette, plainColor);
		return bitmap;
	}

	/**
	 * Draws deterministic procedural cover art into a {@code size x size} region of {@code canvas}.
	 */
	public static void draw(Canvas canvas, int size, String seed, Style style, Palette palette, int plainColor) {
		if (style == Style.PLAIN) {
			canvas.drawColor(plainColor);
			return;
		}

		long hash = hashSeed(seed);
		int[] colors = selectColors(palette, hash);

		if (style == Style.BAUHAUS) {
			drawBauhaus(canvas, size, hash, colors);
		} else {
			drawPixelGrid(canvas, size, hash, colors);
		}
	}

	/**
	 * FNV-1a 64-bit hash with SplitMix64 avalanche finalization so even short or
	 * similar names (e.g. "Jazz", "Rock", "Disc 1", "Disc 2") spread evenly.
	 */
	static long hashSeed(String seed) {
		String normalized = (seed == null || seed.isEmpty()) ? "unknown" : seed.trim().toLowerCase(java.util.Locale.ROOT);
		long h = 0xcbf29ce484222325L;
		for (int i = 0; i < normalized.length(); i++) {
			h ^= normalized.charAt(i);
			h *= 0x100000001b3L;
		}
		// SplitMix64 finalizer
		h ^= (h >>> 30);
		h *= 0xbf58476d1ce4e5b9L;
		h ^= (h >>> 27);
		h *= 0x94d049bb133111ebL;
		h ^= (h >>> 31);
		return h;
	}

	static int[] selectColors(Palette palette, long hash) {
		int[][] sets = palette.sets;
		int idx = floorMod(hash, sets.length);
		int[] base = sets[idx];
		// Optionally swap c1 and c2 for double the effective palette variety while preserving bg & accent
		boolean swapMid = ((hash >>> 16) & 1L) != 0L;
		if (!swapMid) {
			return base;
		}
		return new int[] { base[0], base[2], base[1], base[3], base[4] };
	}

	/**
	 * Computes the 5x5 color matrix for a seed, style-independent of Android Canvas,
	 * exposed at package visibility for deterministic unit testing.
	 */
	static int[][] buildPixelGridColors(String seed, Palette palette) {
		long hash = hashSeed(seed);
		int[] colors = selectColors(palette, hash);
		int templateIdx = floorMod(hash >>> 8, GRID_TEMPLATES.length);
		int rot = floorMod(hash >>> 24, 4);
		boolean flipX = ((hash >>> 28) & 1L) != 0L;

		int[][] src = GRID_TEMPLATES[templateIdx];
		int[][] out = new int[5][5];
		for (int r = 0; r < 5; r++) {
			for (int c = 0; c < 5; c++) {
				int sc = flipX ? (4 - c) : c;
				int sr = r;
				int tr;
				int tc;
				switch (rot) {
					case 1:
						tr = sc;
						tc = 4 - sr;
						break;
					case 2:
						tr = 4 - sr;
						tc = 4 - sc;
						break;
					case 3:
						tr = 4 - sc;
						tc = sr;
						break;
					default:
						tr = sr;
						tc = sc;
						break;
				}
				out[tr][tc] = colors[src[r][c]];
			}
		}
		return out;
	}

	private static void drawPixelGrid(Canvas canvas, int size, long hash, int[] colors) {
		int templateIdx = floorMod(hash >>> 8, GRID_TEMPLATES.length);
		int rot = floorMod(hash >>> 24, 4);
		boolean flipX = ((hash >>> 28) & 1L) != 0L;
		int[][] src = GRID_TEMPLATES[templateIdx];

		Paint paint = new Paint();
		paint.setStyle(Paint.Style.FILL);
		// Disable anti-aliasing for integer-aligned huge pixel boundaries (razor sharp edges)
		paint.setAntiAlias(false);

		for (int r = 0; r < 5; r++) {
			for (int c = 0; c < 5; c++) {
				int sc = flipX ? (4 - c) : c;
				int sr = r;
				int tr;
				int tc;
				switch (rot) {
					case 1:
						tr = sc;
						tc = 4 - sr;
						break;
					case 2:
						tr = 4 - sr;
						tc = 4 - sc;
						break;
					case 3:
						tr = 4 - sc;
						tc = sr;
						break;
					default:
						tr = sr;
						tc = sc;
						break;
				}
				int left = Math.round(tc * size / 5.0f);
				int top = Math.round(tr * size / 5.0f);
				int right = Math.round((tc + 1) * size / 5.0f);
				int bottom = Math.round((tr + 1) * size / 5.0f);
				paint.setColor(colors[src[r][c]]);
				canvas.drawRect(left, top, right, bottom, paint);
			}
		}
	}

	private static void drawBauhaus(Canvas canvas, int size, long hash, int[] colors) {
		int variant = floorMod(hash >>> 8, BAUHAUS_COUNT);
		int rot = floorMod(hash >>> 24, 4) * 90;
		boolean flipX = ((hash >>> 28) & 1L) != 0L;

		int bg = colors[0];
		int c1 = colors[1];
		int c2 = colors[2];
		int c3 = colors[3];
		int acc = colors[4];

		Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
		paint.setStyle(Paint.Style.FILL);

		canvas.save();
		canvas.clipRect(0, 0, size, size);
		float half = size / 2.0f;
		canvas.translate(half, half);
		if (flipX) {
			canvas.scale(-1.0f, 1.0f);
		}
		canvas.rotate(rot);
		canvas.translate(-half, -half);
		float s = size / 100.0f;
		canvas.scale(s, s);

		// Ground
		paint.setColor(bg);
		canvas.drawRect(0, 0, 100, 100, paint);

		switch (variant) {
			case 0: {
				// Asymmetric Swiss quarter-arcs + floating accent sphere + bar
				paint.setColor(c1);
				canvas.drawArc(new RectF(-90, 10, 90, 190), -90, 90, true, paint);
				paint.setColor(c2);
				canvas.drawArc(new RectF(-52, 48, 52, 152), -90, 90, true, paint);
				paint.setColor(acc);
				canvas.drawCircle(75, 25, 14, paint);
				paint.setColor(c3);
				canvas.drawRect(61, 45, 89, 51, paint);
				break;
			}
			case 1: {
				// Constructivist vertical pillar + split sun + dot
				paint.setColor(c1);
				canvas.drawRect(0, 0, 34, 100, paint);
				paint.setColor(c2);
				canvas.drawRect(34, 54, 100, 100, paint);
				paint.setColor(acc);
				canvas.drawArc(new RectF(-2, 14, 70, 86), -90, 180, true, paint);
				paint.setColor(c1);
				canvas.drawCircle(74, 28, 11, paint);
				paint.setColor(c3);
				canvas.drawRect(0, 72, 34, 82, paint);
				break;
			}
			case 2: {
				// Bold diagonal wedges + Bauhaus target + corner block
				Path topTri = new Path();
				topTri.moveTo(0, 0);
				topTri.lineTo(100, 0);
				topTri.lineTo(0, 100);
				topTri.close();
				paint.setColor(c3);
				canvas.drawPath(topTri, paint);

				Path botTri = new Path();
				botTri.moveTo(100, 0);
				botTri.lineTo(100, 100);
				botTri.lineTo(32, 100);
				botTri.close();
				paint.setColor(c1);
				canvas.drawPath(botTri, paint);

				paint.setColor(c2);
				canvas.drawCircle(42, 46, 24, paint);
				paint.setColor(bg);
				canvas.drawCircle(42, 46, 10, paint);
				paint.setColor(acc);
				canvas.drawRect(64, 14, 86, 36, paint);
				break;
			}
			case 3: {
				// 2x2 Bauhaus tile — opposing quadrants, quarter-arcs & circles
				paint.setColor(c1);
				canvas.drawRect(0, 0, 50, 50, paint);
				paint.setColor(c3);
				canvas.drawRect(50, 50, 100, 100, paint);
				paint.setColor(c2);
				canvas.drawArc(new RectF(50, -50, 150, 50), 90, 90, true, paint);
				paint.setColor(acc);
				canvas.drawArc(new RectF(-50, 50, 50, 150), -90, 90, true, paint);
				paint.setColor(c2);
				canvas.drawCircle(25, 25, 11, paint);
				paint.setColor(bg);
				canvas.drawCircle(75, 75, 12, paint);
				break;
			}
			case 4: {
				// Rising arch + horizon bands
				paint.setColor(c3);
				canvas.drawRect(0, 0, 100, 34, paint);
				paint.setColor(c2);
				canvas.drawRect(0, 68, 100, 100, paint);
				paint.setColor(c1);
				canvas.drawArc(new RectF(14, 32, 86, 104), 180, 180, true, paint);
				paint.setColor(acc);
				canvas.drawArc(new RectF(32, 50, 68, 86), 180, 180, true, paint);
				paint.setColor(bg);
				canvas.drawRect(14, 80, 56, 88, paint);
				break;
			}
			case 5: {
				// Twin opposing semicircles + accent sphere
				paint.setColor(c3);
				canvas.drawRect(0, 0, 50, 100, paint);
				paint.setColor(c1);
				canvas.drawArc(new RectF(0, 0, 100, 100), 90, 180, true, paint);
				paint.setColor(c2);
				canvas.drawArc(new RectF(0, 16, 100, 116), -90, 180, true, paint);
				paint.setColor(acc);
				canvas.drawCircle(50, 30, 12, paint);
				break;
			}
			case 6: {
				// Stepped Bauhaus blocks + quarter circle + accent dot
				paint.setColor(c3);
				canvas.drawRect(0, 0, 100, 32, paint);
				paint.setColor(c1);
				canvas.drawRect(0, 32, 66, 66, paint);
				paint.setColor(c2);
				canvas.drawArc(new RectF(34, 32, 166, 164), 180, 90, true, paint);
				paint.setColor(acc);
				canvas.drawCircle(22, 82, 12, paint);
				paint.setColor(bg);
				canvas.drawRect(66, 12, 88, 20, paint);
				break;
			}
			default: {
				// Split geometric lens + diagonal contrast + bars
				Path tri = new Path();
				tri.moveTo(0, 0);
				tri.lineTo(100, 100);
				tri.lineTo(0, 100);
				tri.close();
				paint.setColor(c3);
				canvas.drawPath(tri, paint);

				paint.setColor(c1);
				canvas.drawArc(new RectF(16, 16, 84, 84), -45, 180, true, paint);
				paint.setColor(c2);
				canvas.drawArc(new RectF(16, 16, 84, 84), 135, 180, true, paint);
				paint.setColor(acc);
				canvas.drawCircle(50, 50, 13, paint);
				paint.setColor(c2);
				canvas.drawRect(72, 12, 88, 20, paint);
				break;
			}
		}

		canvas.restore();
	}

	private static int floorMod(long value, int modulus) {
		int r = (int) (value % modulus);
		return r < 0 ? r + modulus : r;
	}
}
