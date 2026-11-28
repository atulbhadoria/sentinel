package com.sentinel.mcp.readonly.deployments;

import java.util.List;

/** Read-only access to deployment history. Stubbed until a real CD system is wired in. */
public interface DeploymentHistory {

    /** Deployments of the service, newest first, at most {@code limit}. */
    List<Deployment> recent(String service, int limit);
}
