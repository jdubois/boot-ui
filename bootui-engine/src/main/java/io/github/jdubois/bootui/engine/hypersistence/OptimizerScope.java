package io.github.jdubois.bootui.engine.hypersistence;

/** The BootUI advisor panel that shows an Optimizer finding. */
public enum OptimizerScope {
    /** Hibernate configuration, mapping, and session or query findings: the Hibernate panel. */
    HIBERNATE,
    /** Database server settings, JDBC Driver properties, and connection pool findings: the Database panel. */
    DATABASE
}
