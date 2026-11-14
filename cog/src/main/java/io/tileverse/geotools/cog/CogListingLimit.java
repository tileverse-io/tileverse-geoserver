/*
 * (c) Copyright 2026 Multiversio LLC. All rights reserved.
 *
 * This program is free software; you can redistribute it and/or modify it under
 * the terms of the GNU General Public License as published by the Free Software
 * Foundation; either version 2 of the License, or (at your option) any later
 * version.
 *
 * This program is distributed in the hope that it will be useful, but WITHOUT
 * ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS
 * FOR A PARTICULAR PURPOSE. See the GNU General Public License for more details.
 */
package io.tileverse.geotools.cog;

import java.util.Objects;
import java.util.OptionalInt;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.UnaryOperator;
import java.util.logging.Level;
import java.util.logging.Logger;

/**
 * The most entries examined by a listing of a store of several Cloud Optimized GeoTIFFs. A listing costs one request
 * per page of entries on object storage, 1,000 on S3 and Google Cloud and 5,000 on Azure: the limit keeps a store over
 * a large prefix from listing it to its end.
 *
 * <p>The limit of a store is its own when it has one, else the deployment's {@value #SYSTEM_PROPERTY} system property,
 * else its {@value #ENVIRONMENT_VARIABLE} environment variable, else {@link #DEFAULT}.
 */
public final class CogListingLimit {

    /** The connection parameter of a store setting its own limit. */
    public static final String STORE_PARAMETER = "cog.listing.limit";

    /** The system property setting the limit of the stores without their own. */
    public static final String SYSTEM_PROPERTY = "io.tileverse.cog.listing.limit";

    /** The environment variable read when the system property gives no limit: not set, or set to a bad value. */
    public static final String ENVIRONMENT_VARIABLE = "IO_TILEVERSE_COG_LISTING_LIMIT";

    /**
     * Ten requests on S3 or Google Cloud, two on Azure. On S3 that is under a second inside the bucket's region, a few
     * seconds from far away.
     */
    public static final int DEFAULT = 10_000;

    private static final Logger LOGGER = Logger.getLogger(CogListingLimit.class.getName());

    /** The bad deployment values warned about: one warning per value, not one per store opened. */
    private static final Set<String> WARNED = ConcurrentHashMap.newKeySet();

    private CogListingLimit() {}

    /**
     * The limit of a store.
     *
     * @param storeLimit the store's own limit, or empty
     * @return the limit, above zero
     */
    public static int of(OptionalInt storeLimit) {
        return of(storeLimit, System::getProperty, System::getenv);
    }

    /** As {@link #of(OptionalInt)}, with the system properties and the environment chosen by the caller: for tests. */
    static int of(OptionalInt storeLimit, UnaryOperator<String> systemProperties, UnaryOperator<String> environment) {
        if (storeLimit.isPresent()) {
            return storeLimit.getAsInt();
        }
        OptionalInt fromProperty = deploymentLimit(SYSTEM_PROPERTY, systemProperties.apply(SYSTEM_PROPERTY));
        if (fromProperty.isPresent()) {
            return fromProperty.getAsInt();
        }
        OptionalInt fromEnvironment = deploymentLimit(ENVIRONMENT_VARIABLE, environment.apply(ENVIRONMENT_VARIABLE));
        return fromEnvironment.orElse(DEFAULT);
    }

    /**
     * Parses the {@value #STORE_PARAMETER} parameter of a store.
     *
     * @param value the parameter value as stored, a String or a number; null or blank means not set
     * @return the limit, or empty when not set
     * @throws IllegalArgumentException if the value is not a whole number above zero
     */
    public static OptionalInt parseStoreParameter(Object value) {
        String text = Objects.toString(value, "");
        if (text.isBlank()) {
            return OptionalInt.empty();
        }
        OptionalInt limit = parse(text);
        if (limit.isEmpty()) {
            throw new IllegalArgumentException(
                    STORE_PARAMETER + " must be a whole number above zero, not \"" + text + "\"");
        }
        return limit;
    }

    /** A bad value is skipped with a warning: a typo in a deployment must not take the stores down. */
    private static OptionalInt deploymentLimit(String name, String value) {
        if (value == null || value.isBlank()) {
            return OptionalInt.empty();
        }
        OptionalInt limit = parse(value);
        if (limit.isEmpty()) {
            warnOnce(name, value);
        }
        return limit;
    }

    private static OptionalInt parse(String value) {
        try {
            int limit = Integer.parseInt(value.trim());
            if (limit > 0) {
                return OptionalInt.of(limit);
            }
            return OptionalInt.empty();
        } catch (NumberFormatException e) {
            return OptionalInt.empty();
        }
    }

    private static void warnOnce(String name, String value) {
        if (WARNED.add(name + "=" + value)) {
            LOGGER.log(Level.WARNING, "{0} must be a whole number above zero, not \"{1}\"; ignored", new Object[] {
                name, value
            });
        }
    }
}
