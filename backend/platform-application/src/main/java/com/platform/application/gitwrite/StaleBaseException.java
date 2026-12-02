package com.platform.application.gitwrite;

/**
 * The definition file changed underneath a write whose response body is not a
 * {@link ChangeProposalResult} (e.g. a tool-grant replace): mapped to the same 409
 * {@code {errorCode: "STALE_BASE", currentHeadSha, yourBaseSha}} as {@code PUT .../changes}.
 */
public class StaleBaseException extends RuntimeException {

    private final String currentHeadSha;
    private final String yourBaseSha;

    public StaleBaseException(String currentHeadSha, String yourBaseSha) {
        super("The definition changed since it was loaded; reload and try again");
        this.currentHeadSha = currentHeadSha;
        this.yourBaseSha = yourBaseSha;
    }

    public String currentHeadSha() {
        return currentHeadSha;
    }

    public String yourBaseSha() {
        return yourBaseSha;
    }
}
