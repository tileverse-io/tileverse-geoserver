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
package io.tileverse.geoserver.web.storage.migration;

import java.util.List;
import java.util.Optional;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.ResourceInfo;
import org.geoserver.catalog.StoreInfo;

/**
 * Moves the stores of one kind, read by a GeoServer community module, to a tileverse store type. The migration
 * recognizes its stores, translates their parameters without I/O, and verifies the translated store before it is saved.
 */
public interface StoreMigration {

    /** Stable id kept in the backup, for example "community-geoparquet". */
    String id();

    /** Label key of the Origin column: the kind of store migrated by this migration. */
    String kindLabelKey();

    /** The stores of this kind, migrated ones excluded. The page also leaves out the migrated stores returned here. */
    List<StoreInfo> recognize(Catalog catalog);

    /** No I/O. A plan with a BLOCKER note is not verified. */
    MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources);

    /** Translates with the choices of the page. The default ignores them. */
    default MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources, MigrationOptions options) {
        return translate(store, resources);
    }

    /** Opens the translated store without saving it. May return a refined plan in the result. */
    CheckResult verify(StoreInfo store, List<ResourceInfo> resources, MigrationPlan plan, Catalog catalog);

    /**
     * The location shown for a store of this migration, before or after it is migrated. Empty to let the page use the
     * store URL or its "uri" or "url" parameter. The page masks the secrets of the location and leaves out its query.
     */
    default Optional<String> location(StoreInfo store) {
        return Optional.empty();
    }

    /**
     * Why a migrated store cannot be reverted now, empty when it can. The page disables the revert of the store and
     * shows this note; the service refuses the revert as well. No I/O.
     */
    default Optional<MigrationNote> revertBlocker(StoreInfo store, StoreBackup backup) {
        return Optional.empty();
    }

    /**
     * Puts back on the store what the plan removed, for example a metadata entry. The revert calls it after it restored
     * the type, url and parameters of the backup, before it saves the store. A failure here fails the revert, and the
     * store stays migrated. The message of an exception thrown here must not hold secret values: the revert has no plan
     * to mask them in its failure text and in the server log.
     */
    default void restore(StoreInfo store, StoreBackup backup) {
        // the framework restores the type, url, parameters and native names by itself
    }

    /** A note for the revert confirmation of the store, for example a value that the revert has to infer. */
    default Optional<MigrationNote> revertNotice(StoreInfo store, StoreBackup backup) {
        return Optional.empty();
    }

    /** The environment settings read by this migration that are set on this server. Secrets come masked. */
    default List<EnvironmentSetting> environment() {
        return List.of();
    }

    /**
     * Whether this migration reads settings from the environment, set or not. Controls the environment section of the
     * page.
     */
    default boolean readsEnvironment() {
        return false;
    }

    /**
     * Why a recognized store cannot be migrated at all, empty when it can be checked. The page lists such a store as
     * blocked by this note and offers no check. No I/O beyond the I/O of {@link #recognize(Catalog)}.
     */
    default Optional<MigrationNote> notMigratable(StoreInfo store) {
        return Optional.empty();
    }
}
