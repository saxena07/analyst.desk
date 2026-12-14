package dev.lakshya.analystdesk.agents;

import java.util.List;
import java.util.Optional;

/** Where the coordinator finds specialists by name. An interface so tests can supply fake agents. */
public interface AgentCatalog {

    Optional<Agent> find(String name);

    List<AgentSpec> specs();
}
