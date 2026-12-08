/**
 * state.js — Reactive Application State Store
 *
 * Implements a simple reactive store / observer pattern for vanilla JS.
 * Components subscribe to specific keys or general state mutations.
 */

class AppStore {
  constructor() {
    this.state = {
      user: null,               // { username, hospitalId, hospitalName }
      hospitals: [],            // List of all active hospitals
      selectedHospitalId: null, // Hospital currently being viewed in the inventory grid
      inventory: [],            // Array of 32 Inventory items for selectedHospitalId
      allInventory: [],         // All inventory items across network (for network aggregates)
      requests: [],             // Active blood requests
      alerts: [],               // Real-time alert feed items
      unreadAlertsCount: 0,     // Unread alerts count badge
      sseStatus: 'disconnected',// 'connected' | 'connecting' | 'disconnected'
      activeTab: 'inventory',   // 'inventory' | 'requests' | 'alerts' | 'matching'
    };

    this.listeners = new Map();
  }

  /**
   * Subscribe to changes for a specific state property or '*' for all.
   * Returns an unsubscribe function.
   */
  subscribe(key, callback) {
    if (!this.listeners.has(key)) {
      this.listeners.set(key, new Set());
    }
    this.listeners.get(key).add(callback);
    return () => {
      this.listeners.get(key)?.delete(callback);
    };
  }

  /**
   * Update state and notify listeners.
   */
  setState(partialState) {
    const changes = [];
    for (const [key, value] of Object.entries(partialState)) {
      if (this.state[key] !== value) {
        this.state[key] = value;
        changes.push(key);
      }
    }

    if (changes.length > 0) {
      for (const key of changes) {
        if (this.listeners.has(key)) {
          for (const cb of this.listeners.get(key)) {
            try { cb(this.state[key], this.state); } catch (err) { console.error(`Error in listener for ${key}:`, err); }
          }
        }
      }

      if (this.listeners.has('*')) {
        for (const cb of this.listeners.get('*')) {
          try { cb(this.state, changes); } catch (err) { console.error('Error in wildcard listener:', err); }
        }
      }
    }
  }

  getState() {
    return this.state;
  }

  // ── Helper Actions ────────────────────────────────────────────────────────

  setUser(user) {
    this.setState({
      user,
      selectedHospitalId: user ? user.hospitalId : null
    });
  }

  setHospitals(hospitals) {
    this.setState({ hospitals });
  }

  setSelectedHospitalId(id) {
    this.setState({ selectedHospitalId: Number(id) });
  }

  setInventory(inventory) {
    this.setState({ inventory });
  }

  updateInventorySlot(hospitalId, bloodType, component, newUnits, version) {
    // If the updated slot belongs to the currently viewed hospital, update reactive state
    if (this.state.selectedHospitalId === Number(hospitalId)) {
      const updated = this.state.inventory.map(slot => {
        if (slot.bloodType === bloodType && slot.component === component) {
          const clone = { ...slot, unitsAvailable: newUnits, version: version ?? slot.version + 1 };
          clone.stockStatus = computeStockStatus(clone.component, clone.unitsAvailable);
          return clone;
        }
        return slot;
      });
      this.setState({ inventory: updated });
    }
  }

  setRequests(requests) {
    this.setState({ requests });
  }

  addRequest(req) {
    this.setState({ requests: [req, ...this.state.requests] });
  }

  setAlerts(alerts) {
    const unread = alerts.filter(a => !a.isAcknowledged).length;
    this.setState({ alerts, unreadAlertsCount: unread });
  }

  addAlert(alert) {
    // Prepend new alert (newest first), limit to 200 items in feed
    const alerts = [alert, ...this.state.alerts.filter(a => a.alertId !== alert.alertId)].slice(0, 200);
    const unread = this.state.unreadAlertsCount + 1;
    this.setState({ alerts, unreadAlertsCount: unread });
  }

  markAlertAcknowledged(alertId) {
    const alerts = this.state.alerts.map(a => {
      if (a.alertId === alertId || a.id === alertId) {
        return { ...a, isAcknowledged: true };
      }
      return a;
    });
    const unread = Math.max(0, this.state.unreadAlertsCount - 1);
    this.setState({ alerts, unreadAlertsCount: unread });
  }

  setSseStatus(status) {
    this.setState({ sseStatus: status });
  }

  setActiveTab(tab) {
    this.setState({ activeTab: tab });
  }
}

/**
 * Client-side mirror of backend stock status computation
 */
export function computeStockStatus(component, units) {
  if (component === 'WB' || component === 'PRBC') {
    if (units === 0)  return 'EMPTY';
    if (units < 5)   return 'CRITICAL';
    if (units < 15)  return 'LOW';
    if (units < 30)  return 'MODERATE';
    return 'HEALTHY';
  } else if (component === 'PLT') {
    if (units === 0)  return 'EMPTY';
    if (units < 3)   return 'CRITICAL';
    if (units < 7)   return 'LOW';
    if (units < 12)  return 'MODERATE';
    return 'HEALTHY';
  } else if (component === 'FFP') {
    if (units === 0)  return 'EMPTY';
    if (units < 8)   return 'CRITICAL';
    if (units < 25)  return 'LOW';
    if (units < 50)  return 'MODERATE';
    return 'HEALTHY';
  }
  return 'HEALTHY';
}

export const store = new AppStore();
