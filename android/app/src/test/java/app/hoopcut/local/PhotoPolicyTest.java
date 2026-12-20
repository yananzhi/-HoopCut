package app.hoopcut.local;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class PhotoPolicyTest {
    @Test public void merged42SecondsIsOverLimitButPerHitPasses() {
        PhotoPolicy.Check merged = PhotoPolicy.check(Collections.singletonList(new PhotoPolicy.Piece("集锦", 42.0)));
        assertFalse(merged.ok);
        assertEquals(30.0, merged.limit, 1e-9);
        assertEquals(1, merged.issues.size());
        assertEquals("集锦", merged.issues.get(0).label);
        assertEquals(42.0, merged.total, 1e-9);
        assertTrue(PhotoPolicy.overTitle(merged, false).contains("42 秒集锦超出当前配置"));
        assertTrue(PhotoPolicy.overTitle(merged, false).contains("30 秒"));
        assertFalse(PhotoPolicy.okText(Collections.emptyList(), merged, false, "张").length() > 0);

        PhotoPolicy.Check separate = PhotoPolicy.check(Arrays.asList(
                new PhotoPolicy.Piece("第 01 球", 9), new PhotoPolicy.Piece("第 02 球", 9),
                new PhotoPolicy.Piece("第 03 球", 9), new PhotoPolicy.Piece("第 04 球", 9),
                new PhotoPolicy.Piece("第 05 球", 9)));
        assertTrue(separate.ok);
        String ok = PhotoPolicy.okText(Arrays.asList(new PhotoPolicy.Piece("第 01 球", 9)), separate, true, "张");
        assertTrue(ok.contains("每球 9.0 秒"));
        assertTrue(ok.contains("均未超过当前配置 30 秒"));
        assertTrue(ok.contains("开发预览"));
    }

    @Test public void perHitOverLimitNamesTheHit() {
        PhotoPolicy.Piece[] pieces = {new PhotoPolicy.Piece("第 01 球", 9), new PhotoPolicy.Piece("第 02 球", 34)};
        PhotoPolicy.Check check = PhotoPolicy.check(Arrays.asList(pieces));
        assertFalse(check.ok);
        assertEquals("第 02 球", check.issues.get(0).label);
        assertEquals(34.0, check.issues.get(0).duration, 1e-9);
        assertTrue(PhotoPolicy.overTitle(check, true).contains("第 02 球 34 秒"));
    }

    @Test public void coverClampKeepsAwayFromFadeEdges() {
        assertEquals(6.5, PhotoPolicy.clampCover(6.5, 9.0), 1e-9);
        assertEquals(0.02, PhotoPolicy.clampCover(-5.0, 9.0), 1e-9);
        assertEquals(8.95, PhotoPolicy.clampCover(99.0, 9.0), 1e-9);
        assertEquals(0.95, PhotoPolicy.clampCover(1.0, 1.0), 1e-9);
        assertEquals(0.05, PhotoPolicy.clampCover(0.5, 0.1), 1e-9);
    }
}
