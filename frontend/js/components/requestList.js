/**
 * requestList.js — Distributed Network Blood Request Manager
 *
 * Manages active blood requests across hospital nodes.
 * Features:
 *   - Create high-urgency blood request with immediate network SSE broadcast
 *   - Direct 1-click "Find Donors" geospatial matching for pending requests
 *   - Urgency styling (CRITICAL / URGENT / ROUTINE)
 *   - Status transitions (PENDING → FULFILLED / CANCELLED)
 */

import { store } from '../state.js';
import { getAllRequests, createRequest, updateRequestStatus } from '../api.js';
import { openDonorMatcherModal } from './donorMatcher.js';

export function initRequestList(containerEl) {
  if (!containerEl) return;

  containerEl.innerHTML = `
    <div class="panel">
      <div class="panel-header">
        <div style="display: flex; align-items: center; gap: var(--space-3);">
          <h3>Active Network Blood Requests</h3>
          <span id="requests-count-badge" class="badge" style="background: var(--grey-200); color: var(--grey-700);">0 active</span>
        </div>
        <div style="display: flex; gap: var(--space-2);">
          <button id="open-new-request-btn" class="btn btn-primary btn-sm">+ Raise Request</button>
          <button id="refresh-requests-btn" class="btn btn-secondary btn-sm">⟳</button>
        </div>
      </div>
      <div class="panel-body">
        <div id="requests-feed" class="request-list">
          <div class="loading-state">
            <div class="spinner"></div>
            <p>Loading active requests...</p>
          </div>
        </div>
      </div>
    </div>

    <!-- Create Request Modal -->
    <div id="create-request-modal-overlay" class="modal-overlay">
      <div class="modal" style="width: min(520px, 95vw);">
        <div class="modal-header">
          <h2>Raise Blood Request</h2>
          <button id="create-request-close" class="modal-close">&times;</button>
        </div>
        <div class="modal-body">
          <form id="create-request-form">
            <div class="match-form" style="margin-bottom: var(--space-4);">
              <div class="form-group">
                <label for="req-blood-type">Blood Type</label>
                <select id="req-blood-type" class="select" required>
                  <option value="B+">B+</option>
                  <option value="O+">O+</option>
                  <option value="A+">A+</option>
                  <option value="AB+">AB+</option>
                  <option value="O-">O-</option>
                  <option value="B-">B-</option>
                  <option value="A-">A-</option>
                  <option value="AB-">AB-</option>
                </select>
              </div>

              <div class="form-group">
                <label for="req-component">Component</label>
                <select id="req-component" class="select" required>
                  <option value="PRBC">Packed RBC (PRBC)</option>
                  <option value="WB">Whole Blood (WB)</option>
                  <option value="PLT">Platelets (PLT)</option>
                  <option value="FFP">Fresh Plasma (FFP)</option>
                </select>
              </div>

              <div class="form-group">
                <label for="req-units">Units Needed</label>
                <input id="req-units" type="number" min="1" max="100" value="2" class="select" required />
              </div>

              <div class="form-group">
                <label for="req-urgency">Urgency Level</label>
                <select id="req-urgency" class="select" required>
                  <option value="CRITICAL">CRITICAL (Immediate SSE Network Alert)</option>
                  <option value="URGENT" selected>URGENT (Network Broadcast)</option>
                  <option value="ROUTINE">ROUTINE</option>
                </select>
              </div>
            </div>

            <div class="form-group" style="margin-bottom: var(--space-4);">
              <label for="req-radius">Target Search Radius (km)</label>
              <input id="req-radius" type="number" min="2" max="60" value="15" class="select" />
            </div>

            <div class="form-group" style="margin-bottom: var(--space-5);">
              <label for="req-notes">Clinical Notes / Patient Details</label>
              <textarea id="req-notes" rows="2" class="select" style="resize: vertical;" placeholder="e.g. ICU Trauma emergency, OT 3, requires urgent crossmatch"></textarea>
            </div>

            <div id="create-request-error" style="color: var(--brand-red); font-size: var(--font-size-sm); margin-bottom: var(--space-3); display: none;"></div>

            <div class="modal-footer" style="padding: var(--space-4) 0 0; background: none; border-top: none;">
              <button type="button" id="create-request-cancel" class="btn btn-secondary">Cancel</button>
              <button type="submit" id="create-request-submit" class="btn btn-primary">Broadcast Request</button>
            </div>
          </form>
        </div>
      </div>
    </div>
  `;

  setupRequestEvents(containerEl);
}

