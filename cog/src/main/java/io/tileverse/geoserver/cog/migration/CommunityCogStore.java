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
package io.tileverse.geoserver.cog.migration;

import java.io.Serializable;
import java.util.Map;
import java.util.Optional;

import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.MetadataMap;
import org.geoserver.catalog.StoreInfo;

import io.tileverse.geoserver.cog.migration.CommunitySettingsEntry.State;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;

/**
 * A store of the community COG module, read from its persisted strings. The community module keeps its stores as
 * GeoTIFF stores whose URL starts with {@value #URL_PREFIX}, with a settings entry in the metadata and optional
 * {@code user} and {@code password} connection parameters.
 *
 * @param url the URL of the store, prefix included
 * @param entry the state of the settings entry of the store
 * @param kind the range reader of the store
 * @param kindInferred whether the kind was inferred from the location because the settings entry could not be read
 * @param useCachingStream whether the settings ask for the caching stream of the community module
 * @param user the user of the store; null unless the store has both a user and a password
 * @param password the decoded password of the store; null unless the store has both a user and a password
 */
record CommunityCogStore(
        String url,
        State entry,
        RangeReaderKind kind,
        boolean kindInferred,
        boolean useCachingStream,
        String user,
        String password) {

    static final String URL_PREFIX = "cog://";

    private static final String GEOTIFF_TYPE = "GeoTIFF";
    private static final String USER = "user";
    private static final String PASSWORD = "password";

    /** A GeoTIFF store, of any type case, whose URL starts with {@value #URL_PREFIX}. */
    static boolean isCommunityStore(StoreInfo store) {
        if (!(store instanceof CoverageStoreInfo coverageStore)) {
            return false;
        }
        String storeUrl = coverageStore.getURL();
        boolean isGeoTiff = GEOTIFF_TYPE.equalsIgnoreCase(coverageStore.getType());
        return isGeoTiff && storeUrl != null && storeUrl.startsWith(URL_PREFIX);
    }

    /**
     * Reads a store as the community module reads it. The community module uses the user and password only when both
     * are set, and reads the HTTP range reader when the store has no settings entry.
     */
    static CommunityCogStore of(CoverageStoreInfo store, StorePasswords passwords) {
        String storeUrl = store.getURL();
        State entry = CommunitySettingsEntry.stateOf(store);
        Object settings = settingsOf(store, entry);
        Optional<RangeReaderKind> declaredKind = declaredKind(entry, settings);
        RangeReaderKind kind = declaredKind.orElseGet(() -> RangeReaderKind.inferredFrom(locationOf(storeUrl)));
        boolean caching = CommunitySettingsEntry.cachingOf(settings);
        Map<String, Serializable> parameters = store.getConnectionParameters();
        String storeUser = textOf(parameters, USER);
        String storePassword = textOf(parameters, PASSWORD);
        if (storeUser == null || storePassword == null) {
            return new CommunityCogStore(storeUrl, entry, kind, declaredKind.isEmpty(), caching, null, null);
        }
        String decodedPassword = passwords.decode(storePassword);
        return new CommunityCogStore(
                storeUrl, entry, kind, declaredKind.isEmpty(), caching, storeUser, decodedPassword);
    }

    /** The URL without its {@value #URL_PREFIX} prefix. */
    String location() {
        return locationOf(url);
    }

    boolean hasCredentials() {
        return user != null && password != null;
    }

    /** Masks the password: a store may end up in a log line or in the name of a test. */
    @Override
    public String toString() {
        String shownPassword = password == null ? null : MigrationPlan.MASK;
        String template =
                "CommunityCogStore[url=%s, entry=%s, kind=%s, kindInferred=%s, useCachingStream=%s, user=%s, password=%s]";
        return template.formatted(url, entry, kind, kindInferred, useCachingStream, user, shownPassword);
    }

    private static Object settingsOf(CoverageStoreInfo store, State entry) {
        if (entry != State.PRESENT) {
            return null;
        }
        MetadataMap metadata = store.getMetadata();
        return metadata.get(CommunitySettingsEntry.KEY);
    }

    /** The kind declared by the store, empty when it is lost or unreadable. */
    private static Optional<RangeReaderKind> declaredKind(State entry, Object settings) {
        if (entry == State.ABSENT) {
            return Optional.of(RangeReaderKind.HTTP);
        }
        Optional<String> kindName = CommunitySettingsEntry.kindNameOf(settings);
        return kindName.flatMap(RangeReaderKind::ofCommunityName);
    }

    private static String locationOf(String storeUrl) {
        return storeUrl.substring(URL_PREFIX.length());
    }

    private static String textOf(Map<String, Serializable> parameters, String key) {
        Serializable value = parameters == null ? null : parameters.get(key);
        return value == null ? null : String.valueOf(value);
    }
}
