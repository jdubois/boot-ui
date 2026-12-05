package org.hibernate.annotations;

@Deprecated(since = "7.0", forRemoval = true)
public enum CascadeType {
    ALL,
    PERSIST,
    MERGE,
    REMOVE,
    REFRESH,
    DETACH,
    LOCK
}
