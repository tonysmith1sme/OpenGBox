package com.tony.opengbox;

import android.content.ClipData;
import android.content.Intent;
import android.net.Uri;
import com.tony.opengbox.core.engine.systemservice.GuestShareChooser;
import org.junit.Test;
import static org.junit.Assert.*;

/** Pure routing checks. No external chooser, URI or target is ever opened. */
public final class GuestShareRouteTest {
    static Intent parse(android.content.Context context, Intent picker) {
        return GuestShareChooser.INSTANCE.request(picker, context);
    }

    private static Intent text() {
        return new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, "fixture");
    }

    private static Intent route(Intent intent) {
        return GuestShareChooser.INSTANCE.request(Intent.createChooser(intent, "Fixture"));
    }

    @Test public void textAndWebRequestsAreEligibleOnlyForUnqualifiedChoosers() {
        Intent target = text();
        assertNull(GuestShareChooser.INSTANCE.request(target));
        assertEquals("fixture", route(target).getStringExtra(Intent.EXTRA_TEXT));
        assertNull(target.getComponent());
        assertNull(target.getPackage());
        assertNotNull(route(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.invalid/"))));
        assertNull(route(target.setPackage("example.fixture")));
        assertNull(route(text().setClassName("example.fixture", "example.fixture.Page")));
        assertNull(route(new Intent(Intent.ACTION_VIEW, Uri.parse("content://example.invalid/example"))));
        assertNull(GuestShareChooser.INSTANCE.request(new Intent(Intent.ACTION_CHOOSER)));
    }

    @Test public void attachmentsAndExtendedChooserContractsStayWithThePlatform() {
        Uri uri = Uri.parse("content://example.invalid/attachment");
        assertNull(route(text().putExtra(Intent.EXTRA_STREAM, uri)));
        assertNull(route(text().setType("image/png")));
        assertNull(route(text().addFlags(Intent.FLAG_GRANT_WRITE_URI_PERMISSION)));
        assertNull(route(text().setAction(Intent.ACTION_SEND_MULTIPLE)));
        Intent clip = text();
        clip.setClipData(ClipData.newRawUri("fixture", uri));
        assertNull(route(clip));
        clip.setClipData(ClipData.newIntent("fixture", text()));
        assertNull(route(clip));
        Intent custom = Intent.createChooser(text(), "Fixture")
                .putExtra(Intent.EXTRA_INITIAL_INTENTS, new Intent[] { text() });
        assertNull(GuestShareChooser.INSTANCE.request(custom));
        assertTrue(custom.hasExtra(Intent.EXTRA_INITIAL_INTENTS));
    }
}
