package org.levimc.launcher.core.packages.engine;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

/** The client game github.com/LiteLDev/minecraft (lip-package(7), "The client game"). */
public class ClientGameTest {
    @Test
    public void namesTheClientGameCaseInsensitivelyAndTheGameDependencyWithoutAVariant() {
        assertTrue(ClientGame.is("github.com/LiteLDev/minecraft"));
        assertTrue(ClientGame.is("GitHub.com/liteldev/MINECRAFT"));
        assertFalse(ClientGame.is("github.com/LiteLDev/LeviLamina"));
        assertFalse(ClientGame.is("github.com/LiteLDev/minecraft-tools"));
        assertTrue(ClientGame.isDependency("github.com/LiteLDev/minecraft#client"));
        assertTrue(ClientGame.isGameDependency("github.com/liteldev/minecraft"));
        assertFalse(ClientGame.isGameDependency("github.com/LiteLDev/minecraft#client"));
    }

    @Test
    public void aBuildIsTheVersionsOfTheServer() {
        assertEquals(Arrays.asList("1.21.132", "1.21.132-patch.1"), ClientGame.versions("1.21.132.1"));
        assertEquals(Arrays.asList("1.21.132", "1.21.132-patch.1"), ClientGame.versions("1.21.132.01"));
        assertEquals(Collections.singletonList("1.26.60"), ClientGame.versions("1.26.60"));
        assertTrue(ClientGame.versions("1.21").isEmpty());
        assertTrue(ClientGame.versions("1.21.x.1").isEmpty());
        assertTrue(ClientGame.versions(null).isEmpty());
    }

    @Test
    public void theGameSatisfiesARangeWhenOneOfItsVersionsDoes() {
        assertTrue(ClientGame.satisfies("1.21.132.1", ">=1.21.130 <1.22.0"));
        assertTrue(ClientGame.satisfies("1.21.132.1", "1.21.132"));
        assertTrue(ClientGame.satisfies("1.21.132.1", "1.21.132-patch.1"));
        assertTrue(ClientGame.satisfies("1.21.132.1", "1.21.*"));
        assertFalse(ClientGame.satisfies("1.21.132.1", "1.21.132-patch.2"));
        assertFalse(ClientGame.satisfies("1.21.120.2", ">=1.21.130"));
        assertFalse(ClientGame.satisfies("1.21.132.1", "not a range"));
        assertFalse(ClientGame.satisfies("", "*"));
    }
}
