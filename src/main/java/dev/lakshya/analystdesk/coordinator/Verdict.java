package dev.lakshya.analystdesk.coordinator;

import com.fasterxml.jackson.annotation.JsonIgnore;

/**
 * The critic's judgement on one claim. REJECTED: the claim is wrong. UNSUPPORTED: the evidence does not show it.
 * UNRESOLVED: supported, but it disagrees with another supported claim.
 */
public record Verdict(String claimId, Outcome outcome, String reason) {

    public enum Outcome { ACCEPTED, REJECTED, UNSUPPORTED, UNRESOLVED }

    /** True if the specialist should be asked to fix it. */
    @JsonIgnore
    public boolean isRejected() {
        return outcome == Outcome.REJECTED || outcome == Outcome.UNSUPPORTED;
    }
}
