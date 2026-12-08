package com.raktshak.util;

/**
 * CompatibilityMatrix — ABO + Rh blood type compatibility lookup.
 *
 * Models Red Blood Cell (RBC / pRBC / Whole Blood) transfusion compatibility.
 * Rules are based on ABO and Rh antigen/antibody system:
 *
 *   Recipient → Can accept from these donor types:
 *   AB+ → ALL (universal recipient)
 *   AB- → AB-, A-, B-, O-
 *   A+  → A+, A-, O+, O-
 *   A-  → A-, O-
 *   B+  → B+, B-, O+, O-
 *   B-  → B-, O-
 *   O+  → O+, O-
 *   O-  → O- only (most restrictive)
 *
 * O- Universal Donor Guard:
 *   O- donors account for only ~3.5% of the Mumbai donor pool.
 *   To prevent over-depletion, the matching algorithm should prefer
 *   exact-match and same-ABO donors before falling back to O-.
 *   The getPriorityCompatible() method returns two ordered groups:
 *     Group 1: Same ABO + Rh (exact/preferred donors)
 *     Group 2: Compatible but not exact (fallback including O-)
 *
 * Platelet and FFP compatibility follow different rules but are simplified
 * to same-type-preferred in this implementation.
 */
public final class CompatibilityMatrix {

    // Prebuilt matrix: recipient → array of compatible donor types
    // Ordered by preference: exact match first, O- last
    private static final java.util.Map<String, String[]> COMPATIBILITY =
        new java.util.LinkedHashMap<>();

    static {
        // Format: recipient → [exact_match, next_preferred..., fallback..., O-]
        COMPATIBILITY.put("AB+", new String[]{"AB+", "AB-", "A+", "A-", "B+", "B-", "O+", "O-"});
        COMPATIBILITY.put("AB-", new String[]{"AB-", "A-", "B-", "O-"});
        COMPATIBILITY.put("A+",  new String[]{"A+",  "A-", "O+", "O-"});
        COMPATIBILITY.put("A-",  new String[]{"A-",  "O-"});
        COMPATIBILITY.put("B+",  new String[]{"B+",  "B-", "O+", "O-"});
        COMPATIBILITY.put("B-",  new String[]{"B-",  "O-"});
        COMPATIBILITY.put("O+",  new String[]{"O+",  "O-"});
        COMPATIBILITY.put("O-",  new String[]{"O-"});
    }

    private CompatibilityMatrix() {}

    /**
     * Returns all donor blood types compatible with the requested recipient type.
     * Ordered by preference: exact match first, O- last.
     *
     * @param requestedType  Blood type of the recipient / blood request
     * @return Array of compatible donor types in preference order, or empty array
     */
    public static String[] getCompatibleDonorTypes(String requestedType) {
        return COMPATIBILITY.getOrDefault(requestedType, new String[]{requestedType});
    }

    /**
     * Returns ONLY the primary (same ABO group) donor types.
     * Used in the first-pass of the O- depletion guard:
     * try same-ABO donors before allowing O- universal donors.
     *
     * Examples:
     *   A+ → [A+, A-]   (same A group, both Rh variants)
     *   B+ → [B+, B-]
     *   O+ → [O+, O-]   (O group — O- is the only option here anyway)
     *   AB+ → [AB+, AB-]
     */
    public static String[] getSameABOTypes(String requestedType) {
        if (requestedType == null) return new String[]{};
        String aboGroup = requestedType.replace("+", "").replace("-", "");
        return new String[]{aboGroup + "+", aboGroup + "-"};
    }

    /**
     * Checks if a given donor type is compatible with the requested type.
     * O(n) lookup — n is max 8, effectively O(1).
     */
    public static boolean isCompatible(String requestedType, String donorType) {
        String[] compatible = getCompatibleDonorTypes(requestedType);
        for (String ct : compatible) {
            if (ct.equals(donorType)) return true;
        }
        return false;
    }

    /**
     * Returns true if the donor type is O- (universal donor).
     * Used to apply the depletion guard.
     */
    public static boolean isUniversalDonor(String donorType) {
        return "O-".equals(donorType);
    }

    /**
     * Builds a SQL IN-clause fragment for compatible donor types.
     * Used by DonorDAO to inject into parameterised queries.
     *
     * Example: getCompatibleDonorTypesAsSqlParams("A+") → "?,?,?,?"
     * with params: ["A+", "A-", "O+", "O-"]
     */
    public static String getSqlPlaceholders(String requestedType) {
        String[] types = getCompatibleDonorTypes(requestedType);
        return "?,".repeat(types.length).replaceAll(",$", "");
    }
}
