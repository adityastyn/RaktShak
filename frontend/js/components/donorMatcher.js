/**
 * donorMatcher.js — Geospatial & Biological Donor Matching Component
 *
 * Implements the interactive donor search dialog integrating with
 * DonorMatchingService:
 *   - ABO/Rh biological compatibility matrix
 *   - Two-stage MySQL geospatial search (MBRContains bbox + ST_Distance_Sphere)
 *   - O- universal donor depletion guard notification
 *   - Urgency-based radius escalation indicator
 */

import { store } from '../state.js';
import { matchDonors } from '../api.js';

export function initDonorMatcher(containerEl) {
  if (!containerEl) return;

  containerEl.innerHTML = `
    <!-- Donor Matcher Modal -->
    <div id="matcher-modal-overlay" class="modal-overlay">
      <div class="modal">
        <div class="modal-header">
          <div style="display: flex; align-items: center; gap: var(--space-3);">
            <div class="sidebar-logo" style="width: 32px; height: 32px; font-size: 14px;">⚡</div>
            <div>
              <h2>Geospatial Donor Matcher</h2>
              <p style="font-size: var(--font-size-xs); color: var(--grey-500); margin: 0;">
                Spatial R-Tree index + Biological ABO/Rh Transfusion Matrix
              </p>
            </div>
          </div>
          <button id="matcher-modal-close" class="modal-close">&times;</button>
        </div>

        <div class="modal-body">
          <form id="matcher-form" class="match-form">
            <div class="form-group">
              <label for="match-blood-type">Recipient Blood Type</label>
              <select id="match-blood-type" class="select" required>
                <option value="B+">B+ (Most Common in Mumbai - 31.5%)</option>
                <option value="O+">O+ (Universal RBC Donor for Rh+)</option>
                <option value="A+">A+</option>
                <option value="AB+">AB+ (Universal Recipient)</option>
                <option value="O-">O- (Universal Donor - Depletion Protected)</option>
                <option value="B-">B-</option>
                <option value="A-">A-</option>
                <option value="AB-">AB-</option>
              </select>
            </div>

            <div class="form-group">
              <label for="match-urgency">Urgency Level</label>
              <select id="match-urgency" class="select" required>
                <option value="ROUTINE">ROUTINE (Standard 10km radius)</option>
                <option value="URGENT">URGENT (Extended check)</option>
                <option value="CRITICAL">CRITICAL (Auto-Escalates: 10km → 15km → 25km)</option>
              </select>
            </div>

            <div class="form-group">
              <label for="match-radius">Search Radius (km)</label>
              <div style="display: flex; gap: var(--space-2); align-items: center;">
                <input id="match-radius" type="range" min="2" max="40" value="10" step="1" style="flex: 1;" />
                <span id="radius-val-display" style="font-weight: 700; width: 45px;">10 km</span>
              </div>
            </div>

            <div class="form-group">
              <label for="match-limit">Maximum Candidates</label>
              <select id="match-limit" class="select">
                <option value="15">Top 15 Donors</option>
                <option value="30" selected>Top 30 Donors</option>
                <option value="50">Top 50 Donors</option>
              </select>
            </div>

            <div style="grid-column: 1 / -1; display: flex; justify-content: flex-end;">
              <button type="submit" id="execute-match-btn" class="btn btn-primary" style="padding: var(--space-3) var(--space-6);">
                ⚡ Execute Real-Time Match
              </button>
            </div>
          </form>

          <!-- Match Metadata & Results -->
          <div id="match-results-container" style="display: none;">
            <div id="match-meta-box" class="match-meta">
              <!-- Dynamically populated -->
            </div>

            <div id="donors-list" class="donor-list">
              <!-- Dynamically populated -->
            </div>
          </div>
        </div>
      </div>
    </div>
  `;

  setupMatcherEvents(containerEl);
}

