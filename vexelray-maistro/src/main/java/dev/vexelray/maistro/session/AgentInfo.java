package dev.vexelray.maistro.session;

import dev.vexelray.maistro.archive.Conversation;

/**
 * What a strand's agent process has said about itself: the init line's session, model and folder, and the running
 * totals from each turn's result. Empty until the agent first speaks.
 */
public record AgentInfo(String sessionId, String model, String cwd, double costUsd, int turns, long inputTokens,
                        long outputTokens) {

    public static final AgentInfo NONE = new AgentInfo("", "", "", 0, 0, 0, 0);

    public AgentInfo started(String id, String modelName, String folder) {
        return new AgentInfo(id, modelName, folder, costUsd, turns, inputTokens, outputTokens);
    }

    public AgentInfo plus(double cost, int moreTurns, long in, long out) {
        return new AgentInfo(sessionId, model, cwd, costUsd + cost, turns + moreTurns, inputTokens + in,
                outputTokens + out);
    }

    /** As it is kept in a saved conversation. */
    public Conversation.Agent saved() {
        return new Conversation.Agent(sessionId, model, cwd, costUsd, turns, inputTokens, outputTokens);
    }

    /** As a saved conversation kept it. */
    public static AgentInfo of(Conversation.Agent a) {
        return new AgentInfo(a.sessionId(), a.model(), a.cwd(), a.costUsd(), a.turns(), a.inputTokens(),
                a.outputTokens());
    }
}
