package com.platform.domain;

/**
 * How a parent reaches a child agent over a {@link SubagentEdge}.
 * <ul>
 *   <li>{@link #DELEGATE}: the child runs as a tool call ({@code delegate_to_<slug>}) inside the
 *       parent's turn and returns its output to the parent (the original behaviour).</li>
 *   <li>{@link #TRANSFER}: the child becomes the conversation's <em>active agent</em>
 *       ({@code transfer_to_<slug>}), answers the same user message in the same turn and stays active
 *       for later turns until it calls {@code return_to_caller}. See docs/agent-routing.md.</li>
 * </ul>
 */
public enum SubagentEdgeMode {
    DELEGATE,
    TRANSFER
}
