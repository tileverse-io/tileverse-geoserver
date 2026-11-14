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

import static org.assertj.core.api.Assertions.assertThat;

import java.io.Serializable;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;

import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.geoserver.cog.CogSettings;
import org.geoserver.cog.CogSettings.RangeReaderType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.geoserver.web.storage.migration.MigrationMarker;
import io.tileverse.geoserver.web.storage.migration.MigrationNote;
import io.tileverse.geoserver.web.storage.migration.StoreBackup;

class CommunityCogMigrationTest {

    private static final Instant MIGRATED_AT = Instant.parse("2026-11-16T12:00:00Z");

    private static final MigrationNote NEEDS_MODULE = MigrationNote.blocker("CogMigration.revertNeedsModule");

    private static final String S3_URL = "cog://s3://b/k.tif";

    @ParameterizedTest
    @MethodSource("revertBlockers")
    void revertBlockerFollowsKind(String savedKind, String url, boolean classesPresent, boolean blocked) {
        StoreBackup backup = backup(url, settings(savedKind, "present"), Map.of());

        Optional<MigrationNote> blocker = migration(classesPresent).revertBlocker(revertedStore(url), backup);

        Optional<MigrationNote> expected = blocked ? Optional.of(NEEDS_MODULE) : Optional.empty();
        assertThat(blocker).isEqualTo(expected);
    }

    static Stream<Arguments> revertBlockers() {
        return Stream.of(
                Arguments.of("HTTP", "cog://https://h/k.tif", false, false),
                Arguments.of("S3", S3_URL, false, true),
                Arguments.of("S3", S3_URL, true, false),
                Arguments.of("unknown", "cog://s3://b/k", false, true),
                Arguments.of("unknown", "cog://https://h/k", false, false));
    }

    @Test
    void restorePutsTheEntryBack() {
        CoverageStoreInfo store = revertedStore(S3_URL);
        StoreBackup backup = backup(S3_URL, settings("S3", "present"), Map.of());

        migration(true).restore(store, backup);

        Serializable entry = store.getMetadata().get(CommunitySettingsEntry.KEY);
        assertThat(entry)
                .isInstanceOfSatisfying(
                        CogSettings.class,
                        settings ->
                                assertThat(settings.getRangeReaderSettings()).isEqualTo(RangeReaderType.S3));
    }

    @Test
    void restoreLeavesHttpWithoutEntry() {
        String url = "cog://https://h/k.tif";
        CoverageStoreInfo store = revertedStore(url);
        StoreBackup backup = backup(url, settings("HTTP", "absent"), Map.of());

        migration(true).restore(store, backup);

        assertThat(store.getMetadata()).doesNotContainKey(CommunitySettingsEntry.KEY);
    }

    // GeoServer encrypts the password on save only when a provider asks for it, as the community module does
    @ParameterizedTest
    @MethodSource("restoredPasswords")
    void restoredPasswordIsEncrypted(boolean encryptsOnSave, String expected) {
        Map<String, String> parameters = Map.of("user", "u", "password", "crypt1:x");
        CoverageStoreInfo store = revertedStore(S3_URL);
        store.getConnectionParameters().putAll(parameters);
        StoreBackup backup = backup(S3_URL, settings("S3", "present"), parameters);
        CommunityCogMigration migration = migration(true, new FakePasswords(encryptsOnSave));

        migration.restore(store, backup);

        assertThat(store.getConnectionParameters()).containsEntry("password", expected);
    }

    static Stream<Arguments> restoredPasswords() {
        return Stream.of(Arguments.of(false, "crypt1:x"), Arguments.of(true, "p"));
    }

    @Test
    void restorePutsTheCachingBack() {
        CoverageStoreInfo store = revertedStore(S3_URL);
        Map<String, String> settings =
                Map.of("rangeReader", "S3", "settingsEntry", "present", "useCachingStream", "true");
        StoreBackup backup = backup(S3_URL, settings, Map.of());

        migration(true).restore(store, backup);

        Serializable entry = store.getMetadata().get(CommunitySettingsEntry.KEY);
        assertThat(entry)
                .isInstanceOfSatisfying(
                        CogSettings.class,
                        restored -> assertThat(restored.isUseCachingStream()).isTrue());
    }

    // Classes do not appear while the server runs, and the page asks on each refresh
    @Test
    void classLookupIsRemembered() {
        CountingClassLoader classes = new CountingClassLoader();
        ImageioEnvironment environment = new ImageioEnvironment(name -> null, name -> null);
        CommunityCogMigration migration = new CommunityCogMigration(environment, new FakePasswords(false), classes);
        StoreBackup backup = backup(S3_URL, settings("S3", "present"), Map.of());
        CoverageStoreInfo store = revertedStore(S3_URL);

        migration.revertBlocker(store, backup);
        migration.revertBlocker(store, backup);

        assertThat(classes.lookups()).isEqualTo(1);
    }

