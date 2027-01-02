package org.sterl.llmpeon.parts;

import java.util.List;
import java.util.function.Consumer;

import org.eclipse.core.runtime.ILog;
import org.eclipse.core.runtime.Platform;
import org.eclipse.core.runtime.preferences.IEclipsePreferences;
import org.eclipse.core.runtime.preferences.InstanceScope;
import org.eclipse.e4.ui.model.application.MApplication;
import org.eclipse.e4.ui.model.application.commands.MCommand;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.model.application.ui.menu.MHandledToolItem;
import org.eclipse.e4.ui.model.application.ui.menu.MMenu;
import org.eclipse.e4.ui.model.application.ui.menu.MMenuFactory;
import org.eclipse.e4.ui.model.application.ui.menu.MToolItem;
import org.eclipse.e4.ui.model.application.ui.menu.MToolBar;
import org.eclipse.e4.ui.services.IServiceConstants;
import org.eclipse.jface.text.ITextSelection;
import org.eclipse.jface.viewers.ISelection;
import org.eclipse.swt.SWT;
import org.eclipse.swt.events.SelectionListener;
import org.eclipse.swt.widgets.Composite;
import org.eclipse.swt.widgets.Menu;
import org.eclipse.swt.widgets.MenuItem;
import org.jspecify.annotations.Nullable;
import org.osgi.framework.FrameworkUtil;
import org.osgi.framework.ServiceRegistration;
import org.sterl.llmpeon.context.UserContext;
import org.sterl.llmpeon.mcp.DefaultCodegraphProbe;
import org.sterl.llmpeon.parts.ai.ChatWindowServices;
import org.sterl.llmpeon.parts.ai.CodegraphConnectionService;
import org.sterl.llmpeon.parts.notifications.EventProfiles;
import org.sterl.llmpeon.parts.notifications.UserActivityTracker;
import org.sterl.llmpeon.parts.shared.EclipseUiUtil;
import org.sterl.llmpeon.parts.shared.ImageUtil;
import org.sterl.llmpeon.parts.tab.ChatSessionPanel;
import org.sterl.llmpeon.parts.tab.ChatTabbedPane;
import org.sterl.llmpeon.parts.tab.ChatTabs;
import org.sterl.llmpeon.parts.tools.memory.WorkspaceMemoryTool;
import org.sterl.llmpeon.parts.widget.AgentMemoryDialog;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import jakarta.inject.Inject;
import jakarta.inject.Named;

/**
 * The single E4 chat view (issue #190): a thin host — E4 lifecycle and the Eclipse selection
 * injection — on top of the {@link ChatTabbedPane}. Every tab is one
 * {@link ChatSessionPanel} with its own {@code PeonAiService}; selection events fan out to ALL
 * panels because the workspace context is shared while each tab's tools wire the project
 * themselves.
 *
 * <p>The host also owns the per-workbench {@link ChatTabs} registry (GR-4: the instance-based
 * replacement of the static service handle) and publishes it as an OSGi service so the JFace
 * preference pages — which have no injection point — can reach the active tab's service.</p>
 *
 * <p>And it owns the window-scoped objects, carried as one {@link ChatWindowServices}: the single
 * guideline store — guidelines are workspace knowledge, so the host creates one store, hands it to
 * every tab and is the only thing the Agent Memory button reads and writes (R-AMD-3, ADR-0087,
 * org.sterl.llmpeon/docs/agent-memory-dialog.md) — and the single codegraph connection (R-SC-1,
 * org.sterl.llmpeon/docs/tabs/shared-connections.md). The registry answers "which tab is active" for
 * the config pages, never "who owns the window's objects".</p>
 */
public class AIChatView {

    private static final ILog LOG = Platform.getLog(AIChatView.class);

    /** One button of the view toolbar: its model ids, its tooltip and its theme icon pair. */
    private record ToolButton(String itemId, String commandId, String tooltip, String lightIcon, String darkIcon) {
    }

