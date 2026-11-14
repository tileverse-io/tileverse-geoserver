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

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.Serializable;
import java.nio.charset.StandardCharsets;
import java.util.stream.Stream;

import org.geoserver.catalog.CoverageStoreInfo;
import org.geoserver.catalog.StoreInfo;
import org.geoserver.catalog.impl.CoverageStoreInfoImpl;
import org.geoserver.catalog.impl.DataStoreInfoImpl;
import org.geoserver.config.util.XStreamPersister;
import org.geoserver.config.util.XStreamPersisterFactory;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import io.tileverse.geoserver.cog.migration.CommunitySettingsEntry.State;

class CommunityCogStoreTest {

    /** A community store of the S3 kind, as written by the community store page. */
    private static final String COMMUNITY_S3_STORE = """
            <coverageStore>
              <id>CoverageStoreInfoImpl-1f7b3ae9:1a0f4514704:-7fff</id>
              <name>sample-community-s3</name>
              <type>GeoTIFF</type>
              <enabled>true</enabled>
              <workspace>
                <id>WorkspaceInfoImpl-3bdab3ab:1a0389886a9:-7fe8</id>
              </workspace>
              <metadata>
                <entry key="CogSettings.Key">
                  <cogSettings>
                    <useCachingStream>false</useCachingStream>
                    <rangeReaderSettings>S3</rangeReaderSettings>
                  </cogSettings>
                </entry>
              </metadata>
              <__default>false</__default>
              <dateCreated>2026-09-30 21:56:02.466 UTC</dateCreated>
              <dateModified>2026-09-30 21:56:15.813 UTC</dateModified>
              <disableOnConnFailure>false</disableOnConnFailure>
              <url>cog://s3://cog/sample.tif</url>
            </coverageStore>
            """;

    @Test
    void lostEntryLoadsAsNull() throws IOException {
        CoverageStoreInfo store = loadWithGeoServer(COMMUNITY_S3_STORE);

        assertThat(store.getMetadata()).containsEntry(CommunitySettingsEntry.KEY, null);
        CommunityCogStore community = CommunityCogStore.of(store, StorePasswords.NONE);
        assertThat(community.entry()).isEqualTo(State.LOST);
        assertThat(community.kind()).isEqualTo(RangeReaderKind.S3);
        assertThat(community.kindInferred()).isTrue();
        assertThat(community.location()).isEqualTo("s3://cog/sample.tif");
    }

    @Test
    void absentEntryMeansHttp() {
        CoverageStoreInfo store = geoTiffStore("cog://s3://b/a.tif");

        CommunityCogStore community = CommunityCogStore.of(store, StorePasswords.NONE);

        assertThat(community.entry()).isEqualTo(State.ABSENT);
        assertThat(community.kind()).isEqualTo(RangeReaderKind.HTTP);
        assertThat(community.kindInferred()).isFalse();
        assertThat(community.useCachingStream()).isFalse();
    }

    @Test
    void presentEntryIsReadByName() {
        CoverageStoreInfo store = geoTiffStore("cog://https://acc.blob.core.windows.net/c/a.tif");
        store.getMetadata().put(CommunitySettingsEntry.KEY, new SettingsStandIn(StandInKind.Azure, true));

        CommunityCogStore community = CommunityCogStore.of(store, StorePasswords.NONE);

        assertThat(community.entry()).isEqualTo(State.PRESENT);
        assertThat(community.kind()).isEqualTo(RangeReaderKind.AZURE);
        assertThat(community.kindInferred()).isFalse();
        assertThat(community.useCachingStream()).isTrue();
    }

    @Test
    void unreadableEntryIsInferred() {
        CoverageStoreInfo store = geoTiffStore("cog://gs://b/a.tif");
        store.getMetadata().put(CommunitySettingsEntry.KEY, "not the settings");

        CommunityCogStore community = CommunityCogStore.of(store, StorePasswords.NONE);

        assertThat(community.entry()).isEqualTo(State.PRESENT);
        assertThat(community.kind()).isEqualTo(RangeReaderKind.GS);
        assertThat(community.kindInferred()).isTrue();
        assertThat(community.useCachingStream()).isFalse();
    }

