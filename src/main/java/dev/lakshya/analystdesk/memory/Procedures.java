package dev.lakshya.analystdesk.memory;

import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Detailed how-to files. LESSON: progressive disclosure. A procedure is in the context only when the task mentions
 * what it is about; its first line ("match: a, b") is all that is looked at until then.
 */
@Component
public class Procedures {

    record Procedure(List<String> words, String body) {
    }

    private final List<Procedure> procedures = new ArrayList<>();

    public Procedures() {
        try {
            for (Resource r : new PathMatchingResourcePatternResolver().getResources("classpath:llm/procedures/*.md")) {
                String all = r.getContentAsString(StandardCharsets.UTF_8);
                int end = all.indexOf('\n');
                procedures.add(new Procedure(Arrays.stream(all.substring("match:".length(), end).split(","))
                        .map(w -> w.strip().toLowerCase(Locale.ROOT)).toList(), all.substring(end + 1).strip()));
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public List<String> matching(String task) {
        String lower = task.toLowerCase(Locale.ROOT);
        return procedures.stream().filter(p -> p.words().stream().anyMatch(lower::contains)).map(Procedure::body).toList();
    }
}
