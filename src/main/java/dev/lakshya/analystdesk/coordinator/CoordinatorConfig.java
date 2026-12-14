package dev.lakshya.analystdesk.coordinator;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;

@Configuration
public class CoordinatorConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    BudgetGuard budgetGuard(@Value("${analyst.budget.max-steps}") int steps, @Value("${analyst.budget.max-tokens}") int tokens,
                            @Value("${analyst.budget.max-seconds}") long seconds, Clock clock) {
        return new BudgetGuard(steps, tokens, seconds, clock);
    }
}
