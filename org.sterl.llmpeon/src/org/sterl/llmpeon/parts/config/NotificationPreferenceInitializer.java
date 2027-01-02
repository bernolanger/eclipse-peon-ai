package org.sterl.llmpeon.parts.config;

import org.eclipse.core.runtime.preferences.AbstractPreferenceInitializer;
import org.eclipse.core.runtime.preferences.DefaultScope;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.sterl.llmpeon.parts.PeonConstants;
import org.sterl.llmpeon.parts.notifications.EventProfiles;

/**
 * Writes the default event-profile configuration ({@code event.profiles}) to the
 * DefaultScope — the same pattern as {@link McpPreferenceInitializer}. The InstanceScope
 * value is authoritative as soon as the user saved one (clean break, no merge).
 */
public class NotificationPreferenceInitializer extends AbstractPreferenceInitializer {

    @Override
    public void initializeDefaultPreferences() {
        IEclipsePreferences defaults = DefaultScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
        defaults.put(PeonConstants.PREF_EVENT_PROFILES, EventProfiles.defaultsJson());
    }
}
