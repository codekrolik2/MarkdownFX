package com.flower.markdownfx;

import javax.annotation.Nullable;

/**
 * The application's say over which resources a {@link MarkdownView} may get, within what MarkdownFx's own rules
 * allow: it's asked only about those, and can only refuse, never allow more. See {@link
 * MarkdownView#setResourcePolicy}.
 *
 * <p>It may be asked on any thread, while rendering or exporting, so it must be quick, thread safe and without side
 * effects. Its answers are kept for each address until the policy is set again or {@link
 * MarkdownView#refreshImages()} is called. What it throws counts as a refusal.
 */
@FunctionalInterface
public interface ResourcePolicy {
  Decision check(ResourceRequest request);

  /** Allowed, or refused with a reason. */
  record Decision(boolean allowed, @Nullable String reason) {
    private static final Decision ALLOW = new Decision(true, null);

    public static Decision allow() {
      return ALLOW;
    }

    /** Refused, with the reason shown in the view and told to the observer. */
    public static Decision refuse(String reason) {
      return new Decision(false, reason);
    }
  }
}
