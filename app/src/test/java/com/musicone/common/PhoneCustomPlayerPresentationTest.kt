package com.musicone

import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class PhoneCustomPlayerPresentationTest {
    @Test fun hiddenCustomPlayerRetainsSensorDirectionWithoutRotatingRootPages() = runBlocking {
        val presentation = PhonePlayerPresentation(this).apply {
            isPhone = true
            customPlayer = true
            nativeOrientation = PhonePlayerNativeOrientation(90, true)
        }
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(90, presentation.rotationDegrees)
        presentation.updateCustomPresentation(90, mounted = false)
        assertEquals(0, presentation.rotationDegrees)
        assertEquals(90, presentation.nativeRotation)
        presentation.prepareOpen()
        assertEquals(90, presentation.rotationDegrees)
    }

    @Test fun bothPhoneLandscapeDirectionsResetAfterClosing() = runBlocking {
        for (rotation in listOf(-90, 90)) {
            val presentation = PhonePlayerPresentation(this).apply { isPhone = true }
            presentation.updateCustomPresentation(rotation, mounted = true)
            assertEquals(rotation, presentation.rotationDegrees)
            presentation.updateCustomPresentation(rotation, mounted = false)
            assertEquals(0, presentation.rotationDegrees)
        }
    }

    @Test fun blockedCustomPlayerKeepsItsDirectionUntilTurningIsAllowed() = runBlocking {
        val presentation = PhonePlayerPresentation(this).apply { isPhone = true; customPlayer = true }
        presentation.updateCustomPresentation(0, mounted = true)
        presentation.updateCustomPresentation(90, mounted = true, canTurn = false)
        assertEquals(0, presentation.customRotation)
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(90, presentation.customRotation)
    }

    @Test fun turnAbandonedDuringPreparationCanBeRequestedAgain() = runBlocking {
        var allow = false
        val presentation = PhonePlayerPresentation(this).apply {
            isPhone = true; customPlayer = true
            canStartRotation = { allow }
            customTurn = PhoneCustomPlayerTurn { _, allowed, change -> if (allowed()) change() }
        }
        presentation.updateCustomPresentation(0, mounted = true)
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(0, presentation.customRotation)
        allow = true
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(90, presentation.customRotation)
        assertEquals(90, presentation.rotationDegrees)
    }

    @Test fun tabletNeverInheritsThePhoneCanvasRotation() = runBlocking {
        val presentation = PhonePlayerPresentation(this).apply { isPhone = true }
        presentation.updateCustomPresentation(90, mounted = true)
        presentation.isPhone = false
        presentation.updateCustomPresentation(90, mounted = true)
        assertEquals(0, presentation.rotationDegrees)
    }

    @Test fun portraitCustomPlayerKeepsRootOrientationUnchanged() = runBlocking {
        val presentation = PhonePlayerPresentation(this).apply { isPhone = true }
        presentation.updateCustomPresentation(0, mounted = true)
        assertEquals(0, presentation.rotationDegrees)
    }
}
