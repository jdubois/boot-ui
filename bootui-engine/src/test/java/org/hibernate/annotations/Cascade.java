package org.hibernate.annotations;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

@Deprecated(since = "7.0", forRemoval = true)
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.METHOD, ElementType.FIELD})
public @interface Cascade {
    @SuppressWarnings("removal") // Mirror the deprecated Hibernate annotation's signature.
    CascadeType[] value();
}
