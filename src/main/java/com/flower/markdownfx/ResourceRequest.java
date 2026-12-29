package com.flower.markdownfx;

import java.net.URI;
import javax.annotation.Nullable;

/**
 * A resource MarkdownFx's own rules allow, for a {@link ResourcePolicy} to decide on.
 *
 * @param kind what it is for
 * @param source where it is
 * @param written the address as the Markdown has it; null for {@link MarkdownView#load}
 * @param resolved the address once resolved against the base
 */
public record ResourceRequest(
    ResourceEvent.Kind kind, ResourceEvent.Source source, @Nullable String written, URI resolved) {}
