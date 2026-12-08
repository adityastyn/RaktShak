/**
 * app.js — Main Application Orchestrator
 *
 * Bootstraps the Vanilla JS SPA:
 *   1. Authentication & Session handling
 *   2. Real-Time SSE connection setup
 *   3. Component initialization
 *   4. Tab navigation & UI state binding
 */

import { store } from './state.js';
import { setCredentials, clearCredentials, getHospitals } from './api.js';
import { connectSSE, disconnectSSE } from './sse.js';
import { initInventoryGrid, loadInventoryForHospital } from './components/inventoryGrid.js';
import { initAlertFeed, loadInitialAlerts } from './components/alertFeed.js';
import { initRequestList, loadRequests } from './components/requestList.js';
import { initDonorMatcher, openDonorMatcherModal } from './components/donorMatcher.js';

document.addEventListener('DOMContentLoaded', () => {
  initApp();
});

function initApp() {
  const loginScreen = document.getElementById('login-screen');
  const appShell = document.getElementById('app-shell');
  const loginForm = document.getElementById('login-form');
  const loginError = document.getElementById('login-error');
  const loginBtn = document.getElementById('login-submit-btn');

  // ── Login Submission ──────────────────────────────────────────────────────
  loginForm.addEventListener('submit', async (e) => {
    e.preventDefault();
    const username = document.getElementById('login-username').value.trim();
    const password = document.getElementById('login-password').value.trim();

    loginError.classList.remove('show');
    loginBtn.disabled = true;
    loginBtn.textContent = 'Authenticating...';

    try {
      setCredentials(username, password);

      // Verify credentials by attempting to fetch the hospital node list
      const hospitals = await getHospitals();
      if (!Array.isArray(hospitals) || hospitals.length === 0) {
        throw new Error('No hospital records returned from backend');
      }

      store.setHospitals(hospitals);

      // Derive hospital ID from username (e.g. hospital_1 -> 1) or fallback to first hospital
      let hospitalId = 1;
      const match = username.match(/hospital_(\d+)/i);
      if (match) {
        hospitalId = Number(match[1]);
      }

      const currentHospital = hospitals.find(h => h.id === hospitalId) || hospitals[0];

      store.setUser({
        username,
        hospitalId: currentHospital.id,
        hospitalName: currentHospital.name
      });

      // Switch to main dashboard shell
      loginScreen.style.display = 'none';
      appShell.classList.add('visible');

      // Bootstrap Dashboard Views
      await bootstrapDashboard();

    } catch (err) {
      console.error('Login failed:', err);
      clearCredentials();
      loginError.textContent = err.message || 'Invalid username or password';
      loginError.classList.add('show');
    } finally {
      loginBtn.disabled = false;
      loginBtn.textContent = 'Sign In to Portal';
    }
  });

  // ── Logout ────────────────────────────────────────────────────────────────
  document.getElementById('logout-btn')?.addEventListener('click', () => {
    disconnectSSE();
    clearCredentials();
    store.setUser(null);
    appShell.classList.remove('visible');
    loginScreen.style.display = 'flex';
  });
}

async function bootstrapDashboard() {
  const user = store.getState().user;

  // Set user and node names in sidebar & topbar
  const hospitalDisplay = document.getElementById('sidebar-hospital-name');
  if (hospitalDisplay) hospitalDisplay.textContent = user.hospitalName;
  const usernameDisplay = document.getElementById('sidebar-username');
  if (usernameDisplay) usernameDisplay.textContent = `@${user.username}`;

  // 1. Initialize components in their containers
  const inventoryView = document.getElementById('inventory-view');
  const alertsContainer = document.getElementById('alerts-container');
  const requestsContainer = document.getElementById('requests-container');
  const matcherContainer = document.getElementById('matcher-container');

  initInventoryGrid(inventoryView);
  initAlertFeed(alertsContainer);
  initRequestList(requestsContainer);
  initDonorMatcher(matcherContainer);

  // 2. Setup Topbar & SSE Status Indicator
  setupStatusAndNavigation();

  // 3. Connect Real-Time SSE Stream
  connectSSE();

  // 4. Initial parallel data loading
  await Promise.all([
    loadInventoryForHospital(user.hospitalId),
    loadInitialAlerts(),
    loadRequests()
  ]);
}

function setupStatusAndNavigation() {
  const sseBadge = document.getElementById('sse-status-badge');
  const sseText = document.getElementById('sse-status-text');

  // Reactive SSE indicator
  store.subscribe('sseStatus', (status) => {
    if (!sseBadge) return;
    sseBadge.className = `sse-badge ${status}`;
    if (status === 'connected') {
      sseText.textContent = 'SSE Active';
    } else if (status === 'connecting') {
      sseText.textContent = 'Connecting...';
    } else {
      sseText.textContent = 'Offline';
    }
  });

  // Quick Action Buttons
  document.getElementById('open-matcher-btn')?.addEventListener('click', () => {
    openDonorMatcherModal('B+', 'ROUTINE');
  });

  // Sidebar navigation switching
  const navItems = document.querySelectorAll('.sidebar-nav-item[data-tab]');
  const pageHeading = document.getElementById('page-heading');
  const tabs = {
    inventory: { id: 'tab-inventory', title: 'Inventory Matrix' },
    requests:  { id: 'tab-requests',  title: 'Network Blood Requests' },
    matching:  { id: 'tab-matching',  title: 'Geospatial Donor Matcher' },
    alerts:    { id: 'tab-alerts',    title: 'Operational Alerts & Audit Stream' }
  };

  navItems.forEach(item => {
    item.addEventListener('click', () => {
      navItems.forEach(n => n.classList.remove('active'));
      item.classList.add('active');
      const tabKey = item.dataset.tab;
      store.setActiveTab(tabKey);

      // Toggle content views
      Object.keys(tabs).forEach(k => {
        const el = document.getElementById(tabs[k].id);
        if (el) el.style.display = (k === tabKey) ? 'block' : 'none';
      });

      if (tabKey === 'matching') {
        openDonorMatcherModal('B+', 'ROUTINE');
      }

      if (pageHeading && tabs[tabKey]) {
        pageHeading.textContent = tabs[tabKey].title;
      }
    });
  });
}
