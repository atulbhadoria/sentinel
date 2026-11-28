package com.sentinel.common;

/** Allowed shapes for identifiers that reach tools. Anything else is rejected before a tool runs. */
public final class Identifiers {

    /** Kubernetes-style service name. */
    public static final String SERVICE = "^[a-z0-9]([a-z0-9-]{0,61}[a-z0-9])?$";

    /** Prometheus-style metric name. */
    public static final String METRIC = "^[a-zA-Z_:][a-zA-Z0-9_:]{0,127}$";

    private Identifiers() {
    }
}
