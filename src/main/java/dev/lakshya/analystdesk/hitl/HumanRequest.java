package dev.lakshya.analystdesk.hitl;

import java.util.List;

/** What is being asked, what to look at, and which answers are allowed: enough to decide without reading logs. */
public record HumanRequest(Type type, String question, List<String> evidence, List<String> allowedAnswers) {

    public enum Type { APPROVE_PLAN, RESOLVE_CLAIMS, LOW_CONFIDENCE, CONFIRM_ACTION }
}
