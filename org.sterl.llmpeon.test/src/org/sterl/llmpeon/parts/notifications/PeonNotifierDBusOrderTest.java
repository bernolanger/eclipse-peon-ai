package org.sterl.llmpeon.parts.notifications;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

/**
 * Pins the runtime detection that lets {@link PeonNotifier} send {@code Notify} to ANY
 * Linux notification daemon: the two daemon families disagree on the argument order —
 * the freedesktop spec puts {@code replaces_id} first, KDE's plasmashell puts
 * {@code app_name} first — hardcoding either order breaks the other family. These tests
 * pin the detection's XML parsing against real-world exports and edge cases.
 *
 * <p>This is a fragment-host test: it may live in the mirrored package and call
 * the package-private {@code firstInArgType}.</p>
 */
public class PeonNotifierDBusOrderTest {

    /** The real QtDBus export of KDE Plasma's plasmashell, trimmed. */
    private static final String KDE_PLASMASHELL_XML = """
            <node>
              <interface name="org.freedesktop.Notifications">
                <method name="Notify">
                  <annotation value="QVariantMap" name="org.qtproject.QtDBus.QtTypeName.In6"/>
                  <arg direction="out" type="u"/>
                  <arg direction="in" type="s" name="app_name"/>
                  <arg direction="in" type="u" name="replaces_id"/>
                  <arg direction="in" type="s" name="app_icon"/>
                </method>
              </interface>
            </node>
            """;

    /** GDBus-style export (e.g. GNOME shell): name/type before direction. */
    private static final String GDBUS_STYLE_XML = """
            <node>
              <interface name="org.freedesktop.Notifications">
                <method name="Notify">
                  <arg name="replaces_id" type="u" direction="in"/>
                  <arg name="app_name" type="s" direction="in"/>
                  <arg name="app_icon" type="s" direction="in"/>
                </method>
              </interface>
            </node>
            """;

    // UC-EVENTHOOK-14
    @Test
    public void kdeExportWithAppNameFirstYieldsS() {
        // GIVEN the swapped KDE export (out-arg first, then app_name in)
        // THEN the first input arg is the app_name string → the swapped call order
        assertEquals("s", PeonNotifier.firstInArgType(KDE_PLASMASHELL_XML, "Notify"));
    }

    // UC-EVENTHOOK-15
    @Test
    public void specOrderWithReplacesIdFirstYieldsU() {
        // GIVEN a spec-order export
        // THEN the first input arg is the replaces_id uint32 → the spec call order
        assertEquals("u", PeonNotifier.firstInArgType(GDBUS_STYLE_XML, "Notify"));
    }

    // UC-EVENTHOOK-16
    @Test
    public void attributeNameOrderInsideATagDoesNotMatter() {
        // GIVEN an export whose <arg> tags write type before direction
        String xml = "<node><interface name=\"org.freedesktop.Notifications\">"
                + "<method name=\"Notify\">"
                + "<arg type=\"s\" name=\"app_name\" direction=\"in\"/>"
                + "</method></interface></node>";
        // THEN the input argument is still found and its type read
        assertEquals("s", PeonNotifier.firstInArgType(xml, "Notify"));
    }

    // UC-EVENTHOOK-17
    @Test
    public void missingMethodYieldsEmptyString() {
        // GIVEN introspection XML without a Notify method (e.g. a daemon that does
        // not implement Introspectable fully, or an unrelated interface)
        // THEN the detection yields "" → the caller falls back to spec order
        assertEquals("", PeonNotifier.firstInArgType(
                "<node><interface name=\"org.freedesktop.DBus\">"
                        + "<method name=\"Hello\"/></interface></node>", "Notify"));
    }

    // UC-EVENTHOOK-18
    @Test
    public void otherMethodsAreNotMistakenForNotify() {
        // GIVEN an interface where another method comes first and has input args
        String xml = "<node><interface name=\"org.freedesktop.Notifications\">"
                + "<method name=\"CloseNotification\">"
                + "<arg name=\"id\" type=\"u\" direction=\"in\"/>"
                + "</method>"
                + "<method name=\"Notify\">"
                + "<arg name=\"replaces_id\" type=\"u\" direction=\"in\"/>"
                + "</method></interface></node>";
        // THEN Notify's own first input arg is read, not CloseNotification's
        assertEquals("u", PeonNotifier.firstInArgType(xml, "Notify"));
    }
}
