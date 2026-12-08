package com.raktshak.model;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@DisplayName("Inventory Stock Status & Alert Thresholds Verification")
class StockStatusTest {

    @Test
    @DisplayName("0 units must compute to EMPTY")
    void testEmptyStatus() {
        Inventory inv = new Inventory();
        inv.setComponent(Inventory.Component.WB);
        inv.setUnitsAvailable(0);
        assertEquals(Inventory.StockStatus.EMPTY, inv.computeStatus());
        assertTrue(inv.isCritical());
    }

    @Test
    @DisplayName("Whole Blood (WB) critical threshold (< 5 units)")
    void testWbCritical() {
        Inventory inv = new Inventory();
        inv.setComponent(Inventory.Component.WB);
        inv.setUnitsAvailable(4);
        assertEquals(Inventory.StockStatus.CRITICAL, inv.computeStatus());
        assertTrue(inv.isCritical());

        inv.setUnitsAvailable(5);
        assertEquals(Inventory.StockStatus.LOW, inv.computeStatus());
        assertFalse(inv.isCritical());
    }

    @Test
    @DisplayName("Platelets (PLT) critical threshold (< 3 units)")
    void testPltCritical() {
        Inventory inv = new Inventory();
        inv.setComponent(Inventory.Component.PLT);
        inv.setUnitsAvailable(2);
        assertEquals(Inventory.StockStatus.CRITICAL, inv.computeStatus());
        assertTrue(inv.isCritical());

        inv.setUnitsAvailable(3);
        assertEquals(Inventory.StockStatus.LOW, inv.computeStatus());
        assertFalse(inv.isCritical());
    }

    @Test
    @DisplayName("Fresh Frozen Plasma (FFP) critical threshold (< 8 units)")
    void testFfpCritical() {
        Inventory inv = new Inventory();
        inv.setComponent(Inventory.Component.FFP);
        inv.setUnitsAvailable(7);
        assertEquals(Inventory.StockStatus.CRITICAL, inv.computeStatus());
        assertTrue(inv.isCritical());

        inv.setUnitsAvailable(8);
        assertEquals(Inventory.StockStatus.LOW, inv.computeStatus());
        assertFalse(inv.isCritical());
    }

    @Test
    @DisplayName("Healthy stock verification")
    void testHealthyStock() {
        Inventory inv = new Inventory();
        inv.setComponent(Inventory.Component.PRBC);
        inv.setUnitsAvailable(45);
        assertEquals(Inventory.StockStatus.HEALTHY, inv.computeStatus());
        assertFalse(inv.isCritical());
    }
}