function setupMatcherEvents(containerEl) {
  const overlay = containerEl.querySelector('#matcher-modal-overlay');
  const closeBtn = containerEl.querySelector('#matcher-modal-close');
  const radiusRange = containerEl.querySelector('#match-radius');
  const radiusDisplay = containerEl.querySelector('#radius-val-display');
  const form = containerEl.querySelector('#matcher-form');
  const resultsContainer = containerEl.querySelector('#match-results-container');
  const metaBox = containerEl.querySelector('#match-meta-box');
  const donorsList = containerEl.querySelector('#donors-list');
  const executeBtn = containerEl.querySelector('#execute-match-btn');

  radiusRange.addEventListener('input', (e) => {
    radiusDisplay.textContent = `${e.target.value} km`;
  });

  const closeModal = () => overlay.classList.remove('open');
  closeBtn.addEventListener('click', closeModal);
  overlay.addEventListener('click', (e) => {
    if (e.target === overlay) closeModal();
  });

  form.addEventListener('submit', async (e) => {
    e.preventDefault();
    const bloodType = containerEl.querySelector('#match-blood-type').value;
    const urgency = containerEl.querySelector('#match-urgency').value;
    const radius = Number(radiusRange.value);
    const limit = Number(containerEl.querySelector('#match-limit').value);

    executeBtn.disabled = true;
    executeBtn.textContent = 'Calculating Geospatial Match...';
    resultsContainer.style.display = 'block';
    donorsList.innerHTML = `
      <div class="loading-state">
        <div class="spinner"></div>
        <p>Querying MySQL R-Tree Spatial Index & ABO/Rh matrix...</p>
      </div>
    `;

    try {
      const res = await matchDonors(bloodType, radius, limit, urgency);
      renderResults(res, metaBox, donorsList);
    } catch (err) {
      donorsList.innerHTML = `
        <div class="empty-state">
          <p style="color: var(--brand-red);">Matching failed: ${err.message}</p>
        </div>
      `;
    } finally {
      executeBtn.disabled = false;
      executeBtn.textContent = '⚡ Execute Real-Time Match';
    }
  });
}

export function openDonorMatcherModal(defaultBloodType = 'B+', defaultUrgency = 'ROUTINE') {
  const overlay = document.querySelector('#matcher-modal-overlay');
  if (!overlay) return;

  const typeSelect = overlay.querySelector('#match-blood-type');
  const urgencySelect = overlay.querySelector('#match-urgency');
  if (typeSelect) typeSelect.value = defaultBloodType;
  if (urgencySelect) urgencySelect.value = defaultUrgency;

  overlay.classList.add('open');
}

function renderResults(res, metaBox, donorsList) {
  // 1. Meta Box
  metaBox.innerHTML = `
    <div>Searched: <strong>${res.bloodType}</strong></div>
    <div>Effective Radius: <strong>${res.searchRadiusKm} km</strong></div>
    <div>Eligible Donors: <strong>${res.totalFound}</strong></div>
    <div>Compute Time: <strong>${res.matchDurationMs} ms</strong></div>
    ${res.radiusEscalated ? `
      <div style="color: var(--brand-red); font-weight: 700;">
        ⚠️ Radius Escalated for CRITICAL Urgency
      </div>
    ` : ''}
    ${res.universalDonorsIncluded ? `
      <div style="color: #6C3483; font-weight: 700;">
        🛡️ O- Universal Donors Included (Depletion Guard Fallback)
      </div>
    ` : ''}
  `;

  // 2. Donor List
  const donors = res.donors || [];
  if (donors.length === 0) {
    donorsList.innerHTML = `
      <div class="empty-state">
        <div class="icon">🔍</div>
        <p>No eligible donors found within ${res.searchRadiusKm} km</p>
        <small>Try expanding search radius or increasing urgency level</small>
      </div>
    `;
    return;
  }

  donorsList.innerHTML = donors.map(d => {
    const isUniversal = d.bloodType === 'O-';
    return `
      <div class="donor-card">
        <div class="donor-blood-badge ${isUniversal ? 'universal' : ''}">
          ${d.bloodType}
        </div>
        <div class="donor-info">
          <div class="donor-name">${escapeHtml(d.name)}</div>
          <div class="donor-meta">
            <span>Hb: ${d.hemoglobinGDl || d.haemoglobinGDl || '13.2'} g/dL</span> • 
            <span>Weight: ${d.weightKg || '65'} kg</span> • 
            <span>Contact: <strong>${escapeHtml(d.contactNumber || 'Available')}</strong></span>
          </div>
          ${isUniversal ? `<span class="universal-tag">O- Universal Donor</span>` : ''}
        </div>
        <div class="donor-distance">
          <span class="km">${d.distanceKm !== null ? d.distanceKm : '-'} km</span>
          <span>distance</span>
        </div>
      </div>
    `;
  }).join('');
}

function escapeHtml(str) {
  const div = document.createElement('div');
  div.textContent = str;
  return div.innerHTML;
}
