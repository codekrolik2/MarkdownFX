package com.flower.markdownfx;

/**
 * Told what happens to the resources a {@link MarkdownView} is asked for, on the JavaFX thread, in order for each
 * resource. What it throws is caught and ignored: it can't break the view. See {@link
 * MarkdownView#setResourceObserver}.
 */
@FunctionalInterface
public interface ResourceObserver {
  void onResource(ResourceEvent event);
}