function setupRequestEvents(containerEl) {
  const feedEl = containerEl.querySelector('#requests-feed');
  const countBadge = containerEl.querySelector('#requests-count-badge');
  const openBtn = containerEl.querySelector('#open-new-request-btn');
  const refreshBtn = containerEl.querySelector('#refresh-requests-btn');

  const overlay = containerEl.querySelector('#create-request-modal-overlay');
  const closeBtn = containerEl.querySelector('#create-request-close');
  const cancelBtn = containerEl.querySelector('#create-request-cancel');
  const form = containerEl.querySelector('#create-request-form');

  store.subscribe('requests', (requests) => {
    renderRequests(feedEl, requests);
    if (countBadge) {
      countBadge.textContent = `${requests.length} active`;
    }
    const statActive = document.querySelector('#stat-active-requests');
    if (statActive) {
      statActive.textContent = requests.length;
    }
  });

  const closeModal = () => overlay.classList.remove('open');
  openBtn.addEventListener('click', () => overlay.classList.add('open'));
  closeBtn.addEventListener('click', closeModal);
  cancelBtn.addEventListener('click', closeModal);
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) closeModal();
  });

  refreshBtn.addEventListener('click', loadRequests);

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const bloodType = containerEl.querySelector('#req-blood-type').value;
    const component = containerEl.querySelector('#req-component').value;
    const units = Number(containerEl.querySelector('#req-units').value);
    const urgency = containerEl.querySelector('#req-urgency').value;
    const radiusKm = Number(containerEl.querySelector('#req-radius').value);
    const notes = containerEl.querySelector('#req-notes').value;

    const errorEl = containerEl.querySelector('#create-request-error');
    const submitBtn = containerEl.querySelector('#create-request-submit');

    errorEl.style.display = 'none';
    submitBtn.disabled = true;
    submitBtn.textContent = 'Broadcasting...';

    try {
      const res = await createRequest({ bloodType, component, units, urgency, radiusKm, notes });
      console.log('Created blood request:', res);
      closeModal();
      form.reset();
      await loadRequests();
    } catch (err) {
      errorEl.textContent = err.message || 'Failed to create request';
      errorEl.style.display = 'block';
    } finally {
      submitBtn.disabled = false;
      submitBtn.textContent = 'Broadcast Request';
    }
  });
}

export async function loadRequests() {
  try {
    const list = await getAllRequests();
    if (Array.isArray(list)) {
      store.setRequests(list);
    }
  } catch (err) {
    console.error('Failed to load active requests:', err);
  }
}

function renderRequests(feedEl, requests) {
  if (!requests || requests.length === 0) {
    feedEl.innerHTML = `
      <div class="empty-state">
        <div class="icon">📋</div>
        <p>No active blood requests</p>
        <small style="color: var(--grey-400);">All hospital needs are currently satisfied</small>
      </div>
    `;
    return;
  }

  const myHospitalId = store.getState().user?.hospitalId;

  feedEl.innerHTML = requests.map(r => {
    const isMine = r.hospitalId === myHospitalId;
    const age = r.ageMinutes !== undefined ? `${r.ageMinutes}m ago` : 'Active';

    return `
      <div class="request-card urgency-${r.urgencyLevel}">
        <div class="request-blood-type">
          ${r.bloodType}
          <div style="font-size: 10px; font-weight: 600; color: var(--grey-500);">${r.component}</div>
        </div>
        <div class="request-info">
          <div class="hospital">
            ${escapeHtml(r.hospitalName || `Hospital #${r.hospitalId}`)}
            ${isMine ? '<span class="badge" style="background: var(--grey-200); margin-left: 6px;">Your Node</span>' : ''}
          </div>
          <div class="detail">
            <strong>${r.unitsNeeded} unit(s)</strong> needed • 
            <span class="badge badge-urgency-${r.urgencyLevel}">${r.urgencyLevel}</span> • 
            <span>${age}</span>
            ${r.notes ? ` • <em>${escapeHtml(r.notes)}</em>` : ''}
          </div>
        </div>
        <div class="request-actions">
          <button class="btn btn-secondary btn-sm" data-match-type="${r.bloodType}" data-match-urgency="${r.urgencyLevel}">
            ⚡ Find Donors
          </button>
          ${isMine ? `
            <button class="btn btn-secondary btn-sm" data-fulfill="${r.requestId}" title="Mark as fulfilled">
              ✓ Fulfill
            </button>
          ` : ''}
        </div>
      </div>
    `;
  }).join('');

  // Quick 1-click donor match buttons
  feedEl.querySelectorAll('[data-match-type]').forEach(btn => {
    btn.addEventListener('click', () => {
      openDonorMatcherModal(btn.dataset.matchType, btn.dataset.matchUrgency);
    });
  });

  // Fulfill request button
  feedEl.querySelectorAll('[data-fulfill]').forEach(btn => {
    btn.addEventListener('click', async (e) => {
      const id = Number(e.target.dataset.fulfill);
      try {
        btn.disabled = true;
        await updateRequestStatus(id, 'FULFILLED');
        await loadRequests();
      } catch (err) {
        console.error('Failed to update status:', err);
        btn.disabled = false;
      }
    });
  });
}

function escapeHtml(str) {
  const div = document.createElement('div');
  div.textContent = str;
  return div.innerHTML;
}
