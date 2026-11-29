package com.cruiseportal;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/** Declares how a Spring MVC controller endpoint affects session inactivity timers (F-07, F-09). */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
public @interface SessionActivity {
    enum Kind {
        NONE,
        STARTS,
        RENEWS
    }

    Kind value();
}