    @Test
    void halfCredentialsAreDropped() {
        CoverageStoreInfo store = geoTiffStore("cog://https://h/a.tif");
        store.getConnectionParameters().put("user", "u");

        CommunityCogStore community = CommunityCogStore.of(store, StorePasswords.NONE);

        assertThat(community.user()).isNull();
        assertThat(community.password()).isNull();
    }

    @Test
    void encodedPasswordIsDecoded() {
        CoverageStoreInfo store = geoTiffStore("cog://https://h/a.tif");
        store.getConnectionParameters().put("user", "u");
        store.getConnectionParameters().put("password", "crypt1:x");

        CommunityCogStore community = CommunityCogStore.of(store, new FakePasswords());

        assertThat(community.user()).isEqualTo("u");
        assertThat(community.password()).isEqualTo("p");
        assertThat(community.toString()).contains("password=********").doesNotContain("crypt1");
    }

    @ParameterizedTest
    @MethodSource("stores")
    void recognizesByTypeAndPrefix(StoreInfo store, boolean expected) {
        assertThat(CommunityCogStore.isCommunityStore(store)).isEqualTo(expected);
    }

    static Stream<Arguments> stores() {
        DataStoreInfoImpl dataStore = new DataStoreInfoImpl(null);
        dataStore.setType("GeoTIFF");
        return Stream.of(
                Arguments.of(storeOfType("GeoTIFF", "cog://https://h/a.tif"), true),
                Arguments.of(storeOfType("geotiff", "cog://https://h/a.tif"), true),
                Arguments.of(storeOfType("GeoTIFF", "file:data/a.tif"), false),
                Arguments.of(storeOfType("GeoTIFF", null), false),
                Arguments.of(storeOfType("COG", "cog://https://h/a.tif"), false),
                Arguments.of(dataStore, false));
    }

    private static CoverageStoreInfo loadWithGeoServer(String xml) throws IOException {
        XStreamPersister persister = new XStreamPersisterFactory().createXMLPersister();
        byte[] bytes = xml.getBytes(StandardCharsets.UTF_8);
        try (InputStream in = new ByteArrayInputStream(bytes)) {
            return persister.load(in, CoverageStoreInfo.class);
        }
    }

    private static CoverageStoreInfo geoTiffStore(String url) {
        return storeOfType("GeoTIFF", url);
    }

    private static CoverageStoreInfo storeOfType(String type, String url) {
        CoverageStoreInfo store = new CoverageStoreInfoImpl(null);
        store.setType(type);
        store.setURL(url);
        return store;
    }

    /** The enum of the community settings, with one of its mixed-case constant names. */
    enum StandInKind {
        Azure
    }

    /** Has the two getters read from the community settings object. */
    public static final class SettingsStandIn implements Serializable {

        /** Returned as the range reader of the store. */
        private final StandInKind kind;

        /** Returned as the caching flag of the store. */
        private final boolean caching;

        SettingsStandIn(StandInKind kind, boolean caching) {
            this.kind = kind;
            this.caching = caching;
        }

        public StandInKind getRangeReaderSettings() {
            return kind;
        }

        public boolean isUseCachingStream() {
            return caching;
        }
    }

    /** Decodes one encoded value, as GeoServer decodes an encrypted password. */
    private static final class FakePasswords implements StorePasswords {

        @Override
        public String decode(String stored) {
            return "crypt1:x".equals(stored) ? "p" : stored;
        }

        @Override
        public String encode(String plain) {
            return "crypt1:" + plain;
        }

        @Override
        public boolean encryptsOnSave(StoreInfo store, String parameter) {
            return true;
        }
    }
}
