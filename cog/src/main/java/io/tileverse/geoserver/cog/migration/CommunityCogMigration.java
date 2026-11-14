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
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

import org.geoserver.catalog.Catalog;
import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.MetadataMap;
import org.geoserver.catalog.ResourceInfo;
import org.geoserver.catalog.StoreInfo;

import io.tileverse.geoserver.cog.migration.CommunitySettingsEntry.State;
import io.tileverse.geoserver.web.storage.migration.CheckResult;
import io.tileverse.geoserver.web.storage.migration.EnvironmentSetting;
import io.tileverse.geoserver.web.storage.migration.MigrationMarker;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.MigrationOptions;
import io.tileverse.geoserver.web.storage.migration.MigrationPlan;
import io.tileverse.geoserver.web.storage.migration.StoreBackup;
import io.tileverse.geoserver.web.storage.migration.StoreMigration;

/**
 * Moves the stores of the GeoServer community COG module to the COG store. The community store reads its file through a
 * range reader of imageio-ext; the COG store reads it through tileverse storage. A revert gives the store back the
 * settings entry of the community module, rebuilt from the backup.
 */
public final class CommunityCogMigration implements StoreMigration {

    public static final String ID = "community-cog";

    private static final String KIND_LABEL_KEY = "CogMigration.kind";
    private static final String REVERT_NEEDS_MODULE = "CogMigration.revertNeedsModule";
    private static final String REVERT_INFERS_KIND = "CogMigration.revertInfersKind";

    /** The connection parameter of the community store holding its password. */
    private static final String PASSWORD = "password";

    /** The settings of imageio-ext read from the server, copied into the migrated stores. */
    private final ImageioEnvironment environment;

    /** Decodes the password of a community store, and encodes it back on a revert. */
    private final StorePasswords passwords;

    /** Loads the classes of the community module when it is installed. */
    private final ClassLoader communityClasses;

    /**
     * Whether the classes of the community module load, asked once: classes do not appear while the server runs, and
     * the page asks for each migrated row on each refresh.
     */
    private final boolean communityClassesPresent;

    /** Opens the translated stores. */
    private final CogVerification verification = new CogVerification();

    public CommunityCogMigration(
            ImageioEnvironment environment, StorePasswords passwords, ClassLoader communityClasses) {
        this.environment = Objects.requireNonNull(environment, "environment");
        this.passwords = Objects.requireNonNull(passwords, "passwords");
        this.communityClasses = Objects.requireNonNull(communityClasses, "communityClasses");
        this.communityClassesPresent = CommunitySettingsEntry.communityClassesPresent(communityClasses);
    }

    @Override
    public String id() {
        return ID;
    }

    @Override
    public String kindLabelKey() {
        return KIND_LABEL_KEY;
    }

    @Override
    public List<StoreInfo> recognize(Catalog catalog) {
        List<CoverageStoreInfo> stores = catalog.getCoverageStores();
        return stores.stream()
                .filter(store -> !MigrationMarker.isOn(store))
                .filter(CommunityCogStore::isCommunityStore)
                .map(StoreInfo.class::cast)
                .toList();
    }