    /**
     * Strip order is the SOLL (R-TABS-10): the event-profile quick switcher first, Agent Memory
     * second, the new-tab action at its end.
     */
    private static final ToolButton EVENT_PROFILE_BUTTON = new ToolButton(
            "org.sterl.llmpeon.toolbar.chat.eventProfile",
            "org.sterl.llmpeon.command.switchEventProfile",
            "Switch the active event profile",
            ImageUtil.EVENT_HOOKS, ImageUtil.EVENT_HOOKS_DARK);
    private static final ToolButton AGENT_MEMORY_BUTTON = new ToolButton(
            "org.sterl.llmpeon.toolbar.chat.agentMemory",
            "org.sterl.llmpeon.command.showAgentMemory",
            "Show what the agent remembers (Agent Memory)",
            ImageUtil.BRAIN, ImageUtil.BRAIN_DARK);
    private static final ToolButton NEW_CHAT_TAB_BUTTON = new ToolButton(
            "org.sterl.llmpeon.toolbar.chat.newTab",
            "org.sterl.llmpeon.command.newChatTab",
            "New chat tab",
            ImageUtil.ADD_NEW_TAB, ImageUtil.ADD_NEW_TAB_DARK);

    /** Supplies the dialog shell; set by {@code createPartControl}, read on the UI thread. */
    private volatile Composite parent;

    /**
     * The quick switcher's model menu — carries the live SWT menu in its transient widget slot
     * (not persisted, so it is re-set on every view creation). A tool item WITH a menu renders as
     * {@code SWT.DROP_DOWN}: the arrow, and the renderer opens the menu anchored below the button.
     */
    private MMenu eventProfileMenu;

    /** The live SWT menu of the quick switcher; refilled in place, disposed with the view. */
    private Menu eventProfileWidget;

    /**
     * The quick switcher's refresh hook for changes made OUTSIDE the view: the preference
     * page's OK/Apply saves the {@code event.profiles} node, and equinox fires every
     * {@link IEclipsePreferences.IPreferenceChangeListener} registered on that node when a
     * value changes — so the menu/label hear about new, renamed or removed profiles without
     * needing a focus or activation event. (An {@code @Focus} lifecycle method would be dead
     * code here: e4's PartRenderingEngine.focusGui invokes {@code @Focus} for CONTRIBUTIONS
     * only, never for a part's service object — verified in the 4.42 sources.) The refresh is
     * DEFERRED via asyncExec: the menu may still be up — its renderer pumps the event loop
     * until the menu closes, the same contract as {@link #switchEventProfile}.
     */
    private final IEclipsePreferences.IPreferenceChangeListener profilesChangeListener =
            event -> {
                if (!PeonConstants.PREF_EVENT_PROFILES.equals(event.getKey())) return;
                if (parent == null) return;
                var display = parent.getDisplay();
                if (display == null || display.isDisposed()) return;
                display.asyncExec(() -> {
                    if (parent == null || parent.isDisposed()) return;
                    refreshEventProfileButton();
                    if (eventProfileWidget != null && !eventProfileWidget.isDisposed()) {
                        fillEventProfileWidget(eventProfileWidget);
                    }
                });
            };

    @Inject
    @org.eclipse.e4.core.di.annotations.Optional
    private MPart part;

    @Inject
    @org.eclipse.e4.core.di.annotations.Optional
    private MApplication application;

    private ChatTabbedPane tabbedPane;
    private ChatTabs chatTabs;
    private ServiceRegistration<ChatTabs> registration;

    /**
     * The window-scoped objects, created in {@code createPartControl} and shared by identity with
     * every tab: one guideline store (R-AMD-3) and one codegraph connection (R-SC-1). Never a copy —
     * a second store over the same stored value would write its stale list back and resurrect what
     * another tab forgot (ADR-0087), and a second connection would open a second server for the
     * same workDir (R-CG-4). This host is the only reader and the only one allowed to close it.
     */
    private ChatWindowServices windowServices;

    @PostConstruct
    public void createPartControl(Composite parent) {
        this.parent = parent;
        ensureChatToolbar();
        // the user just interacted with the UI — start tracking Eclipse input activity for
        // the repeat-until-back feature (idempotent; installs the display filters here)
        UserActivityTracker.install();
        // the quick switcher must hear about profile changes made OUTSIDE the view (the
        // preference page's OK/Apply) — the store's own change notification is the hook
        eventProfilesNode().addPreferenceChangeListener(profilesChangeListener);
        chatTabs = new ChatTabs();
        var context = FrameworkUtil.getBundle(AIChatView.class).getBundleContext();
        if (context != null) {
            registration = context.registerService(ChatTabs.class, chatTabs, null);
        }
        // The window's objects, built once here and handed to every tab through the carrier. The
        // connection starts with an EMPTY registry list on purpose — each tab attaches its own
        // agent-facing registries (R-SC-1), so nothing here has to know how many tabs exist.
        var workspaceContext = new UserContext();
        var codegraph = new CodegraphConnectionService(workspaceContext::getCurrentProject,
                List.of(), new DefaultCodegraphProbe());
        windowServices = new ChatWindowServices(workspaceContext, new WorkspaceMemoryTool(), codegraph);
        tabbedPane = new ChatTabbedPane(parent, chatTabs, windowServices);
    }

