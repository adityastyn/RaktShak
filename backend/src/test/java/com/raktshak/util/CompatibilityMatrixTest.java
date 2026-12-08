package com.raktshak.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("ABO/Rh Compatibility Matrix Verification")
class CompatibilityMatrixTest {

    @Test
    @DisplayName("AB+ should receive from all 8 blood types (Universal Recipient)")
    void testUniversalRecipient() {
        String[] compatible = CompatibilityMatrix.getCompatibleDonorTypes("AB+");
        assertEquals(8, compatible.length, "AB+ must accept all 8 blood types");
        assertTrue(CompatibilityMatrix.isCompatible("AB+", "O-"));
        assertTrue(CompatibilityMatrix.isCompatible("AB+", "B+"));
        assertTrue(CompatibilityMatrix.isCompatible("AB+", "AB-"));
    }

    @Test
    @DisplayName("O- should receive ONLY from O-")
    void testUniversalDonorRecipientRestrictions() {
        String[] compatible = CompatibilityMatrix.getCompatibleDonorTypes("O-");
        assertEquals(1, compatible.length, "O- can only accept O- blood");
        assertEquals("O-", compatible[0]);
        assertFalse(CompatibilityMatrix.isCompatible("O-", "O+"));
        assertFalse(CompatibilityMatrix.isCompatible("O-", "A-"));
    }

    @ParameterizedTest(name = "Recipient {0} compatible with {1}")
    @CsvSource({
        "A+, A+",
        "A+, A-",
        "A+, O+",
        "A+, O-",
        "B+, B+",
        "B+, B-",
        "B+, O+",
        "B+, O-",
        "O+, O+",
        "O+, O-"
    })
    @DisplayName("Compatible Blood Transfusions")
    void testCompatiblePairs(String recipient, String donor) {
        assertTrue(CompatibilityMatrix.isCompatible(recipient, donor),
            recipient + " should be compatible with donor " + donor);
    }

    @ParameterizedTest(name = "Recipient {0} INCOMPATIBLE with {1}")
    @CsvSource({
        "A+, B+",
        "A+, AB+",
        "B+, A+",
        "B+, AB-",
        "O+, A+",
        "O+, B+",
        "O-, O+"
    })
    @DisplayName("Incompatible Blood Transfusions")
    void testIncompatiblePairs(String recipient, String donor) {
        assertFalse(CompatibilityMatrix.isCompatible(recipient, donor),
            recipient + " must NOT accept donor " + donor);
    }

    @Test
    @DisplayName("O- Universal Donor Guard identification")
    void testUniversalDonorCheck() {
        assertTrue(CompatibilityMatrix.isUniversalDonor("O-"));
        assertFalse(CompatibilityMatrix.isUniversalDonor("O+"));
        assertFalse(CompatibilityMatrix.isUniversalDonor("AB+"));
    }

    @Test
    @DisplayName("Same-ABO group extraction")
    void testSameABOGroup() {
        String[] sameA = CompatibilityMatrix.getSameABOTypes("A+");
        assertArrayEquals(new String[]{"A+", "A-"}, sameA);

        String[] sameB = CompatibilityMatrix.getSameABOTypes("B-");
        assertArrayEquals(new String[]{"B+", "B-"}, sameB);
    }
}