    @Override
    public MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources) {
        return translate(store, resources, MigrationOptions.DEFAULTS);
    }

    @Override
    public MigrationPlan translate(StoreInfo store, List<ResourceInfo> resources, MigrationOptions options) {
        CommunityCogStore community = CommunityCogStore.of((CoverageStoreInfo) store, passwords);
        List<String> coverageIds = resources.stream().map(ResourceInfo::getId).toList();
        return CogTranslation.translate(community, coverageIds, environment, options);
    }

    @Override
    public CheckResult verify(StoreInfo store, List<ResourceInfo> resources, MigrationPlan plan, Catalog catalog) {
        return verification.verify(resources, plan);
    }

    /** The URL of the store without the prefix of the community module. */
    @Override
    public Optional<String> location(StoreInfo store) {
        if (!(store instanceof CoverageStoreInfo coverageStore)) {
            return Optional.empty();
        }
        return Optional.ofNullable(coverageStore.getURL()).map(CommunityCogMigration::withoutPrefix);
    }

    /**
     * A store of another kind than HTTP needs its settings entry back, and only the community module can provide its
     * class. Reverted without it, the store would open with the HTTP reader once the module is back.
     */
    @Override
    public Optional<MigrationNote> revertBlocker(StoreInfo store, StoreBackup backup) {
        boolean needsEntry = kindOf(backup) != RangeReaderKind.HTTP;
        if (needsEntry && !communityClassesPresent) {
            return Optional.of(MigrationNote.blocker(REVERT_NEEDS_MODULE));
        }
        return Optional.empty();
    }

    @Override
    public Optional<MigrationNote> revertNotice(StoreInfo store, StoreBackup backup) {
        if (savedKind(backup).isPresent()) {
            return Optional.empty();
        }
        String inferredKind = kindOf(backup).communityName();
        return Optional.of(MigrationNote.info(REVERT_INFERS_KIND, inferredKind));
    }

    /** Puts back the settings entry of the community module and the password as GeoServer keeps it. */
    @Override
    public void restore(StoreInfo store, StoreBackup backup) {
        restoreSettingsEntry(store, backup);
        restorePassword(store, backup);
    }

    @Override
    public List<EnvironmentSetting> environment() {
        return environment.shown();
    }

    @Override
    public boolean readsEnvironment() {
        return true;
    }

    /**
     * A store without entry reads over HTTP. Without the community classes no entry can be rebuilt, and the revert
     * blocker allows only the HTTP kind then.
     */
    private void restoreSettingsEntry(StoreInfo store, StoreBackup backup) {
        RangeReaderKind kind = kindOf(backup);
        String savedEntry = backup.settings().get(CogTranslation.SAVED_SETTINGS_ENTRY);
        String absentEntry = State.ABSENT.savedName();
        boolean httpWithoutEntry = absentEntry.equals(savedEntry) && kind == RangeReaderKind.HTTP;
        if (httpWithoutEntry || !communityClassesPresent) {
            return;
        }
        String savedCaching = backup.settings().get(CogTranslation.SAVED_CACHING);
        boolean caching = Boolean.parseBoolean(savedCaching);
        Object settings = CommunitySettingsEntry.rebuild(kind, caching, communityClasses);
        MetadataMap metadata = store.getMetadata();
        metadata.put(CommunitySettingsEntry.KEY, (Serializable) settings);
    }

    /**
     * When GeoServer encrypts the password on save, the store gets the plain text. Otherwise GeoServer saves the
     * password as it is, and plain text must not reach the store file: the store gets the encoded text, as GeoServer
     * had it at rest.
     */
    private void restorePassword(StoreInfo store, StoreBackup backup) {
        String saved = backup.connectionParameters().get(PASSWORD);
        if (saved == null) {
            return;
        }
        String plain = passwords.decode(saved);
        boolean encryptsOnSave = passwords.encryptsOnSave(store, PASSWORD);
        String restored = encryptsOnSave ? plain : passwords.encode(plain);
        Map<String, Serializable> parameters = store.getConnectionParameters();
        parameters.put(PASSWORD, restored);
    }

    /** The range reader saved in the backup, else the one inferred from its URL. */
    private static RangeReaderKind kindOf(StoreBackup backup) {
        return savedKind(backup).orElseGet(() -> RangeReaderKind.inferredFrom(withoutPrefix(backup.url())));
    }

    /** Empty when the translation could not read the range reader of the store. */
    private static Optional<RangeReaderKind> savedKind(StoreBackup backup) {
        String saved = backup.settings().get(CogTranslation.SAVED_RANGE_READER);
        return RangeReaderKind.ofCommunityName(saved);
    }

    private static String withoutPrefix(String url) {
        if (url != null && url.startsWith(CommunityCogStore.URL_PREFIX)) {
            return url.substring(CommunityCogStore.URL_PREFIX.length());
        }
        return url;
    }
}
