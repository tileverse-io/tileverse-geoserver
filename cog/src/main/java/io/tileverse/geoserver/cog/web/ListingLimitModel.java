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
package io.tileverse.geoserver.cog.web;

import java.io.Serializable;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.apache.wicket.model.IModel;

import io.tileverse.geotools.cog.CogListingLimit;

/**
 * The listing limit of a store among its connection parameters. Kept there as text, the form of a parameter read back
 * from the catalog; an emptied field removes the parameter, leaving the deployment's limit in force.
 */
final class ListingLimitModel implements IModel<Integer> {

    private static final long serialVersionUID = 1L;

    private final IModel<Map<String, Serializable>> connectionParameters;

    ListingLimitModel(IModel<Map<String, Serializable>> connectionParameters) {
        this.connectionParameters = connectionParameters;
    }

    /**
     * Shows a stored value other than an {@code int} as an empty field. An environment placeholder stays among the
     * parameters: GeoServer resolves it when the store opens. Another unreadable value is removed, because Wicket skips
     * the write of a field submitted unchanged: left in place, it would outlive a save of the empty field.
     */
    @Override
    public Integer getObject() {
        String stored = storedText();
        if (stored.isEmpty() || isPlaceholder(stored)) {
            return null;
        }
        Integer limit = intOrNull(stored);
        if (limit == null) {
            Map<String, Serializable> parameters = connectionParameters.getObject();
            parameters.remove(CogListingLimit.STORE_PARAMETER);
        }
        return limit;
    }

    /**
     * The environment placeholder stored in place of a number, when there is one: it gives the limit of the store while
     * the field shows no value.
     */
    Optional<String> environmentPlaceholder() {
        String stored = storedText();
        if (isPlaceholder(stored)) {
            return Optional.of(stored);
        }
        return Optional.empty();
    }

    /** The parameter as stored, without the spaces around it; empty when not set. */
    private String storedText() {
        Map<String, Serializable> parameters = connectionParameters.getObject();
        Serializable stored = parameters.get(CogListingLimit.STORE_PARAMETER);
        String text = Objects.toString(stored, "");
        return text.trim();
    }

    /** The form of a reference to the environment in a connection parameter: {@code ${NAME}}. */
    private static boolean isPlaceholder(String trimmed) {
        return trimmed.startsWith("${") && trimmed.endsWith("}");
    }

    private static Integer intOrNull(String trimmed) {
        try {
            return Integer.valueOf(trimmed);
        } catch (NumberFormatException notAnInt) {
            return null;
        }
    }

    @Override
    public void setObject(Integer limit) {
        Map<String, Serializable> parameters = connectionParameters.getObject();
        if (limit == null) {
            parameters.remove(CogListingLimit.STORE_PARAMETER);
        } else {
            parameters.put(CogListingLimit.STORE_PARAMETER, limit.toString());
        }
    }
}
