/**
 * alertFeed.js — Real-Time Alert Stream & Notification Center
 *
 * Displays live incoming stock-out alerts and urgent request notifications.
 * Features:
 *   - Scope filter: "My Node Only" (default) vs "Network Wide"
 *   - Acknowledge workflow backed by database persistence
 *   - Clean, quiet UI without jarring alarms
 */

import { store } from '../state.js';
import { acknowledgeAlert, getMyAlerts, getLiveAlerts } from '../api.js';

let filterScope = 'my'; // 'my' | 'all'

export function initAlertFeed(containerEl) {
  if (!containerEl) return;

  containerEl.innerHTML = `
    <div class="panel">
      <div class="panel-header">
        <div style="display: flex; align-items: center; gap: var(--space-3);">
          <h3>Operational Alerts & Event Stream</h3>
          <span id="unread-alert-badge" class="badge" style="background: #FEF2F2; color: #DC2626; display: none;">0 unread</span>
        </div>
        <div style="display: flex; gap: var(--space-2); align-items: center;">
          <div style="display: flex; border: 1px solid #CBD5E1; border-radius: var(--radius-md); overflow: hidden; background: #FFFFFF;">
            <button id="scope-my-btn" class="btn btn-sm" style="border: none; border-radius: 0; background: #0F172A; color: white;">My Node</button>
            <button id="scope-all-btn" class="btn btn-sm" style="border: none; border-radius: 0; background: transparent; color: #475569;">Network</button>
          </div>
          <button id="refresh-alerts-btn" class="btn btn-secondary btn-sm" title="Refresh Feed">⟳</button>
        </div>
      </div>
      <div class="panel-body" style="padding: 0;">
        <div id="alert-feed-list" class="alert-feed">
          <div class="loading-state">
            <div class="spinner"></div>
            <p>Loading notification feed...</p>
          </div>
        </div>
      </div>
    </div>
  `;

  const listEl = containerEl.querySelector('#alert-feed-list');
  const badgeEl = containerEl.querySelector('#unread-alert-badge');
  const refreshBtn = containerEl.querySelector('#refresh-alerts-btn');
  const scopeMyBtn = containerEl.querySelector('#scope-my-btn');
  const scopeAllBtn = containerEl.querySelector('#scope-all-btn');

  scopeMyBtn.addEventListener('click', () => {
    filterScope = 'my';
    scopeMyBtn.style.background = '#0F172A';
    scopeMyBtn.style.color = '#FFFFFF';
    scopeAllBtn.style.background = 'transparent';
    scopeAllBtn.style.color = '#475569';
    renderAlertList(listEl, store.getState().alerts);
  });

  scopeAllBtn.addEventListener('click', () => {
    filterScope = 'all';
    scopeAllBtn.style.background = '#0F172A';
    scopeAllBtn.style.color = '#FFFFFF';
    scopeMyBtn.style.background = 'transparent';
    scopeMyBtn.style.color = '#475569';
    renderAlertList(listEl, store.getState().alerts);
  });

  store.subscribe('alerts', (alerts) => {
    renderAlertList(listEl, alerts);
  });

  store.subscribe('unreadAlertsCount', (count) => {
    if (badgeEl) {
      if (count > 0) {
        badgeEl.textContent = `${count} unread`;
        badgeEl.style.display = 'inline-block';
      } else {
        badgeEl.style.display = 'none';
      }
    }
  });

  refreshBtn.addEventListener('click', async () => {
    await loadInitialAlerts();
  });
}

export async function loadInitialAlerts() {
  try {
    let alerts = await getMyAlerts(30);
    if (!alerts || alerts.length === 0) {
      alerts = await getLiveAlerts(20);
    }
    if (alerts && Array.isArray(alerts)) {
      store.setAlerts(alerts);
    }
  } catch (err) {
    console.warn('[AlertFeed] Initial alert load:', err);
  }
}

function renderAlertList(listEl, alerts) {
  if (!alerts || alerts.length === 0) {
    listEl.innerHTML = `
      <div class="empty-state">
        <div class="icon">✓</div>
        <p>All stock levels are currently stable</p>
        <small style="color: #94A3B8;">No critical stock-out alerts registered</small>
      </div>
    `;
    return;
  }

  const myHospitalId = store.getState().user?.hospitalId;

  // Filter based on selected scope
  const filtered = filterScope === 'my'
    ? alerts.filter(a => !a.hospitalId || a.hospitalId === myHospitalId)
    : alerts;

  if (filtered.length === 0) {
    listEl.innerHTML = `
      <div class="empty-state">
        <div class="icon">✓</div>
        <p>No alerts for your hospital node</p>
        <small style="color: #94A3B8;">Switch to "Network" above to view updates across other nodes</small>
      </div>
    `;
    return;
  }

  listEl.innerHTML = filtered.map(a => {
    const alertId = a.alertId || a.id;
    const type = a.alertType || 'STOCK_CRITICAL';
    const timeStr = a.triggeredAt ? formatTime(a.triggeredAt) : 'Just now';
    const isAck = a.isAcknowledged;

    return `
      <div class="alert-item" data-id="${alertId}">
        <span class="alert-dot ${type}"></span>
        <div class="alert-content">
          <div class="alert-message">${escapeHtml(a.message || 'Notification triggered')}</div>
          <div class="alert-meta">
            <span>${timeStr}</span>
            ${a.hospitalName ? ` • <span>${escapeHtml(a.hospitalName)}</span>` : ''}
            ${a.bloodType ? ` • <strong>${a.bloodType} ${a.component || ''}</strong>` : ''}
          </div>
        </div>
        ${!isAck && alertId ? `
          <button class="alert-ack-btn" data-ack="${alertId}">
            ✓ Ack
          </button>
        ` : ''}
      </div>
    `;
  }).join('');

  listEl.querySelectorAll('[data-ack]').forEach(btn => {
    btn.addEventListener('click', async (e) => {
      const id = Number(e.target.dataset.ack);
      try {
        btn.disabled = true;
        btn.textContent = '...';
        await acknowledgeAlert(id);
        store.markAlertAcknowledged(id);
      } catch (err) {
        console.error('Failed to acknowledge alert:', err);
        btn.disabled = false;
        btn.textContent = '✓ Ack';
      }
    });
  });
}

function formatTime(timestamp) {
  try {
    const date = new Date(timestamp);
    if (isNaN(date.getTime())) return 'Recently';
    return date.toLocaleTimeString([], { hour: '2-digit', minute: '2-digit', second: '2-digit' });
  } catch (e) {
    return 'Recently';
  }
}

function escapeHtml(str) {
  const div = document.createElement('div');
  div.textContent = str;
  return div.innerHTML;
}
