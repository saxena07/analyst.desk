package dev.lakshya.analystdesk.safety;

import java.util.regex.Pattern;

/** Removes things that should not sit in a log: keys, emails, PAN, Aadhaar and phone numbers. */
public final class Redactor {

    private static final Pattern SECRET = Pattern.compile(
            "AIza[0-9A-Za-z_-]{20,}|[\\w.+-]{1,64}+@[\\w-]{1,63}+\\.[\\w.]{1,63}+|\\b[A-Z]{5}\\d{4}[A-Z]\\b|\\b\\d{4}\\s\\d{4}\\s\\d{4}\\b|(?<![\\d,.])(\\+91[- ]?)?[6-9]\\d{9}(?![\\d,.])");

    private Redactor() {
    }

    public static String redact(String text) {
        return text == null ? "" : SECRET.matcher(text).replaceAll("[redacted]");
    }
}
