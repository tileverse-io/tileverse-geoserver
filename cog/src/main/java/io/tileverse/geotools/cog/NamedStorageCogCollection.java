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

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Properties;
import java.util.SortedMap;

import org.geotools.api.data.DataSourceException;

import io.tileverse.cog.collection.CogCollection;
import io.tileverse.cog.collection.CogListing;
import io.tileverse.cog.collection.CogLocation;

/**
 * The Cloud Optimized GeoTIFFs of a directory or glob, under their coverage names: the tileverse {@link CogCollection}
 * of the container, with its objects named by {@link CoverageNames}. The collection identifies an object by its key
 * relative to the container; the name of a coverage is derived from that key. Owns the collection; closing this closes
 * it.
 */
public final class NamedStorageCogCollection implements NamedCogCollection {

    private final CogLocation.Collection location;

    private final CogCollection collection;

    /**
     * The keys of the last complete listing of a glob: a key with a dot of its own is not among the candidate keys of
     * its name. Null before such a listing.
     */
    private volatile PackedKeys listedKeys;

    /**
     * Opens the container of {@code location}.
     *
     * @param location the container and pattern
     * @param storageParams the {@code storage.*} connection parameters
     * @throws DataSourceException if the container cannot be opened, or its backend has no listing
     */
    public NamedStorageCogCollection(CogLocation.Collection location, Properties storageParams)
            throws DataSourceException {
        this.location = requireNonNull(location, "location cannot be null");
        requireNonNull(storageParams, "storageParams cannot be null");
        this.collection = open(location, storageParams);
    }

    private static CogCollection open(CogLocation.Collection location, Properties storageParams)
            throws DataSourceException {
        try {
            return CogCollection.open(location, storageParams);
        } catch (IOException e) {
            throw new DataSourceException(e.getMessage(), e);
        }
    }

    @Override
    public String location() {
        return collection.location();
    }

    @Override
    public String scope() {
        return collection.scope();
    }

    /**
     * Lists the collection up to a bound and names its objects. The collection keeps the objects with a TIFF extension,
     * leaving out the hidden ones; each maps to one name, which makes the bound on names a bound on objects.
     */
    @Override
    public NamedCogListing list(int maxEntries, int maxNames) throws IOException {
        CogListing listing = listObjects(maxEntries, maxNames);
        SortedMap<String, CogCollection.Item> byName =
                CoverageNames.byName(listing.byId().values(), location.container());
        rememberKeys(listing, byName);
        return new NamedCogListing(byName, listing.complete(), listing.folders());
    }

    private CogListing listObjects(int maxEntries, int maxNames) throws DataSourceException {
        try {
            return collection.list(maxEntries, maxNames);
        } catch (IOException e) {
            throw new DataSourceException(e.getMessage(), e);
        }
    }

    /** A folder needs none: its lookup is exact. A listing stopped at a bound has not seen the whole scope. */
    private void rememberKeys(CogListing listing, SortedMap<String, CogCollection.Item> byName) {
        if (lookupIsExact() || !listing.complete()) {
            return;
        }
        List<String> keysInNameOrder = new ArrayList<>(byName.size());
        for (CogCollection.Item object : byName.values()) {
            keysInNameOrder.add(object.id());
        }
        this.listedKeys = PackedKeys.of(keysInNameOrder);
    }

    /**
     * Asks the collection for the candidate keys of a name, first hit wins: in a folder the name with the common
     * spellings of the TIFF extension; under a glob the same spellings of the name with {@code .} read as {@code /},
     * then of the name as written. The collection answers without a request for a key it could not list, such as a
     * hidden one or one rejected by the pattern. A glob asks first for the key of that name in its last complete
     * listing.
     */
    @Override
    public Optional<CogCollection.Item> find(String coverageName) throws IOException {
        requireNonNull(coverageName, "coverageName cannot be null");
        try {
            Optional<CogCollection.Item> listed = findAmongListedKeys(coverageName);
            if (listed.isPresent()) {
                return listed;
            }
            return findAmongCandidateKeys(coverageName);
        } catch (IOException e) {
            throw new DataSourceException(
                    "cannot look up " + coverageName + " among " + scope() + ": " + reasonOf(e), e);
        }
    }

    /** The object may have gone since the listing: its key is asked for again. */
    private Optional<CogCollection.Item> findAmongListedKeys(String coverageName) throws IOException {
        PackedKeys keys = listedKeys;
        if (keys == null) {
            return Optional.empty();
        }
        Optional<String> key = keys.keyOf(coverageName);
        if (key.isEmpty()) {
            return Optional.empty();
        }
        return collection.find(key.get());
    }

    private Optional<CogCollection.Item> findAmongCandidateKeys(String coverageName) throws IOException {
        for (String key : candidateKeys(coverageName)) {
            Optional<CogCollection.Item> found = collection.find(key);
            if (found.isPresent()) {
                return found;
            }
        }
        return Optional.empty();
    }

    private List<String> candidateKeys(String coverageName) {
        List<String> keys = new ArrayList<>();
        for (String stem : stemsOf(coverageName)) {
            for (String extension : CoverageNames.LOOKUP_EXTENSIONS) {
                keys.add(stem + extension);
            }
        }
        return keys;
    }

    /** No coverage name has a slash: a listing writes it as a dot. */
    private List<String> stemsOf(String coverageName) {
        if (coverageName.contains("/")) {
            return List.of();
        }
        if (lookupIsExact()) {
            return List.of(coverageName);
        }
        String nested = coverageName.replace('.', '/');
        if (nested.equals(coverageName)) {
            return List.of(coverageName);
        }
        return List.of(nested, coverageName);
    }

    /**
     * A file name tells its key in a folder; a name of a glob store reads {@code .} for {@code /} and for itself. A
     * folder object with an extension spelling not tried by {@link #find}, such as {@code .Tif}, is named by a listing
     * and not found by the lookup.
     */
    @Override
    public boolean lookupIsExact() {
        return location.pattern().isEmpty();
    }

    /** Releases the collection; objects listed before can no longer open. Safe to call more than once. */
    @Override
    public void close() throws IOException {
        collection.close();
    }

    /** The reason given by the storage: the collection wraps it in a failure naming the key asked for. */
    private static String reasonOf(IOException failure) {
        Throwable reason = failure.getCause() == null ? failure : failure.getCause();
        return Objects.toString(reason.getMessage(), reason.getClass().getName());
    }
}
