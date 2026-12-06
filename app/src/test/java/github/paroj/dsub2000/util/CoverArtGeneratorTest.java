package github.paroj.dsub2000.util;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;

import android.graphics.Bitmap;
import android.graphics.Color;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

import github.paroj.dsub2000.domain.MusicDirectory;

@RunWith(RobolectricTestRunner.class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = 34)
public class CoverArtGeneratorTest {

	@Test
	public void defaultsArePixelGridAndRisograph() {
		assertEquals(CoverArtGenerator.Style.PIXEL_GRID, CoverArtGenerator.Style.fromKey(null));
		assertEquals(CoverArtGenerator.Style.PIXEL_GRID, CoverArtGenerator.Style.fromKey("unknown"));
		assertEquals(CoverArtGenerator.Palette.RISOGRAPH, CoverArtGenerator.Palette.fromKey(null));
		assertEquals(CoverArtGenerator.Palette.RISOGRAPH, CoverArtGenerator.Palette.fromKey("unknown"));
	}

	@Test
	public void seedHashIsDeterministicAndNormalized() {
		assertEquals(CoverArtGenerator.hashSeed("Jazz"), CoverArtGenerator.hashSeed("  jazz  "));
		assertNotEquals(CoverArtGenerator.hashSeed("Jazz"), CoverArtGenerator.hashSeed("Rock"));
		assertNotEquals(CoverArtGenerator.hashSeed("Disc 1"), CoverArtGenerator.hashSeed("Disc 2"));
	}

	@Test
	public void pixelGridUsesCuratedPaletteAndVariesAcrossFolders() {
		int[][] ambient = CoverArtGenerator.buildPixelGridColors("Ambient", CoverArtGenerator.Palette.RISOGRAPH);
		int[][] ambientAgain = CoverArtGenerator.buildPixelGridColors("Ambient", CoverArtGenerator.Palette.RISOGRAPH);
		int[][] jazz = CoverArtGenerator.buildPixelGridColors("Jazz", CoverArtGenerator.Palette.RISOGRAPH);

		assertEquals(5, ambient.length);
		for (int r = 0; r < 5; r++) {
			assertArrayEquals(ambient[r], ambientAgain[r]);
		}
		assertTrue(!Arrays.deepEquals(ambient, jazz));

		Set<Integer> distinctColors = new HashSet<>();
		for (int[] row : ambient) {
			for (int c : row) {
				assertEquals("Color must be fully opaque", 0xFF, Color.alpha(c));
				distinctColors.add(c);
			}
		}
		assertTrue("Expected multi-color 5x5 grid, got " + distinctColors.size(), distinctColors.size() >= 4);
	}

	@Test
	public void generateRendersAllStyleAndPaletteCombinations() {
		int plain = 0xFF292A2E;
		for (CoverArtGenerator.Style style : CoverArtGenerator.Style.values()) {
			for (CoverArtGenerator.Palette palette : CoverArtGenerator.Palette.values()) {
				Bitmap small = CoverArtGenerator.generate("Post-Rock", 40, style, palette, plain);
				assertEquals(40, small.getWidth());
				assertEquals(40, small.getHeight());

				Bitmap large = CoverArtGenerator.generate("Post-Rock", 200, style, palette, plain);
				assertEquals(200, large.getWidth());
				assertEquals(200, large.getHeight());

				Set<Integer> sampled = sampleColors(large);
				if (style == CoverArtGenerator.Style.PLAIN) {
					assertEquals(1, sampled.size());
					assertTrue(sampled.contains(plain));
				} else {
					assertTrue("Style " + style + "/" + palette + " should render multiple colors",
						sampled.size() >= 3);
				}
			}
		}
	}

	@Test
	public void imageLoaderSeedUsesFolderTitleAndArtistAlbum() {
		MusicDirectory.Entry folder = new MusicDirectory.Entry();
		folder.setId("dir-1");
		folder.setTitle("Electronic");
		folder.setDirectory(true);
		assertEquals("Electronic", ImageLoader.getSeed(folder));

		MusicDirectory.Entry album = new MusicDirectory.Entry();
		album.setId("alb-1");
		album.setArtist("Boards of Canada");
		album.setAlbum("Geogaddi");
		assertEquals("Boards of Canada / Geogaddi", ImageLoader.getSeed(album));

		assertEquals("unknown", ImageLoader.getSeed(null));
	}

	private static Set<Integer> sampleColors(Bitmap bitmap) {
		Set<Integer> colors = new HashSet<>();
		int step = Math.max(1, bitmap.getWidth() / 10);
		for (int y = step / 2; y < bitmap.getHeight(); y += step) {
			for (int x = step / 2; x < bitmap.getWidth(); x += step) {
				colors.add(bitmap.getPixel(x, y));
			}
		}
		return colors;
	}
}