    /**
     * Teardown order is the ownership order: every tab lets go of its registries first
     * ({@code tabbedPane.dispose()}), then the registry and the service publication go away, and the
     * window closes its own connection LAST (ADR-0069 — only the owner closes, and only when nobody
     * is left to adopt from it).
     */
    @PreDestroy
    public void dispose() {
        if (tabbedPane != null) tabbedPane.dispose();
        if (registration != null) registration.unregister();
        if (chatTabs != null) chatTabs.dispose();
        if (windowServices != null) windowServices.close();
        // the quick switcher's menu belongs to this view's shell — and its model menu must not
        // carry a disposed widget into the next session's model load
        if (eventProfileWidget != null && !eventProfileWidget.isDisposed()) eventProfileWidget.dispose();
        if (eventProfileMenu != null) eventProfileMenu.setWidget(null);
        // the store's change notification must not outlive the view that listens to it
        eventProfilesNode().removePreferenceChangeListener(profilesChangeListener);
    }

    /** The store node the event profiles live on — also the quick switcher's change feed. */
    private static IEclipsePreferences eventProfilesNode() {
        return InstanceScope.INSTANCE.getNode(PeonConstants.PLUGIN_ID);
    }

    /**
     * R-AMD-3: one button per window, and it opens that window's single store — read through the
     * carrier, never through a second field, so the button and the tabs cannot diverge. Null before
     * {@code createPartControl} is a lifecycle remainder, not a fault worth logging — nothing opens.
     */
    public void openAgentMemoryDialog() {
        if (parent == null || parent.isDisposed() || windowServices == null) return;
        var memoryTool = windowServices.memoryTool();
        AgentMemoryDialog.open(parent.getShell(), memoryTool::guidelines, memoryTool::forgetSlot);
    }

    /**
     * R-TABS-10 (org.sterl.llmpeon/docs/tabs/chat-tabs.md): the view toolbar's new-tab entry routes
     * here. The pane owns tab creation — lane number, registration, title — this host only hands the
     * request on; no pane before {@code createPartControl}, so nothing happens there.
     */
    public void addNewChatTab() {
        if (tabbedPane == null) return;
        tabbedPane.openNewTab();
    }

    /**
     * The part toolbar, built at runtime — a persisted MPart never receives a descriptor toolbar via
     * model merge. Idempotent PER BUTTON: a view saved by an older version knows only that version's
     * buttons, so a missing one is appended in strip order (or inserted before its anchor, which is
     * how the quick switcher joins an already-persisted toolbar on the LEFT of Agent Memory) and an
     * existing one only gets its theme icon re-resolved.
     */
    private void ensureChatToolbar() {
        if (part == null) return;
        boolean dark = EclipseUiUtil.DARK_THEME_NAME.equals(EclipseUiUtil.resolveTheme());
        MToolBar toolbar = part.getToolbar();
        boolean created = toolbar == null;
        if (created) {
            toolbar = MMenuFactory.INSTANCE.createToolBar();
            toolbar.setElementId("org.sterl.llmpeon.toolbar.chat");
        }
        ensureToolItem(toolbar, EVENT_PROFILE_BUTTON, dark, AGENT_MEMORY_BUTTON.itemId());
        ensureToolItem(toolbar, AGENT_MEMORY_BUTTON, dark, null);
        ensureToolItem(toolbar, NEW_CHAT_TAB_BUTTON, dark, null);
        // an empty toolbar is never installed — with a missing command, the error log is the report
        if (created && !toolbar.getChildren().isEmpty()) part.setToolbar(toolbar);
        // the quick switcher's label AND icon show the active entry (NONE: "None" + the
        // OFF icon) — read fresh, the preference page may have changed it since this view was
        // created. AFTER setToolbar: on a fresh toolbar part.getToolbar() is still null until
        // it is installed.
        refreshEventProfileButton();
        // the dropdown menu rides on the tool item — attached AFTER the items exist, for a fresh
        // AND for a persisted toolbar (the widget slot is transient, so this re-runs every time)
        attachEventProfileMenu(toolbar);
    }

