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

import static java.util.Objects.requireNonNull;

import java.util.Collections;
import java.util.List;
import java.util.SortedMap;
import java.util.TreeMap;

import io.tileverse.cog.collection.CogCollection;

/**
 * The findings of a bounded listing of a {@link NamedCogCollection}.
 *
 * @param byName the objects in natural order of coverage name, unmodifiable; empty when nothing is listed
 * @param complete whether no entry follows the last one examined: a collection of exactly the size of a bound is listed
 *     to its end
 * @param folders up to three folders seen and not searched, ending in a slash, for a message; empty for a collection
 *     without folders or reporting none, as a glob does
 */
public record NamedCogListing(SortedMap<String, CogCollection.Item> byName, boolean complete, List<String> folders) {

    public NamedCogListing {
        requireNonNull(byName, "byName cannot be null");
        requireNonNull(folders, "folders cannot be null");
        byName = Collections.unmodifiableSortedMap(new TreeMap<>(byName));
        folders = List.copyOf(folders);
    }
}
