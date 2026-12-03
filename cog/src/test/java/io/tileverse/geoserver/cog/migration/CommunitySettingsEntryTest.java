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
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.geoserver.cog.CogSettings;
import org.geoserver.cog.CogSettings.RangeReaderType;
import org.junit.jupiter.api.Test;

class CommunitySettingsEntryTest {

    /** Sees the stand-ins of the community classes, as the plugin sees the community module when it is installed. */
    private static final ClassLoader WITH_COMMUNITY_CLASSES = CommunitySettingsEntryTest.class.getClassLoader();

    /** Cannot see the classes of the tests, the stand-ins included. */
    private static final ClassLoader WITHOUT_COMMUNITY_CLASSES = ClassLoader.getPlatformClassLoader();

    @Test
    void rebuildsTheSettingsObject() {
        Object settings = CommunitySettingsEntry.rebuild(RangeReaderKind.AZURE, true, WITH_COMMUNITY_CLASSES);

        assertThat(settings).isInstanceOfSatisfying(CogSettings.class, rebuilt -> {
            assertThat(rebuilt.getRangeReaderSettings()).isEqualTo(RangeReaderType.Azure);
            assertThat(rebuilt.isUseCachingStream()).isTrue();
        });
        assertThat(CommunitySettingsEntry.kindNameOf(settings)).contains("Azure");
    }

    @Test
    void missingClassesAreDetected() {
        assertThat(CommunitySettingsEntry.communityClassesPresent(WITH_COMMUNITY_CLASSES))
                .isTrue();
        assertThat(CommunitySettingsEntry.communityClassesPresent(WITHOUT_COMMUNITY_CLASSES))
                .isFalse();
        assertThatThrownBy(() -> CommunitySettingsEntry.rebuild(RangeReaderKind.S3, false, WITHOUT_COMMUNITY_CLASSES))
                .isInstanceOf(IllegalStateException.class);
    }
}
