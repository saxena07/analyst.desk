# Learning log

Answer each phase's "Check your understanding" questions here, in your own words.

## Phase 1: Structured output

- Why is "ask for JSON in the prompt" weaker than a schema enforced by the API?
- What should happen after the last retry fails, and who should know?
- Why keep prompts in versioned files instead of Java strings?

## Phase 2: The agent loop

- Who actually executes the tool: the model or your code? Why does that matter for security?
- What signals that the model is finished?
- What should a stopped-at-limit result tell the caller?

## Phase 3: Tool design

- When should two tools be merged into one, and when split?
- Why must write tools be idempotent in an agent system?
- What belongs in a tool description that would never go in a Java method comment?

## Phase 4: MCP server

- When would you use stdio instead of Streamable HTTP?
- Why is a filing better as a resource than as a tool that returns the whole document?
- What does the MCP server know about the model that calls it? (Hint: nothing.)

## Phase 5 questions (you answer)
- What does the client learn from the server during initialization?
- What are the costs of going through MCP inside one process, and why do it anyway here?
- How would you limit which server tools a given agent can see?

## Phase 6 questions (you answer)
- Why is chunking a retrieval decision, not just a storage decision?
- Why use a separate, cheaper embedding model instead of the chat model?
- What happens to the answer when the right chunk is not in the top k?

## Phase 7 questions (you answer)
- What does BM25 find that embeddings miss, and the reverse?
- Why rerank only the top 20 instead of everything?
- What is the cost of query rewriting, and when is it not worth it?

## Phase 8 questions (you answer)
- What makes a good boundary between two specialists?
- Why does a specialist return `NEEDS` instead of calling another agent itself?
- What should a specialist return to its caller: its full conversation, or a summary? Why?
- Phase 5 asked how to limit which server tools an agent can see. How does `SpecialistAgent` do it, and why is that better than telling the model in the prompt which tools to avoid?

## Phase 9 questions (you answer)
- Why must the Blackboard have a single writer?
- What is the difference between the plan and the state?
- What are the risks of letting the model re-plan after every step?
- The Router refuses a third handoff of the same need. What would happen in a run with no such rule, and what else besides the handoff limit stops a run?

## Phase 10 questions (you answer)
- Why snapshot the board before dispatch instead of passing the live object?
- When is "wait for all" wrong, and what would you use instead?
- Where else in the project do you need a concurrency limit, and why?

## Phase 11 questions (you answer)
- Why should the critic see the evidence but not the producer's reasoning?
- What makes a critique actionable?
- Why is a bear-case agent different from a fact-checker?

## Phase 12 questions (you answer)
- Which decisions should never be delegated to the model, and why?
- What must be in a `HumanRequest` for a person to decide quickly?
- How is this state machine similar to what a workflow engine like Temporal gives you?

## Phase 13 questions (you answer)
- What must survive compaction, and what can be lost safely?
- How is long-term memory different from RAG over documents?
- Why load procedures on demand instead of putting them all in the system prompt?

## Phase 14 questions (you answer)
- Why can't prompt instructions alone stop indirect injection?
- Which of your defenses would still hold if the model were fully fooled?
- What should the audit log contain to explain one bad action after the fact?

## Phase 15 questions (you answer)
- Why measure the trajectory and not just the final answer?
- How do you know your judge is not wrong in a consistent way?
- How much score difference between two versions is real, given run-to-run variation?
