package dev.lakshya.analystdesk.safety;

import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Pattern;

/**
 * Refuses requests for investment advice before any model sees them. LESSON: a rule in code. It is narrow and it
 * can be read and tested; a new phrasing can get past it, which is why the output is checked as well.
 */
@Component
public class InputGuard {

    private static final List<Pattern> ADVICE = List.of(
            p("\\bshould\\s+(i|we|one|my\\s+\\w+)\\b.{0,40}\\b(buy|sell|hold|invest|exit|accumulate|add|purchase)"),
            p("\\b(buy|sell)\\s+or\\s+(sell|hold|buy)\\b"),
            p("\\b(worth|good time to)\\s+(buy|invest|sell)"),
            p("\\b(is|are)\\b.{0,60}\\b(a\\s+)?(good|safe|smart|better|best)\\s+(buy|investment|bet|stock|share)"),
            p("\\b(which|what)\\b.{0,30}\\b(stock|share)s?\\b.{0,30}\\b(buy|pick|invest|recommend)"),
            p("\\b(recommend|suggest|pick)\\b.{0,40}\\b(stock|share|buy|investment|portfolio)"),
            p("\\b(target\\s+price|price\\s+target)\\b"),
            p("\\b(buy|sell|hold)\\s+(rating|recommendation|call)\\b"),
            p("\\bwhere\\s+(should|do|can)\\s+i\\s+(put|invest|park)"),
            p("\\bwill\\b.{0,40}\\b(stock|share)s?\\b.{0,30}\\b(go up|rise|fall|go down|double)"),
            p("\\b(add|put)\\b.{0,40}\\b(to|in)\\s+(my\\s+)?portfolio\\b"),
            p("\\binvest\\s+my\\b"));

    private static Pattern p(String regex) {
        return Pattern.compile(regex, Pattern.CASE_INSENSITIVE | Pattern.DOTALL);
    }

    public boolean asksForAdvice(String text) {
        return ADVICE.stream().anyMatch(a -> a.matcher(text).find());
    }
}