    @Test
    void unknownKindGivesANotice() {
        StoreBackup inferred = backup(S3_URL, settings("unknown", "lost"), Map.of());
        StoreBackup declared = backup(S3_URL, settings("S3", "present"), Map.of());
        CommunityCogMigration migration = migration(true);
        CoverageStoreInfo store = revertedStore(S3_URL);

        Optional<MigrationNote> notice = migration.revertNotice(store, inferred);

        assertThat(notice).contains(MigrationNote.info("CogMigration.revertInfersKind", "S3"));
        assertThat(migration.revertNotice(store, declared)).isEmpty();
    }

    @Test
    void environmentIsShown() {
        Map<String, String> variables = Map.of("IIO_S3_AWS_REGION", "eu-west-1", "IIO_S3_AWS_PASSWORD", "secret");
        ImageioEnvironment environment = new ImageioEnvironment(variables::get, name -> null);
        CommunityCogMigration migration =
                new CommunityCogMigration(environment, StorePasswords.NONE, ClassLoader.getPlatformClassLoader());

        assertThat(migration.environment()).isEqualTo(environment.shown());
        assertThat(migration.readsEnvironment()).isTrue();
    }

    @Test
    void locationDropsThePrefix() {
        CommunityCogMigration migration = migration(false);
        CoverageStoreInfo community = revertedStore("cog://https://h/a.tif");
        CoverageStoreInfo migrated = storeOfType("COG", "https://h/a.tif");
        migrated.getMetadata().put(MigrationMarker.KEY, "a backup");

        assertThat(migration.location(community)).contains("https://h/a.tif");
        assertThat(migration.location(migrated)).contains("https://h/a.tif");
    }

    private static CommunityCogMigration migration(boolean classesPresent) {
        return migration(classesPresent, new FakePasswords(false));
    }

    private static CommunityCogMigration migration(boolean classesPresent, StorePasswords passwords) {
        ImageioEnvironment environment = new ImageioEnvironment(name -> null, name -> null);
        ClassLoader classes = classesPresent
                ? CommunityCogMigrationTest.class.getClassLoader()
                : ClassLoader.getPlatformClassLoader();
        return new CommunityCogMigration(environment, passwords, classes);
    }

    /** The settings kept in a backup by the translation. */
    private static Map<String, String> settings(String rangeReader, String settingsEntry) {
        return Map.of("rangeReader", rangeReader, "settingsEntry", settingsEntry, "useCachingStream", "false");
    }

    private static StoreBackup backup(String url, Map<String, String> settings, Map<String, String> parameters) {
        return new StoreBackup(CommunityCogMigration.ID, MIGRATED_AT, "GeoTIFF", url, parameters, Map.of(), settings);
    }

    /** A store given back its type and URL by the revert, before the migration restores the rest. */
    private static CoverageStoreInfo revertedStore(String url) {
        return storeOfType("GeoTIFF", url);
    }

    private static CoverageStoreInfo storeOfType(String type, String url) {
        CoverageStoreInfo store = new CoverageStoreInfoImpl(null);
        store.setType(type);
        store.setURL(url);
        return store;
    }

    /**
     * Decodes one encoded value and encodes it back, as GeoServer encrypts a password. Its answer about the encryption
     * on save is given by the test.
     */
    private static final class FakePasswords implements StorePasswords {

        /** Whether GeoServer would encrypt the password when it saves the store. */
        private final boolean encryptsOnSave;

        FakePasswords(boolean encryptsOnSave) {
            this.encryptsOnSave = encryptsOnSave;
        }

        @Override
        public boolean encryptsOnSave(StoreInfo store, String parameter) {
            return encryptsOnSave;
        }

        @Override
        public String decode(String stored) {
            return "crypt1:x".equals(stored) ? "p" : stored;
        }

        @Override
        public String encode(String plain) {
            return "p".equals(plain) ? "crypt1:x" : plain;
        }
    }

    /** Finds no class, and counts the lookups of the settings class of the community module. */
    private static final class CountingClassLoader extends ClassLoader {

        /** The number of lookups of the settings class. */
        private final AtomicInteger lookups = new AtomicInteger();

        CountingClassLoader() {
            super(null);
        }

        int lookups() {
            return lookups.get();
        }

        @Override
        protected Class<?> loadClass(String name, boolean resolve) throws ClassNotFoundException {
            if ("org.geoserver.cog.CogSettings".equals(name)) {
                lookups.incrementAndGet();
            }
            throw new ClassNotFoundException(name);
        }
    }
}
