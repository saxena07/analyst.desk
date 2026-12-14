package dev.lakshya.analystdesk.coordinator;

public class PlanInvalid extends RuntimeException {

    public PlanInvalid(String message) {
        super(message);
    }
}
