package org.sterl.llmpeon.parts.toolbar;

import org.eclipse.e4.core.di.annotations.Execute;
import org.eclipse.e4.core.di.annotations.Optional;
import org.eclipse.e4.ui.model.application.ui.basic.MPart;
import org.eclipse.e4.ui.workbench.modeling.EPartService;
import org.sterl.llmpeon.parts.AIChatView;

import jakarta.inject.Inject;

/**
 * The toolbar command for the event-profile quick switcher (org.sterl.llmpeon/docs/event-hooks.md).
 * Like {@link AgentMemoryHandler} it only names the action and hands the view over — the click
 * selects the NEXT entry of the cycle, NONE included ({@link AIChatView#cycleEventProfile()});
 * the arrow's anchored menu picks an entry directly without a command.
 */
public class EventProfileSwitchHandler {

    @Inject
    private EPartService partService;

    @Execute
    public void execute(@Optional MPart part) {
        ChatViewRoute.run(partService, part, "Event profile switch",
                AIChatView::cycleEventProfile);
    }
}