    /**
     * Appends the button when the model does not carry it yet, else only re-resolves its theme icon.
     * {@code insertBeforeItemId} places a newly appended button LEFT of that item instead of at the
     * end — for a toolbar that an older version persisted without it.
     */
    private void ensureToolItem(MToolBar toolbar, ToolButton button, boolean dark, String insertBeforeItemId) {
        for (var child : toolbar.getChildren()) {
            if (child instanceof MToolItem item && button.itemId().equals(item.getElementId())) {
                item.setIconURI(dark ? button.darkIcon() : button.lightIcon());
                return;
            }
        }
        MCommand command = application == null ? null : application.getCommand(button.commandId());
        if (command == null) {
            LOG.error("Command " + button.commandId()
                    + " not found in the application model — the toolbar button '" + button.tooltip() + "' is skipped");
            return;
        }
        MHandledToolItem item = MMenuFactory.INSTANCE.createHandledToolItem();
        item.setElementId(button.itemId());
        item.setLabel("");
        item.setIconURI(dark ? button.darkIcon() : button.lightIcon());
        item.setTooltip(button.tooltip());
        item.setCommand(command);
        int index = toolbar.getChildren().size();
        if (insertBeforeItemId != null) {
            for (int i = 0; i < toolbar.getChildren().size(); i++) {
                var child = toolbar.getChildren().get(i);
                if (child instanceof MToolItem other && insertBeforeItemId.equals(other.getElementId())) {
                    index = i;
                    break;
                }
            }
        }
        toolbar.getChildren().add(index, item);
    }

    // -------------------------------------------------------------------------
    // Event-profile quick switcher (org.sterl.llmpeon/docs/event-hooks.md)
    // -------------------------------------------------------------------------

    /**
     * Attaches the quick switcher's menu to its tool item — the e4-native dropdown, the same
     * mechanism as the Console view's "Display Selected Console": a tool item WITH a menu renders
     * as {@code SWT.DROP_DOWN} (the arrow), and the renderer
     * ({@code AbstractContributionItem.dropdownEvent}) opens the menu ANCHORED BELOW THE BUTTON
     * when the arrow is clicked. The menu itself lives in the MMenu's transient widget slot — the
     * slot is not persisted, so this re-runs on every view creation, also for a tool item restored
     * from a persisted toolbar (which may already carry an MMenu from an earlier session).
     */
    private void attachEventProfileMenu(MToolBar toolbar) {
        if (eventProfileWidget != null && !eventProfileWidget.isDisposed()) return;
        if (parent == null || parent.isDisposed()) return;
        MToolItem item = null;
        for (var child : toolbar.getChildren()) {
            if (child instanceof MToolItem candidate
                    && EVENT_PROFILE_BUTTON.itemId().equals(candidate.getElementId())) {
                item = candidate;
                break;
            }
        }
        if (item == null) return;
        if (eventProfileMenu == null) {
            eventProfileMenu = item.getMenu() != null
                    ? item.getMenu() : MMenuFactory.INSTANCE.createMenu();
            item.setMenu(eventProfileMenu);
        }
        eventProfileWidget = new Menu(parent.getShell(), SWT.NONE);
        fillEventProfileWidget(eventProfileWidget);
        eventProfileMenu.setWidget(eventProfileWidget);
    }

