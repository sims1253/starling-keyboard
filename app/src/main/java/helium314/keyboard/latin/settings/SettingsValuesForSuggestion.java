/*
 * Copyright (C) 2014 The Android Open Source Project
 * modified
 * SPDX-License-Identifier: Apache-2.0 AND GPL-3.0-only
 */

package helium314.keyboard.latin.settings;

public class SettingsValuesForSuggestion {
    public final boolean mBlockPotentiallyOffensive;

    // Capture the field policy before work moves to the suggestion thread.
    public final String mAppLanguageKey;
    public final boolean mPrivateField;

    public SettingsValuesForSuggestion(boolean blockPotentiallyOffensive, boolean spaceAwareGesture) {
        this(blockPotentiallyOffensive, spaceAwareGesture, null, false);
    }

    public SettingsValuesForSuggestion(
            final boolean blockPotentiallyOffensive,
            final boolean spaceAwareGesture,
            final String packageName,
            final boolean privateField
            ) {
        mPrivateField = privateField;
        mAppLanguageKey = privateField ? null : packageName;
        mBlockPotentiallyOffensive = blockPotentiallyOffensive;
        mSpaceAwareGesture = spaceAwareGesture;
    }

    public final boolean mSpaceAwareGesture;
}
