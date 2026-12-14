package dev.lakshya.analystdesk.memory;

import org.springframework.stereotype.Component;

/** An ESTIMATE (about four characters per token in English). Good enough to budget with, not to bill with. */
@Component
public class TokenCounter {

    public int count(String text) {
        return estimate(text);
    }

    public static int estimate(String text) {
        return text == null ? 0 : (text.length() + 3) / 4;
    }
}
