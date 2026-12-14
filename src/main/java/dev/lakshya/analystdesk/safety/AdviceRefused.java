package dev.lakshya.analystdesk.safety;

/** The request asked for investment advice. The message says what can be asked instead. */
public class AdviceRefused extends RuntimeException {

    public AdviceRefused() {
        super("I can't give investment advice, such as whether to buy, sell or hold a security. I can report what a bank "
                + "disclosed, with citations: for example \"Compare the gross and net NPA of HDFC Bank and ICICI Bank in FY24\" "
                + "or \"What risks to asset quality does SBI's FY24 annual report name?\"");
    }
}