    /**
     * One radio entry per profile — preceded by the NONE entry and a separator, the active
     * one checked. NONE is a real selection ({@code active == null}), not a placeholder:
     * it silences every event.
     */
    private void fillEventProfileWidget(Menu menu) {
        for (MenuItem old : menu.getItems()) old.dispose();
        var profiles = EventProfiles.load();
        var none = new MenuItem(menu, SWT.RADIO);
        none.setText(EventProfiles.NONE_PROFILE_NAME);
        none.setSelection(profiles.active() == null);
        none.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> switchEventProfile(null)));
        new MenuItem(menu, SWT.SEPARATOR);
        for (String name : profiles.names()) {
            var entry = new MenuItem(menu, SWT.RADIO);
            entry.setText(name);
            entry.setSelection(name.equals(profiles.active()));
            entry.addSelectionListener(SelectionListener.widgetSelectedAdapter(e -> switchEventProfile(name)));
        }
    }

    /**
     * The quick switcher's CLICK: selects the NEXT entry of the cycle — NONE → first
     * profile → … → last profile → NONE — saved IMMEDIATELY (no working copy — there is no
     * page context here); the next event runs the new profile's actions (NONE: nothing).
     * The arrow still drops the anchored menu for a jump straight to a named entry.
     */
    public void cycleEventProfile() {
        var profiles = EventProfiles.load();
        switchEventProfile(profiles.next(profiles.active()));
    }

    /** Applies one quick-switcher selection — {@code null} is NONE. */
    private void switchEventProfile(@Nullable String name) {
        var profiles = EventProfiles.load();
        profiles.setActive(name);
        try {
            profiles.save();
        } catch (RuntimeException e) {
            // the chat path never throws into the event loop — the switch simply did not persist
            LOG.error("Cannot save the active event profile '"
                    + (name == null ? EventProfiles.NONE_PROFILE_NAME : name) + "'", e);
            return;
        }
        refreshEventProfileButton();
        // the radio menu shows the active entry checked — refill it for the next open. DEFERRED:
        // the selection happens while the menu is still up (the renderer pumps the event loop
        // until it closes), refilling from here could pull the menu from under that pump.
        Menu menu = eventProfileWidget;
        if (menu != null && !menu.isDisposed() && parent != null && !parent.isDisposed()) {
            parent.getDisplay().asyncExec(() -> {
                if (!menu.isDisposed()) fillEventProfileWidget(menu);
            });
        }
    }

    /**
     * The quick switcher's label shows the active entry's name — NONE shows "None" — and its
     * icon swaps to the OFF variant (the colored bolt alone, no branch, no action rings)
     * while NONE is active. Re-read from the store, so a change made elsewhere (preference
     * page, another view) shows up too.
     */
    private void refreshEventProfileButton() {
        if (part == null) return;
        MToolBar toolbar = part.getToolbar();
        if (toolbar == null) return;
        var profiles = EventProfiles.load();
        String active = profiles.active();
        boolean dark = EclipseUiUtil.DARK_THEME_NAME.equals(EclipseUiUtil.resolveTheme());
        String label = active == null ? EventProfiles.NONE_PROFILE_NAME : active;
        String icon = active == null
                ? (dark ? ImageUtil.EVENT_HOOKS_OFF_DARK : ImageUtil.EVENT_HOOKS_OFF)
                : (dark ? ImageUtil.EVENT_HOOKS_DARK : ImageUtil.EVENT_HOOKS);
        for (var child : toolbar.getChildren()) {
            if (child instanceof MToolItem item && EVENT_PROFILE_BUTTON.itemId().equals(item.getElementId())) {
                item.setLabel(label);
                item.setIconURI(icon);
            }
        }
    }

    // -------------------------------------------------------------------------
    // Eclipse selection injection — fanned out to every tab panel
    // -------------------------------------------------------------------------

    @Inject
    @org.eclipse.e4.core.di.annotations.Optional
    public void onSelection(@Named(IServiceConstants.ACTIVE_SELECTION) ISelection s) {
        forEachPanel(p -> p.handleSelection(s));
    }

    @Inject
    @org.eclipse.e4.core.di.annotations.Optional
    public void onTextSelection(@Named(IServiceConstants.ACTIVE_SELECTION) ITextSelection ts) {
        forEachPanel(p -> p.handleTextSelection(ts));
    }

    @Inject
    @org.eclipse.e4.core.di.annotations.Optional
    public void onSelection(@Named(IServiceConstants.ACTIVE_SELECTION) Object o) {
        forEachPanel(p -> p.handleSelectionObject(o));
    }

    @Inject
    @org.eclipse.e4.core.di.annotations.Optional
    public void onSelection(@Named(IServiceConstants.ACTIVE_SELECTION) Object[] selectedObjects) {
        forEachPanel(p -> p.handleSelectionArray(selectedObjects));
    }

    private void forEachPanel(Consumer<ChatSessionPanel> action) {
        if (tabbedPane == null) return;
        tabbedPane.panels().forEach(action);
    }
}
