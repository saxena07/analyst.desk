package dev.lakshya.analystdesk.hitl;

/** Where a run is. The three AWAITING/ESCALATED states wait for a person; nothing runs while in them. */
public enum RunState {
    PLANNING, AWAITING_PLAN_APPROVAL, RUNNING, ESCALATED, AWAITING_ACTION_APPROVAL, DONE, CANCELLED
}
